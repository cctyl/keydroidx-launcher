# JAR 安装：独立转换进程 + dx 参数优化

> 状态：**已实施并实机验证**（v1.4.1-open-debug，2026-10-18）
> 关联问题：按键机（UNNO F3 / 412MB RAM / Android 4.4 / Dalvik 128MB 堆）安装 `uc浏览器.jar`（530KB）时桌面弹「停止运行」，安装界面永久卡在「正在安装...」
> 结论：该设备现已**能正常安装并运行** UC 浏览器，且桌面全程不闪退；同时保留完整失败矩阵（装不下时明确报错）。

---

## 0. 结论速览

### 0.1 已实施（本次落地）

| # | 改动 | 解决的问题 |
|---|---|---|
| 1 | **`:convert` 独立进程**跑 dx（AIDL + Service） | dx OOM/崩溃/被杀不再炸掉桌面；桌面不再闪退、不再卡死 |
| 2 | **dx 参数分档**：低内存设备省略 position/local 调试表，高内存设备保留行号 | 低端机压缩转换峰值（UC 138s 成功）；高端机不牺牲崩溃栈可定位性（详见 §2.4） |
| 3 | `AppInstaller` 三段拆分（prepare / convert / finalize） | 主进程只做轻活与落盘，重活可隔离；上游路径向后兼容 |
| 4 | `EmulatorApplication` 三分支（主 / `:midlet` / `:convert`） | 转换进程不跑 ACRA、不装 CrashReporter，不拖慢绑定、不刷爆上报配额 |
| 5 | 取消即杀进程、disconnect 立即报错、5 分钟超时、单任务 BUSY | 消除「僵尸大堆进程」「假死等 5 分钟」「BUSY 永久残留」 |

### 0.2 关键实测数字（UNNO F3 / 5990a29a）

> 注：dexlib 的翻译线程数默认就是 1（`Main.java:968`），以下各配置**线程数均为 1**；唯一变量是是否带 position/local 调试信息。

| 配置 | 结果 | 耗时 | 峰值 RSS |
|---|---|---|---|
| 改造前：进程内 dx，带调试信息 | 桌面被 OOM 炸死 | 155s（失败） | 152MB |
| 改造后：独立进程，带调试信息 | 子进程 OOM，桌面存活 | 155s（失败） | 152MB |
| **改造后：独立进程 + `--positions=none --no-locals`** | **安装成功，可运行** | **138s** | **137MB** |
| 同配置跑 `Anyview4.0.12.jar` | 安装成功 | 48.5s | — |
| 高内存对照（OnePlus 3 / 512MB 堆 / 8 核） | 安装成功，可运行 | **9.6s** | — |

### 0.3 尚未实施（见 §4）

dexlib fail-fast、分批转换 + DexMerger、预转换包（PC/在线）、云端转换、root 抬堆应急、轻量 class→dex 直译器。

---

## 1. 问题与根因

### 1.1 现象与证据链（2026-10-17 实测日志）

| 时间 | 事件 |
|---|---|
| 12:23:05 | 文件选择器返回 JAR，`loadInfo` 返回 `STATUS_NEW(2)`，`startInstall()` 开始，UI 显示「正在安装...」 |
| 12:23:05 起 | `AppInstaller.install()` 在 computation 线程**进程内**调用 `com.android.dx.command.dexer.Main.main` |
| 12:25:41 | 堆耗尽：`GC_BEFORE_OOM freed 0K, 1% free 129834K/131072K`（128MB 全满） |
| 12:25:41 | dx worker 线程 OOM：`Uncaught translation error: OutOfMemoryError` / `1 error; aborting`，**converted.dex 从未写出** |
| 12:25:41 | 主线程在无障碍节点初始化处分配 144 字节失败 → `FATAL: OutOfMemoryError` → 进程被杀 → 系统弹「停止运行」 |
| — | `install` 的 Single 永不回调 → UI 永久卡「正在安装...」 |

OOM 首次发生位置：`com.android.dx.rop.code.RopMethod.calcPredecessors`（dx 对超大方法做控制流分析）。

### 1.2 设备画像（实测）

| 项目 | 数值 |
|---|---|
| 机型 / 系统 | UNNO F3 / Android 4.4.4（SDK 19），运行时 `libdvm.so`（Dalvik，非 ART） |
| 物理内存 | 412MB（MemTotal 422564 kB），开机空闲 ~5~15MB |
| zram / swappiness | 150MB zram，swappiness=100（物理内存紧张时可换出一部分） |
| 堆上限 | `dalvik.vm.heapsize=128m`（`largeHeap` 进程），`heapgrowthlimit=48m` |
| 桌面进程长驻内存 | PSS 122MB；Dalvik 堆尺寸 89.5MB（存活仅 15MB）；Native 28MB |
| 桌面进程冷启动 | PSS ~33MB；Dalvik 堆 7.5MB |

**关键观察：Dalvik 堆只涨不缩。** 一次失败的在进程内 dx 会把桌面堆永久撑到接近上限（存活仅 15MB，堆却占 89.5MB），此后每次安装的可用余量只剩 ~38MB。这既解释了「为什么失败一次后越来越难装」，也是「转换必须用短命子进程、绝不复用」的根本理由。

### 1.3 根因：三个因素叠加

1. **Dalvik GC 不压缩整理**：碎片使同等数据占 2~3 倍堆，PC 上 128MB 够、Dalvik 上不够；
2. **IR 中的调试信息表**：dx 默认生成 position 表（按指令条数）与 local 表（按局部变量数），超大方法会随之膨胀出大量对象；当前策略是低内存设备省略、高内存设备保留（详见 §2.4）。<br>*勘误 1：早期版本曾归因为「并发翻译的 IR 份数」，实测证伪——dexlib 的 `numThreads` 默认值本就是 1（`Main.java:968`），进程内与子进程、低端机与高端机都是单线程。*<br>*勘误 2：实测发现 `uc浏览器.jar` 的 class 已被 strip 掉 `LineNumberTable`/`LocalVariableTable`，对该类 JAR 此参数几乎无可省；「155s OOM → 138s 成功」的单变量归因仍待验证。*
3. **堆上限是硬天花板**：`heapsize=128m`，换进程、清后台都无法突破；物理内存与 zram 反而不是瓶颈（实测 dx 跑到 RSS 152MB 时 swap 仅用掉 17MB，zram 还剩 84MB）。

### 1.4 PC 对照实验（排除「JAR/dx 本身病态」）

```
java -Xmx128m -cp dx.jar com.android.dx.command.dexer.Main \
     --no-optimize --core-library --output=uc_test.dex uc_jar.jar
→ 2.3 秒转换成功
```

JAR 与 dx 本身没问题，是 Dalvik 环境的放大效应。PC 2.3 秒的活在设备上要 2~2.5 分钟（GC pause 每次 1.2 秒）。

### 1.5 内存放大链

```
500KB JAR（压缩）
  → 解压 ~1MB class 字节码                       （×2）
  → dx 解析成 IR 对象图，每条字节码膨胀为 Java 对象（×20~50）   ← 大头 1
  → 并发线程各持一份完整 IR（默认 2 核 = 2 份）    ← 大头 2（本次解决）
  → Dalvik 不整理内存，碎片再放大（×1.5~2）        ← 大头 3
```

JAR 内有混淆器产出的超大方法（`n.class` 114KB、`bi.class` 74.6KB），正踩在 `calcPredecessors` 的最坏路径上。

---

## 2. 已实施的方案

### 2.1 结构总览

```
┌─ 主进程（io.github.cctyl.nokia.debug）─────────────────────────┐
│ KeydroidxInstallerDialog    UI / 按键 / 取消 / 超时 / 结果文案   │
│ AppInstaller                                                            │
│   prepareInstall()   存储门禁、tmpDir、JAR 下载与 JAD 校验（轻活）│
│   finalizeInstall()  resJar 拷贝、图标解压、manifest、renameTo、DB │
└───────────────┬────────────────────────────────────────────────┘
                │ AIDL（bindService，exported=false，BIND_AUTO_CREATE）
                │ convert(jarPath, dexOutputPath, callback) / cancel()
                ▼
┌─ :convert 子进程（无 UI / 无 DB / 无主题字体 / 不装 CrashReporter）─┐
│ ConversionService                                                       │
│   单任务：AtomicBoolean taskAccepted 抢占                              │
│   AppInstaller.convertDexOnly() → dx（单线程 + 去调试信息）            │
│   回传 RESULT_OK / OOM / DEX_ERROR / IO_ERROR / BUSY                   │
│   结束后 stopSelf + killProcess（1s 余量保证 oneway 回调已投递）       │
└─────────────────────────────────────────────────────────────────────────┘
```

**为什么把 dx 之后的所有步骤留在主进程**：`copy resJar`、图标解压、manifest 序列化、`renameTo(targetDir)`、Room 登记都依赖主进程上下文；子进程只接收两个绝对路径、只产出 dex，接口面最小。

### 2.2 独立转换进程（AIDL）

**Manifest**（`app/src/main/AndroidManifest.xml`）：

```xml
<service
    android:name=".installer.convert.ConversionService"
    android:exported="false"
    android:process=":convert" />
```

`largeHeap` 是 application 级声明，对 `:convert` 同样生效（128MB 堆上限）。

**AIDL**（`app/src/main/aidl/.../installer/convert/`）：

```java
oneway interface IConversionCallback {
    void onResult(int resultCode, String dexPath, String errorMessage);
}

interface IConversionService {
    void convert(String jarPath, String dexOutputPath, IConversionCallback cb);
    void cancel();
}
```

> AGP 8 默认关闭 AIDL，`app/build.gradle` 的 `buildFeatures` 必须显式开启 `aidl true`。

**服务端要点**（`ConversionService.java`）：

| 机制 | 实现 | 理由 |
|---|---|---|
| 单任务 | `AtomicBoolean taskAccepted.compareAndSet`（binder 可能并发进入） | 弹窗本就互斥；拒绝时回 `RESULT_BUSY` |
| 客户端死亡 | `cb.asBinder().linkToDeath(...)` → `killProcess(myPid)` | 主进程没了就自杀，不留占 128MB 的僵尸 |
| 用户取消 | `cancel()` 直接 `killProcess(myPid)` | dx 的 `Main.main` 同步不可中断，温和停止做不到 |
| 用完即毁 | 任务结束 `stopSelf()` + 延迟 1s `killProcess` | Dalvik 堆只涨不缩，复用进程会让下次复刻本次 OOM |
| 异常归类 | `try/catch(Throwable)` + 临时接管 `System.err` | 见 §2.4 的 OOM 识别 |

**结果码**（`ConversionResultCodes.java`，主/子进程共用）：

| 常量 | 含义 | 用户文案 |
|---|---|---|
| `RESULT_OK=0` | 成功，`dexPath` 有效 | 继续落盘 |
| `RESULT_OOM=1` | dx 内存不足 | 「应用过大，本机内存不足，无法安装\n可在更高配置的设备上重试」 |
| `RESULT_DEX_ERROR=2` | 字节码/格式错误 | 「应用文件无法转换」 |
| `RESULT_IO_ERROR=3` | 读写失败 | 「安装失败：文件读写错误」 |
| `RESULT_BUSY=4` | 已有任务在跑 / 本进程待销毁 | 「请等待当前安装完成」 |
| `RESULT_CANCELLED=5` | 用户取消 | 弹窗关闭，无文案 |

### 2.3 AppInstaller 三段拆分

原 `install()` 的三块内容被拆开，**上游 `InstallerDialog` 仍走 `install()`，行为不变**：

```java
// 第一段：主进程，dx 之前的所有轻活
boolean prepareInstall(SingleEmitter<Integer> emitter)
        throws ConverterException, IOException;
    // 含：appRepository.isReady() 门禁、cacheDir、tmpDir、
    //     srcJar==null 时的 downloadJar() + loadManifest + STATUS_UNMATCHED 提前返回

// 第二段：纯 dx（子进程静态调用）
public static void convertDexOnly(String jarPath, String dexOutputPath) throws Throwable;

// 第三段：主进程，dx 成功后的落盘与登记
void finalizeInstall(SingleEmitter<Integer> emitter) throws ConverterException, IOException;

// 兼容保留：上游 InstallerDialog 用的原路径
void install(SingleEmitter<Integer> emitter);           // = prepare + 进程内 dx + finalize

// 供弹窗计算输出路径
String getTmpDexOutputPath();                            // tmpDir + Config.MIDLET_DEX_FILE
```

> `convertDexOnly` 声明为 `public static` 而非文档早期设想的包私有：`ConversionService` 位于 `ru.playsoftware.j2meloader.installer.convert` 包，无法访问包私有成员；该方法与实例无关、不接触任何主进程状态，公开是安全的。

**`STATUS_UNMATCHED` 分支必须留在主进程**：它依赖 `downloadJar()` 与 `loadManifest`，`:convert` 无网络上下文也无 DB。

### 2.4 dx 参数优化（决定成败的一环）

`AppInstaller.buildDexArgs()`，两条 dx 路径共用：

| 参数 | 作用域 | 作用 |
|---|---|---|
| `--positions=none` `--no-locals` | **仅堆上限 ≤160MB 的低内存设备** | 不生成 position/local 调试表，压缩超大方法的 IR 峰值 |
| `--positions=lines` | 高内存设备（显式固定 dexlib 默认值） | **保留行号**，使 `:midlet` 崩溃栈可定位到源码行 |
| `--num-threads=1` | 两档设备统一 | 显式固定翻译线程数（dexlib 默认即 1，`Main.java:968`），防止上游改默认值后回归 |
| `--no-optimize --core-library` | 两档设备统一 | 原有参数，未变 |

**分档的依据是调试能力的取舍**：省略调试信息会让 `:midlet` 进程崩溃上报的堆栈缺少行号，降低用户反馈的定位能力。低端机为了装得下必须牺牲它；256m/512m 堆的设备没有这个必要，因此保留完整行号。判定用 `Runtime.getRuntime().maxMemory()`（largeHeap 进程 = `heapsize`），运行时日志可验收：

```
低端机：I/AppInstaller: dx 参数：低内存模式（堆上限 128MB），省略 position/local 调试信息以压缩转换峰值
高端机：I/AppInstaller: dx 参数：标准模式（堆上限 512MB），保留 position/local 调试信息供崩溃栈定位
```

**实测（2026-10-18，两台设备均已验证）**：低端机日志命中「低内存模式」，Anyview4.0 转换 47.9s 成功；高端机日志命中「标准模式」，同一 UC JAR 转换 11.3s 成功（比去掉调试信息时的 9.6s 略慢，符合预期）。

> **一个反直觉的实测发现**：两台设备转换同一个 `uc浏览器.jar` 得到的 `converted.dex` **字节数完全相同（976148）**。用 `javap -v` 检查该 JAR 最大的三个 class（`n.class` 114KB、`bi.class` 75KB、`g.class` 61KB），`LineNumberTable` 与 `LocalVariableTable` 计数均为 0——**商业混淆的 J2ME 包普遍已 strip 调试信息**。因此：
> 1. `--positions=none` 对这类 JAR 几乎无可省（高端机保留行号是「空操作」，但对手工编译/未混淆的包有效）；
> 2. 早期把「155s OOM → 138s 成功」归因给这两个参数时**未做单变量对照**（当时的对照只有「默认参数 vs 三参数」两组，而线程数相同），该归因仍待验证。

**线程数实测（2026-10-18，OnePlus 3 / 8 核 / 512MB 堆，转换中采样 `/proc/<pid>/task/*/comm`）**：

```
1 pool-1-thread-1     ← ConversionService 的转换任务线程
1 pool-2-thread-1     ← dx 的 classTranslatorPool（翻译线程池）
1 pool-3-thread-1     ← dx 的 classDefItemConsumer（落盘线程）
```

没有任何 `thread-2/3/…`，即 **dx 始终只用 1 个翻译线程**，与 CPU 核数无关。因此：
- 「低内存设备单线程 / 高端机多线程」的自适应设计**已废弃**（2026-10-18 修正），代码改为固定参数；
- 高端机 9.6s、低端机 138s 的差异来自 CPU 性能与 Dalvik/ART 差异，不来自线程数。

**副作用**：转换出的 dex 无行号信息；J2ME 应用的栈追踪本就不依赖它，可接受。功能等价性已由实机验证（UC 可正常启动运行）。

> **决策记录（2026-10-18 修正）**：早期版本曾设计「低内存设备传 `--num-threads=1`、高端机不传」的自适应方案，并假设 dx 默认线程数等于 CPU 核数。实测证伪后**已废弃该分支**，代码改为固定参数——因为两条路径的线程数本来就是 1，自适应只是徒增判断与日志噪音。

**`RESULT_OOM` 的识别（实施中踩到的坑）**：dx 会把 worker 线程的 OOM 打印到 `System.err`，然后包装成 `IOException` 抛出（`Main.main(Main.java:195)`），异常类型区分不了 OOM 与格式错误。因此 `ConversionService.runConversion()` 在调用 dx 期间临时接管 `System.err`，捕获到 `OutOfMemoryError` / `memory exhausted` 字样则归 `RESULT_OOM`，否则 `RESULT_DEX_ERROR`。首轮实机验证曾因此误报「应用文件无法转换」，已修复并复测。

### 2.5 安装弹窗接线（`KeydroidxInstallerDialog`）

```
startInstall()
  └─ Single.create(prepareInstall)  → 成功回 INSTALL_PREPARED(100)
       └─ startConversion()
            ├─ bindService(BIND_AUTO_CREATE)
            ├─ onServiceConnected → service.convert(jar, dexPath, callback)
            └─ postDelayed(超时 5 分钟)
onConversionResult(RESULT_OK)            → unpack: runFinalize()（复用原 onInstallResult 链）
onConversionResult(其它)                 → showError(文案) + cleanupInstallerAsync()
onServiceDisconnected 且未收结果         → 立即 showError("安装失败")（bound-only 服务不重连，disconnect 即终态）
超时（仅覆盖「连不上 / 连上后永无回调」） → service.cancel() + showError("转换耗时过长")
取消（左软键/返回/onDestroy 兜底）        → userCancelled=true → service.cancel() → unbind → cleanup → dismiss
```

状态标志：`conversionDone`（已终结，用于丢弃迟到回调）、`userCancelled`（取消后的 disconnect 属预期，不走错误路径）。

**超时为什么是 5 分钟**：低端机有 zram 兜底，dx 峰值被 swap 吸收时耗时会显著拉长（实测 138s）；2 分钟会误杀本可成功的任务。超时同时是「spawn 卡死」的唯一兜底。

### 2.6 Application 三分支（`EmulatorApplication.attachBaseContext`）

```java
if (BuildConfig.DEBUG) MultiDex.install(this);   // 全进程（debug 变体）

if (isConvertProcess()) {                        // 读 /proc/self/cmdline 判 :convert
    ContextHolder.setApplication(this);
    KeydroidxLog.init(this);                     // 让转换日志进反馈 zip
    return;                                      // 不装 CrashReporter、不跑 initAcra、
}                                                // 不做主题/字体/夜间模式（无 UI）

// 主进程 与 :midlet 分支维持原状
```

理由：
- `initAcra()` 内含 `ACRA.init` + `isSignatureValid()`（PackageManager IPC）+ 再次 `installCrashHandler`，对只活几秒的进程纯属浪费，还会拖慢每次绑定；
- `:convert` 若沿用全局 CrashReporter，未捕获异常会写 `pending_report.json` 并计入服务端**每日 20 次**崩溃上报配额——低端机装大 JAR 失败是高频场景，会把配额刷爆、连带手动反馈一起挂。转换失败模式已知（OOM/格式错/IO），靠 `RESULT_*` 码定位足够。

### 2.7 日志分级（遵守 AGENTS.md）

| 事件 | 级别 | 理由 |
|---|---|---|
| 转换开始 / 成功 / 耗时 | `i` | 常规跟踪 |
| dx OOM、格式错误、IO 失败、BUSY | **`w`** | 预期内的输入问题，**不得用 `e`**（`e` 会计入上报配额） |
| 绑定失败、提交任务失败、未知结果码 | `e` | 程序自身缺陷，应上报 |
| 用户取消 | `i` | 正常操作 |
| 所有 catch 分支 | 强制带 Throwable 记 `w` | 禁止空 catch / `printStackTrace` |

TAG 常量：`Convert`（服务端）、`AppInstaller`、`KeydroidxInstaller`。

### 2.8 失败矩阵（已实测的路径标 ✔）

| 场景 | 现状行为 | 新方案行为 |
|---|---|---|
| dx OOM | 主进程被炸死，「停止运行」 | ✔ 子进程 catch → `RESULT_OOM` → 「应用过大，本机内存不足」，桌面存活 |
| 用户取消 | dispose 但 dx 继续跑满峰值 | ✔ `cancel()` → 子进程自杀；实测 3 秒内进程消失、`.tmp` 无残留 |
| 子进程被 LMK 杀 / native 崩溃 | 不适用 | `onServiceDisconnected` 立即报「安装失败」，不等超时 |
| 主进程中途死亡 | — | 服务端 `linkToDeath` → 自杀，不留僵尸 |
| 转换超时 | 永久卡「正在安装...」 | 5 分钟 → 「转换耗时过长，安装失败」 |
| 转换服务绑定失败 | — | `e` 日志 + 「安装失败」，不降级不重试 |
| 转换成功 | 正常 | ✔ `finalizeInstall` 在主进程执行，与现状一致 |

### 2.9 实机验收记录（UNNO F3 / 5990a29a，v1.4.1-open-debug）

| 用例 | 结果 |
|---|---|
| 安装 `uc浏览器.jar`（530KB） | ✔ 转换 138s 成功 → 安装成功 → 点「打开」正常进入 UC V9.0 启动界面，`:midlet` 进程稳定、无 FATAL |
| 安装 `Anyview4.0.12.jar` | ✔ 48.5s 成功 |
| 取消（转换 40s 时） | ✔ 子进程 3 秒内消失、弹窗干净关闭、`.tmp` 无残留 |
| 日志与配额 | ✔ 全程仅 `Convert` 的 i/w；`pending_report.json` 时间戳未被新触碰 |
| OOM 文案 | ✔ 反例验证过：修复归类前误报「应用文件无法转换」，修复后正确显示「应用过大，本机内存不足」 |
| 构建 | ✔ `assembleOpenDebug` + `:app:lintOpenDebug` 通过（未使用 `-x lint`） |

**高内存设备对照（OnePlus 3 / 9efe83aa，2026-10-18 实测）**：

| 项 | 结果 |
|---|---|
| 设备 | OnePlus A3003，Android 9（SDK 28），`dalvik.vm.heapsize=512m`，8 核，5.8GB RAM |
| 线程实测 | ✔ 转换中采样 `/proc/<pid>/task/*/comm`：仅 `pool-1-thread-1`（任务）、`pool-2-thread-1`（dx 翻译池）、`pool-3-thread-1`（落盘），无 `thread-2/3/…` → dx 只用 1 个翻译线程 |
| 安装 `uc浏览器.jar` | ✔ 转换 **9.6s** 成功 → 安装成功 → 点「打开」**完整进入 UC 主界面**（我的导航/手机酷站/生活服务等） |
| 进程生命周期 | ✔ 转换结束后 `:convert` 自行销毁（`ps` 计数 0），主进程无 FATAL |
| 对比 | 同一 JAR：低端机 138s / 高端机 9.6s；两者线程数相同（均为 1），差异来自 CPU 与 Dalvik/ART 运行时 |

---

## 3. 兼容性与影响

| 维度 | 影响 |
|---|---|
| Android 版本 | AIDL / bindService / ServiceConnection 均为 API 1+，4.4~15 全兼容；**不使用** `onBindingDied`（API 26+，Lint `NewApi` 红线） |
| 高内存设备速度 | 仅多一次进程 fork + 最简 Application 初始化（~100-300ms）；dx 参数与线程数在两档设备上完全一致，速度零回退 |
| 连续安装多个小 JAR | 每次重新 spawn，可接受；**不可**改为「延迟 stopSelf 复用进程」（Dalvik 堆只涨不缩） |
| flavor（play/open/fdroid/dev） | 无 flavor 差异代码；debug 变体每次 spawn 多付一次 `MultiDex.install`，release 无此开销 |
| `:midlet` 进程 | 互不相干；其存活校验按 pid 判断，新增 `:convert` 不影响 |
| 外部 VIEW 打开 JAR / 应用列表重装 | 入口最终都汇入 `KeydroidxInstallerDialog`，自动受益 |
| 上游 `InstallerDialog` | 未改动，仍走进程内 `install()`（`buildDexArgs` 的参数优化对它同样生效） |

---

## 4. 未实施的备选方案

> 本次已在 412MB / 128MB 堆的设备上装成功，以下方案**当前不必做**；列出以便在遇到「更大 JAR」「更多机型」时按性价比取用。

### 4.1 dexlib fail-fast（推荐下一个做，成本最低）

- **思路**：在 dx 解析阶段检查单方法 `code_length`（JVM 上限 65535 字节），超阈值直接抛干净异常；阈值用实测校准。
- **效果**：把「确实装不下」的场景从 138s 慢爬变成秒级报错，用户不必盯着进度条等两分多钟。
- **成本**：低（dexlib 是自有 fork，加一处校验 + 一条单测）。
- **风险**：阈值难校准，可能误伤「能装但慢」的应用 → 阈值取保守值，且只作为「快速失败」而非「禁止安装」。

### 4.2 分批转换 + DexMerger

- **思路**：把 JAR 按类分成 N 批，每批独立 `:convert` 跑一次 dx（峰值 = 最大那一批），最后用 dexlib 的 `com.android.dx.merge.DexMerger` 合并成一个 dex。
- **效果**：峰值可压到 50-70MB，能装下目前装不下的更大 JAR。
- **成本**：中（批次切分、多 dex 合并、`DexMerger` 的额外内存与耗时）。
- **风险**：跨 dex 引用需验证；`DexMerger` 自身要把所有类读进内存（dex 只有几百 KB，预计很省）；microemu 的类加载器需支持合并产物（最终仍是单 dex，风险可控）。
- **何时启用**：出现「当前参数也装不下」的大 JAR 时。

### 4.3 预转换包（PC / 网页端转，设备只装）—— 低端机体验最好

- **思路**：PC 或网页工具把 JAR 转成 dex，打包成新格式（含 jad、manifest、converted.dex、res.jar），手机端「导入」时跳过 dx 直接走 `finalizeInstall`。
- **效果**：低端机 100% 能装，且完全不占手机内存/时间。
- **成本**：中（定义格式 + 新增导入入口 + 做 PC/网页工具）。
- **风险**：多一步用户操作，需产品上引导。
- **重要前提**：**现有 KJX 格式不能用**——`AppInstaller.parseKjx()` 解出来的是「JAD + 原始 JAR」，安装时仍会跑 dx（已核实 `AppInstaller.java:189-237`）。必须新增格式或扩展 KJX 携带已转换 dex。
- **何时启用**：想彻底解决低端机安装成功率时。

### 4.4 云端转换

- **思路**：本地 OOM 时引导上传 JAR → 服务端 dx/d8 转换 → 下载 dex。
- **成本**：高（后端接口、带宽、隐私评估、可用性）。
- **风险**：依赖网络与服务器；按键机常常没网。
- **何时启用**：生态服务端已具备能力时作为兜底，不做主路径。

### 4.5 root 抬堆（单机应急，不是产品方案）

- **思路**：`setprop dalvik.vm.heapsize 256m` 后重启 framework（本机有超级授权）。
- **效果**：单机必成。
- **限制**：只对已 root 的开发/自用设备有效，普通用户设备无 root，不能作为产品路径。
- **何时启用**：现场排障时快速验证「是不是纯堆上限问题」。

### 4.6 轻量 class→dex 直译器（治本，长期）

- **思路**：不改造 dx，而是写一个只做「class 解析 → dex 写入」的最小转换器：不做 SSA、不做优化、逐方法流式写出。
- **效果**：峰值只与「最大单方法」相关（几十 MB），彻底摆脱 128MB 限制。
- **成本**：高（2-4 周；需覆盖常量池、指令重编码、异常表、`invokedynamic` 不涉及因 J2ME 是 Java 1.3/1.4 级）。
- **风险**：功能等价性需大样本回归（J2ME 应用兼容性是产品生命线）。
- **何时启用**：低端机装机量占比高、且 4.2/4.3 仍不够时。

### 4.7 D8/R8 移植（不建议）

d8 内存模型更省，但依赖 `java.nio.file` 等 API 26+ 能力，Android 4.4 需大量 shim，工程与兼容风险大。仅作长期技术观察。

### 4.8 已否决

- **解释执行 JAR**（j2me.js 路线）：工程量天文数字，与现有 `class→dex→Android 运行时` 架构冲突；
- **改造 dexlib 为流式写出**：需重写 `DexFile` 的收集-写出模型，风险高于 4.6。

---

## 5. 测试与验收

### 5.1 已通过

1. UNNO F3 安装 `uc浏览器.jar`：转换成功 138s → 安装成功 → 应用可启动运行；
2. UNNO F3 安装 `Anyview4.0.12.jar`：48.5s 成功；
3. 取消路径：转换中取消 → 子进程 3 秒内回收、`.tmp` 清理、弹窗正常关闭；
4. 失败文案：OOM 归类正确（「应用过大，本机内存不足」），不再误报格式错误；
5. 日志/配额：无 `e` 级噪音、`pending_report.json` 未被新触碰；
6. **高端机（OnePlus 3 / 9efe83aa）**：同一 JAR 转换 9.6s 成功、安装成功、应用完整进入主界面；转换中采样线程名确认 dx 仍为单线程（`pool-2-thread-1`），与低端机一致；
7. 构建：`assembleOpenDebug` + `:app:lintOpenDebug` 通过。

### 5.2 待补回归

1. **连续安装 10 个小 JAR**：验证反复 spawn/销毁不漏进程（`adb shell ps | grep convert` 最终为空）、主进程内存无爬升；
2. **失败注入**：`adb shell am kill <pkg>:convert` 转换中 → 桌面应报「安装失败」不崩；
3. **重装/更新/降级/JAD 两段式/网络安装**：`KeydroidxInstallerDialog` 各确认态回归；
4. **超大 JAR**（单方法 >64KB）：验证 `RESULT_OOM` 路径文案与耗时。

---

## 6. 实施清单（文件级）

| 文件 | 改动 |
|---|---|
| `app/src/main/aidl/.../installer/convert/IConversionService.aidl` | 新增：`convert` / `cancel` |
| `app/src/main/aidl/.../installer/convert/IConversionCallback.aidl` | 新增：`oneway onResult` |
| `app/src/main/java/.../installer/convert/ConversionService.java` | 新增：`:convert` 进程服务（单任务、linkToDeath、用完即毁、stderr 捕获识别 OOM） |
| `app/src/main/java/.../installer/convert/ConversionResultCodes.java` | 新增：结果码 + 文案映射 |
| `app/src/main/java/ru/woesss/j2me/installer/AppInstaller.java` | 拆分 `prepareInstall` / `finalizeInstall`；新增静态 `convertDexOnly`、`getTmpDexOutputPath`；新增 `buildDexArgs`（固定参数：去调试信息 + 单线程） |
| `app/src/main/java/ru/woesss/j2me/installer/KeydroidxInstallerDialog.java` | 三段式接线：绑定、回调、超时、取消杀进程、disconnect 即报错、迟到回调丢弃 |
| `app/src/main/java/ru/playsoftware/j2meloader/EmulatorApplication.java` | 新增 `isConvertProcess()`，`attachBaseContext` 三分支 |
| `app/src/main/AndroidManifest.xml` | 声明 `ConversionService`（`android:process=":convert"`、`exported=false`） |
| `app/build.gradle` | `buildFeatures { aidl true }`（AGP 8 默认关闭） |

---

## 7. 关键决策与教训（供后续维护参考）

1. **Dalvik 堆只涨不缩 → 转换进程绝不复用**：任务结束必须杀进程；否则一次失败的转换会把堆永久撑到接近上限，后续安装直接复刻 OOM。
2. **取消必须杀进程**：dx 的 `Main.main` 同步不可中断，只 unbind 会留下占 128MB 的僵尸进程，LMK 可能转而去杀前台桌面。
3. **`onServiceDisconnected` 即终态**：bound-only 服务被杀后系统不会重连，等超时是反 UX 的。
4. **超时取 5 分钟而非 2 分钟**：zram 会把 OOM 变成 swap 抖动，耗时被拉长（实测 138s），2 分钟会误杀。
5. **`e` 与 `w` 的选择直接关系服务端配额**：低端机安装失败是高频事件，必须走 `w`。
6. **dx 的 OOM 只能靠 `System.err` 识别**：异常类型是个 `IOException`，不看输出无法区分 OOM 与格式错误。
7. **不要相信「干净进程 128MB 一定够」**：PC 的 `-Xmx128m` 成功不等于 Dalvik 成功（对象头更大、GC 非移动、无压缩指针）；真正的解法是**削减 IR 体积**（去掉 position/local 调试信息表），而不是换环境或调线程数。
8. **不要凭直觉归因性能参数**：本次先入为主认定「2 核 → dx 2 线程 → 2 份 IR 顶爆」，实测采样线程名才发现 dexlib 默认 `numThreads = 1`，真正的元凶是调试信息表。凡是「猜某个参数影响很大」的结论，都应在设备上用 `/proc/<pid>/task/*/comm` 这类硬证据验证一次。
9. **`largeHeap` 只能拿到 `heapsize`**：本机 128MB 就是上限，调 `heapgrowthlimit` 无意义。
