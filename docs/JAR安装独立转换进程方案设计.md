# JAR 安装独立转换进程方案设计

> 状态：评审通过（有条件）——须落实 §11.4 四件强制修改后方可实施
> 日期：2026-10-18
> 关联问题：按键机（UNNO F3 / 512MB RAM / Android 4.4）安装 uc浏览器.jar（530KB）时，桌面弹「停止运行」；安装界面永久卡在「正在安装...」

---

## 1. 背景与问题

### 1.1 现象与证据链（设备 5990a29a，2026-10-17 实测）

| 时间 | 事件 | 证据来源 |
|------|------|----------|
| 12:23:05 | 百宝箱文件选择器返回 JAR，`loadInfo` 返回 `STATUS_NEW(2)`，进入 `startInstall()`，UI 显示「正在安装...」 | 落盘日志 |
| 12:23:05 起 | `AppInstaller.install()` 在 computation 线程调用**进程内 dx**（`com.android.dx.command.dexer.Main.main`）转换 JAR→DEX | `AppInstaller.java:308` |
| 12:25:41 | 堆耗尽：`GC_BEFORE_OOM freed 0K, 1% free 129834K/131072K`（128MB 全满） | logcat |
| 12:25:41 | dx worker 线程 OOM：`Uncaught translation error: ...OutOfMemoryError: [memory exhausted]` / `1 error; aborting`，**classes.dex 从未写出** | logcat |
| 12:25:41 | 主线程在无障碍节点初始化处分配 144 字节失败 → `FATAL: OutOfMemoryError` → 桌面进程被杀 → 系统弹「停止运行」 | logcat + pending_report.json |
| — | `install` 的 Single 永不回调 → UI 永久卡「正在安装...」 | 落盘日志 |

OOM 直接位置：`com.android.dx.rop.code.RopMethod.calcPredecessors`（dx 对超大方法做控制流分析时的内存爆炸）。

### 1.2 设备画像

| 项目 | 数值 |
|------|------|
| 机型 / 系统 | UNNO F3 / Android 4.4（SDK 19） |
| 物理内存 | 412MB（MemTotal 422564 kB），开机空闲仅 ~15MB |
| 应用堆上限 | 普通 48MB（heapgrowthlimit）；`largeHeap` 已开 → 128MB（heapsize） |

### 1.3 PC 对照实验（关键结论）

在 PC（HotSpot JVM）用与设备完全相同的参数跑同一 JAR：

```
java -Xmx128m -cp dx.jar com.android.dx.command.dexer.Main
     --no-optimize --core-library --output=uc_test.dex uc_jar.jar
→ 2.3 秒转换成功
```

**JAR 不病态、dx 不病态**。设备上崩溃是三个环境因素叠加：

1. **Dalvik GC 不压缩整理**：碎片使同等数据占 2~3 倍堆；
2. **主进程基线驻留**：桌面 Activity/字体/位图先占掉一块 128MB，dx 只能用剩余部分；
3. **Dalvik 弱 JIT + 内存紧张**：PC 2.3 秒的活在设备上跑了 2.5 分钟（GC pause 1.2 秒/次）。

### 1.4 内存放大链（为什么 500KB JAR 要 128MB 堆）

```
500KB JAR（压缩）
  → 解压 ~1MB class 字节码（×2）
  → dx 解析成 IR 对象图，每条字节码膨胀为 Java 对象（×20~50）   ← 大头 1
  → IR / 索引表 / predecessors 分析工作集多份同时驻留（×2~3）   ← 大头 2
  → Dalvik 不整理内存，碎片再放大（×1.5~2）                     ← 大头 3
  → 128MB 爆掉
```

JAR 内有混淆器产出的超大方法（`n.class` 单文件 114KB、`bi.class` 74.6KB 等），正踩在 `calcPredecessors` 的最坏路径上。

---

## 2. 方案选型

| 备选方案 | 结论 |
|----------|------|
| 提高堆上限 | 不可行。`largeHeap` 已开，128MB 已是该设备 ROM 允许的上限，PC 实验证明干净环境 128MB 足够 → 问题在「被挤占」，不在「不够大」 |
| 安装前预检超大 class | 治标。阈值难校准（易误伤），且低端机上「能装的应用」仍会被误挡。降级为可选保险丝（见 §10） |
| 修 dx（dexlib 是自有 fork） | `calcPredecessors` 数据结构重写风险高；fail-fast 可作二期增强（见 §10） |
| 云端转换服务 | 可作长期增强（生态已有服务端），但依赖网络，不能作为主路径 |
| 换 D8 | 内存/速度均优于 dx，但向 Android 4.4 Dalvik 移植 D8 工程量与兼容风险大，仅作长期评估 |
| **转换挪独立进程** ✅ | **本文方案**。与 `:midlet` 进程同一套成熟模式；爆炸半径隔离；干净子进程基线极低，dx 独占全堆 |

---

## 3. 总体设计

### 3.1 目标

1. JAR→DEX 转换在 **`:convert` 独立进程**执行；转换 OOM/崩溃/被杀**不影响主进程**，桌面永不因安装闪退；
2. 低端机（128MB 堆）上像 UC 浏览器这类 JAR **大概率直接能装**（干净子进程内 dx 独占全堆，PC 实验佐证）；
3. 一切失败都有**明确用户可见的错误提示**，杜绝「永久卡在正在安装」；
4. 高内存设备速度零回退（堆由系统按设备自动分配，转换器本身不变）。

### 3.2 非目标

- 不更换转换器（仍用 `:dexlib` 的 dx，参数不变：`--no-optimize --core-library`）；
- 不改上游遗留 `InstallerDialog`（它继续走进程内 `install()`，非开发重点）；
- 不做进程内降级路径（转换服务不可用即报错，避免两套路径并存）。

### 3.3 职责划分（重要）

```
┌─ 主进程（io.github.cctyl.nokia.debug）────────────────┐
│ KeydroidxInstallerDialog（UI/按键/取消）                │
│ AppInstaller：loadInfo / finalizeInstall               │
│   （manifest 合并、图标解压、renameTo、DB 登记）        │
└──────────────┬────────────────────────────────────────┘
               │ AIDL（bindService，exported=false）
               │ convert(jarPath, dexOutputPath, callback)
               ▼
┌─ :convert 子进程（轻量，无 UI/无 DB/无字体）───────────┐
│ ConversionService：worker 线程跑 dx                     │
│   输入：srcJar 绝对路径、dex 输出绝对路径（纯参数）     │
│   输出：resultCode + dexPath / errorMessage            │
│   OOM 被catch在此进程，主进程只收到错误码              │
└────────────────────────────────────────────────────────┘
```

**转换进程只做「JAR→DEX」这一段重活**，不接触 Room/AppRepository（子进程无 DB 可用），不碰存储登记。dx 之后的落盘步骤（copy resJar、解压图标、写 manifest、`renameTo(targetDir)`、DB insert）全部留在主进程，改动面最小。

---

## 4. 详细设计

### 4.1 Manifest 变更

```xml
<service
    android:name=".installer.convert.ConversionService"
    android:process=":convert"
    android:exported="false" />
```

- `exported=false`：仅本应用可绑定；
- 转换进程同样声明在 application 级 `largeHeap` 下（现有 `android:largeHeap="true"` 对所有进程生效，无需额外配置）。

### 4.2 AIDL 接口

```java
// IConversionCallback.aidl
import ...
oneway interface IConversionCallback {
    void onResult(int resultCode, String dexPath, String errorMessage);
}

// IConversionService.aidl
interface IConversionService {
    /** 提交转换任务。立即返回，结果经 callback 异步送达。 */
    void convert(String jarPath, String dexOutputPath, IConversionCallback cb);
    /** 请求中止当前任务（用户取消）。 */
    void cancel();
}
```

错误码（定义在 AIDL 附属常量类或主进程侧）：

| 常量 | 含义 | 主进程 UI 文案 |
|------|------|----------------|
| `RESULT_OK=0` | 成功，dexPath 有效 | 继续安装流程 |
| `RESULT_OOM=1` | dx 内存不足 | 「应用过大，设备内存不足，无法安装」 |
| `RESULT_DEX_ERROR=2` | 字节码/格式错误 | 「应用文件无法转换」 |
| `RESULT_IO_ERROR=3` | 读写失败 | 「安装失败：文件读写错误」 |
| `RESULT_BUSY=4` | 已有任务在跑 | 「请等待当前安装完成」 |
| `RESULT_CANCELLED=5` | 用户取消 | 弹窗关闭，无文案 |

设计约定：

- **单任务模型**：安装弹窗同一时刻只有一个，服务同一时刻只跑一个转换，忙时直接回 `RESULT_BUSY`（简单可靠，不做排队）；
- `convert` 立即返回，dx 在 Service 内部单线程 executor 执行；
- **主进程死亡感知**：服务端对 `cb.asBinder()` 做 `linkToDeath`，主进程意外死亡时中止转换并 `stopSelf()`（避免僵尸转换进程白耗 128MB）；
- `oneway` 回调避免 binder 阻塞。

### 4.3 AppInstaller 拆分（同包内最小改动）

现有 `install()`（`AppInstaller.java:284`）拆为两段，**均保持包私有**：

```java
/** 第一段：仅跑 dx。供 :convert 进程的等价逻辑使用；主进程不再直接调用。 */
void convertDexOnly(File jar, File dexOut) throws ConverterException {
    try {
        Main.main(new String[]{"--no-optimize", "--core-library",
                "--output=" + dexOut.getAbsolutePath(),
                jar.getAbsolutePath()});
    } catch (Throwable e) {
        throw new ConverterException("Dexing error", e);
    }
}

/** 第二段：dx 成功后的全部落盘与登记逻辑（原 install() 去掉 dx 段）。 */
void finalizeInstall(SingleEmitter<Integer> emitter) throws ConverterException, IOException { ... }

/** 兼容保留：上游 InstallerDialog 继续使用的原路径（= convertDexOnly + finalizeInstall）。 */
void install(SingleEmitter<Integer> emitter) throws ... { ... }
```

- `KeydroidxInstallerDialog` 走新路径（convert 进程 + finalizeInstall）；
- `InstallerDialog`（上游遗留）不动，继续 `install()`。

### 4.4 KeydroidxInstallerDialog 接线

`startInstall()`（`KeydroidxInstallerDialog.java:558`）改为：

```
1. uiState = UI_STATE_INSTALLING（界面不变：进度条 + 「正在安装...」+ 左软键取消）
2. bindService(IConversionService)（BIND_AUTO_CREATE）
3. service.convert(srcJar 绝对路径, tmpDir + Config.MIDLET_DEX_FILE, callback)
4. 启动主进程侧超时计时（见 §4.7）
5. onResult(RESULT_OK) → installer.finalizeInstall(emitter)（RxJava computation 线程，
   复用现有 onInstallResult/onError 回调链，UI 代码零改动）
   onResult(其他) → showError(对应文案)，日志按 §4.6 分级
   onServiceDisconnected 且未收到结果 → 等待超时兜底 → showError
6. 取消（左软键/返回键）：cancelInstall() 增加 unbindService + service.cancel()
```

### 4.5 EmulatorApplication 进程分流

现有 `isMainProcess()`（`EmulatorApplication.java:284`）以「主进程 / 非主进程」二分，`:convert` 天然落入**非主进程分支**，与 `:midlet` 同款轻量初始化（日志 init、崩溃标记注册、主题/字体同步），**预期零改动或仅补注释**。评审时确认分支内没有 `:midlet` 专属的强制逻辑即可。

转换进程日志 TAG 按统一日志规范定义为 `Convert`（≤23 字符，模块短名）。

### 4.6 日志分级（遵守 AGENTS.md 统一日志规范）

| 事件 | 级别 | 理由 |
|------|------|------|
| 转换开始/成功/耗时 | `i` | 常规跟踪 |
| dx OOM、DEX 格式错误 | **`w`** | 预期内的输入问题（J2ME 应用不规范、低端机内存不足），**不得用 `e`**——避免触发崩溃上报配额（`e` 计入服务端每日 20 次） |
| AIDL 绑定失败、callback 死亡等意外 | `e` | 程序自身缺陷，应上报 |
| 用户取消 | `i` | 正常操作 |
| 转换进程内 catch 一律带 Throwable 记 `w` | 强制 | 禁止空 catch / printStackTrace |

### 4.7 超时与进程回收

- **主进程超时**：5 分钟（PC 2.3s、低端机干净堆下预计 <1 分钟；5 分钟兜底涵盖最慢机型）。超时 → unbind → `showError("转换耗时过长，安装失败")`；
- **转换进程回收**：主进程 unbind + 服务端 `stopSelf()` 后，空进程由系统自动回收；**不主动 killProcess**（`:midlet` 的 killProcess 是挂机键特殊场景，此处无必要）；
- **临时文件**：失败/取消时主进程沿用现有 `installer.deleteTemp()` + `clearCache()` 清理，无新增残留路径（子进程只写 dex 到 tmpDir）。

### 4.8 失败矩阵（评审重点）

| 场景 | 现状行为 | 新方案行为 |
|------|----------|------------|
| dx OOM（超大方法/堆不足） | 主进程被 OOM 炸死，「停止运行」 | 子进程 catch → `RESULT_OOM` → UI「应用过大，设备内存不足」，桌面存活 |
| 子进程被 LMK 杀死 | 不适用（同进程） | `onServiceDisconnected` + 主进程超时兜底 → 「安装失败」，桌面存活 |
| 子进程 native/未知崩溃 | 同上 | 同上 |
| 主进程中途死亡 | — | 服务端 `linkToDeath` 感知 → 中止转换、stopSelf，不留僵尸进程 |
| 用户取消 | dispose 但 dx 线程继续跑完（隐患） | unbind + cancel + stopSelf，进程整体回收，无残留线程 |
| 转换超时（病态慢） | 永久卡「正在安装...」 | 5 分钟超时 → 明确报错 |
| 转换成功 | 正常 | finalizeInstall 在主进程执行，与现状完全一致 |
| 转换服务绑定失败 | — | `e` 日志 + 「安装失败」，不重试不降级 |

---

## 5. 兼容性影响评估

| 维度 | 影响 |
|------|------|
| Android 版本 | AIDL/bindService/ServiceConnection 均为 API 1+，4.4~15 全兼容；**不使用** `onBindingDied`（API 26+，Lint `NewApi` 红线），子进程死亡检测靠 `onServiceDisconnected` + 超时双保险 |
| 高内存设备 | 堆由系统按 `heapsize` 自动分配，转换器/参数不变，速度零回退 |
| 多 flavor（play/open/fdroid/dev） | 无 flavor 差异代码，全部生效 |
| `:midlet` 进程 | 不受影响（互不相干）；进程存活校验 `isMidletProcessAlive` 按包名前缀匹配自有进程，新增 `:convert` 不影响其判断（校验的是 pid，非进程名枚举） |
| 外部打开 JAR（VIEW 意图）| 入口最终都汇入 `KeydroidxInstallerDialog`，自动受益 |
| 遗留 `InstallerDialog` | 不动，继续进程内 `install()` |

---

## 6. 风险与对策

| 风险 | 概率 | 对策 |
|------|------|------|
| 转换进程与主进程内存叠加，触发 LMK 杀子进程 | 低内存机中等 | 失败矩阵已覆盖（超时/disconnect → 明确报错）；子进程无 UI，被杀即回收，无损伤 |
| 干净子进程 128MB 仍不够某些巨型 JAR | 存在 | 明确报「应用过大，设备内存不足」（用户可理解），二期可上 §10 增强 |
| AIDL 回调时序（进程死亡 vs 结果竞争） | 低 | 结果以先到者为准；disconnect 后收到的迟到回调忽略 |
| 新增进程增加启动延迟 | 低 | bindService 异步，UI 先行显示「正在安装...」，与现状体感一致 |

---

## 7. 测试计划

1. **复现用例（验收基准）**：UNNO F3（5990a29a）安装 `/sdcard/Download/uc浏览器.jar` → 期望安装成功或明确报错，桌面全程存活；
2. **正常回归**：小/中 JAR 在高低端设备各一台安装成功；重装/更新/降级/JAD 路径回归（`KeydroidxInstallerDialog` 全部确认态）；
3. **失败注入**：
   - 构造含 64KB+ 单方法的 JAR → 期望「应用过大」提示；
   - 转换中 `adb shell am kill <pkg>:convert` → 期望桌面报「安装失败」不崩；
   - 转换中取消（左软键/返回键）→ 子进程回收（`adb shell ps | grep convert` 验证）、tmpDir 无残留；
   - 断网/存储不可写边界沿用现有门禁（`KeydroidxStorageGate`）。
4. **日志验收**：`adb logcat -s Convert:*`；OOM 场景确认走 `w` 不触发崩溃上报（`pending_report.json` 不新增）；
5. **Lint**：`.\gradlew.bat :app:lintOpenDebug` 必须通过（无 `-x lint`）。

---

## 8. 实施步骤与工作量

| 步骤 | 内容 | 工作量 |
|------|------|--------|
| 1 | AIDL 接口 + `ConversionService`（:convert 进程）+ Manifest | 0.5~1 天 |
| 2 | `AppInstaller` 拆分 convertDexOnly/finalizeInstall | 0.5 天 |
| 3 | `KeydroidxInstallerDialog` 接线（绑定/回调/超时/取消） | 0.5 天 |
| 4 | `EmulatorApplication` 分流确认 + 日志接入 | 0.5 天 |
| 5 | 测试计划执行（含 UNNO F3 实机） | 1 天 |
| 合计 | | **约 3 天** |

---

## 9. 评审决策点

- 【决策点 1】超时阈值 5 分钟是否合适？（可做成常量，实测后调）
- 【决策点 2】转换服务是否需要支持「一次绑定多任务排队」？（建议不做，保持单任务）
- 【决策点 3】子进程是否要复用 `EmulatorApplication` 现有非主进程分支，还是新建 `ConvertApplication`？（建议复用，评审确认分支内无 `:midlet` 专属强制逻辑）
- 【决策点 4】RESULT_OOM 文案：「应用过大，设备内存不足，无法安装」是否需要附「仅此设备」之类提示，避免用户误以为应用有问题？

## 10. 可选增强（二期，独立评审）

1. **dexlib fail-fast**：dx 解析阶段检查单方法 `code_length`，超限（阈值实测校准）直接抛干净异常，把「慢爬 2 分钟才 OOM」变成秒级失败；
2. **云端转换**：本地 OOM 时引导走生态服务端转换（需网络 + 服务端接口 + 隐私评估）；
3. **D8 评估**：长期看转换器换代（更快、更省内存），需先解决 4.4 Dalvik 兼容。

---

## 11. 评审意见（2026-10-18，二次评审，CodeBuddy）

> 评审基础：逐条对照实际代码核实——`AppInstaller.install()`（`AppInstaller.java:293`，dx 段在 322-328）、`KeydroidxInstallerDialog.startInstall()`（`KeydroidxInstallerDialog.java:582`）、`EmulatorApplication.attachBaseContext()`（`EmulatorApplication.java:80-163`）、`AndroidManifest.xml` 的 `largeHeap` 与 `:midlet` 声明、dexlib 全量源码（`com.android.dx` 无 `System.exit`）。
> 本节取代 2026-10-18 首轮评审；首轮结论中经代码核实**不成立**的两处（`System.exit` 风险、LMK 先杀 `:convert` 的判断）已在 11.5 修正。
> 2026-10-18 晚补充：在故障机（UNNO F3 / 5990a29a）上做了实机核实，数据见 **§11.8**，据此修正了 11.2.1（承诺范围）、11.2.2（内存账）、11.3（禁止进程复用）、DP1（超时保持 5 分钟）。

### 11.1 总体结论

**方案核心正确，建议采纳，但落地前必须修四件事**：① `:convert` 走 Application 三分支最简初始化；② 取消路径 killProcess 子进程；③ `onServiceDisconnected` 立即报错不等超时；④ `RESULT_BUSY` 标志强制复位。

- 核心判断成立：dx 的 `Main.main` 确实在 `AppInstaller.java:322-328` 进程内同步调用；`install()` 虽在 dx 外包了 `catch (Throwable)`，但 128MB 堆被 IR 对象图耗尽后是**全局性**失败——其他线程（实测为主线程无障碍节点分配 144 字节）随时触发 FATAL OOM，catch 住 dx 段没有用，证据链成立；
- 把 dx 挪进干净子进程是 `:midlet` 已验证的成熟模式，爆炸半径隔离；拆分边界（`convertDexOnly` / `finalizeInstall`）与现有代码的 dx 段/落盘段边界吻合，工程量 ~3 天合理；
- **主目标 #1（桌面不再因安装闪退）高置信度能达成**，这是本方案最大的价值。

### 11.2 「能不能解决问题」分项评估

#### 11.2.1 「桌面不闪退」—— 能，但范围要限定 ✅
子进程 catch OOM → `RESULT_OOM` → UI 报错，主进程存活。配合 11.4 问题 2（不装 CrashReporter）、问题 3（取消杀进程）后，失败矩阵完整。高置信度。

**范围限定**：本承诺只覆盖「因安装转换而闪退」。§11.8 实测发现该机在系统级内存枯竭时，桌面冷启动解码一张图片就会 OOM 崩溃（10-17 14:14 案例，与安装无关）。这类崩溃需要靠「降低桌面自身内存占用」另行治理，本方案不解决也不应被要求解决。

#### 11.2.2 「低端机上 UC 大概率直接能装」—— 偏乐观，实测后进一步下调 ⚠️
本节数字均来自 2026-10-18 实机实测（设备 5990a29a，详见 §11.8）。

- 首轮评审「LMK 极可能先杀 `:convert`」**经核实不成立**：被绑定服务进程优先级不低于绑定方，安装弹窗在前台时 `:convert` 处于前台级 adj；
- 首轮评审「桌面只驻留 40~60MB」**经实测被推翻**：该机长驻桌面进程 **PSS 122MB**（私有脏页 102MB、Dalvik 堆尺寸 89.5MB(91612kB) 但存活仅 15MB、Native 28MB）。实测发现根因是 **Dalvik 堆只涨不缩**——每次失败的在进程内 dx 都会把桌面堆永久撑大（这正是故障机堆已达 89.5MB 的原因；冷启动时仅 7.5MB）；
- 加上 §11.8 实测的 **150MB zram（swappiness=100）**，真实账目是：桌面 ~120MB + `:convert` dx 峰值 ~130MB ≈ 250MB 物理/交换需求，412MB 设备靠 zram 兜底。zram 只能把「OOM」换成「swap 抖动」——转换耗时会比 PC 的 2.3 秒长得多，极端时可能超出超时阈值；
- 设备侧独立复跑 dx 验证「干净 128MB 是否够」**未能完成**（ROM 的 boot classpath 限制导致 `app_process`/`dalvikvm` 直接 abort，见 §11.8）。PC 的 `-Xmx128m` 成功只证明 HotSpot 够，不能等价于 Dalvik（对象头更大、GC 非移动、无压缩指针）。

**诚实的目标措辞**：「显著提升中低端机成功率，且失败时一律给出明确提示，桌面不因安装转换而闪退」。不承诺「大概率能装」；真实成功率的唯一可信验证是实施后在 `:convert` 实机跑 `uc浏览器.jar`。验收以 §7.1 为准（「安装成功或明确报错」——这句话本来就是对的）。

#### 11.2.3 不做进程内降级路径（§3.2）—— 可接受，但有边界
内存极度紧张的设备上，子进程可能连 spawn 都起不来（或 spawn 后在 `onServiceConnected` 之前被杀）。此场景旧路径也许能侥幸跑完，新路径直接报错。考虑到降级会重新引入「桌面闪退」风险，**保持不降级是对的**，但要接受「极低端设备上安装成功率可能略降、但绝不闪退」这个权衡——目标 #1 优先于成功率。

### 11.3 「会影响高内存设备的速度吗」

**增量仅一次进程 fork + Application 初始化（约 100–300ms），dx 本体完全不变，对高内存设备可忽略。** 前提是 11.4 问题 1 落地（否则 else 分支的 ACRA + 签名校验 IPC 会白白拖慢每次绑定）。

| 项 | 高端机开销 | 说明 |
|---|---|---|
| Zygote fork + `Application.attachBaseContext` | ~100–300ms 一次性 | 若按问题 1 走最简分支，仅 MultiDex（debug）+ 基础注入；若误走 else 分支则多付 ACRA/签名 IPC——见问题 1 |
| AIDL binder | 微秒级 | 相对 dx 可忽略 |
| dx 本体 | **完全不变**（同 jar、同 `--no-optimize --core-library`） | 关键承诺，文档到位 |
| `finalizeInstall` | 不变 | 仍在主进程 |

唯一可感知场景：**连续安装多个小 JAR**——单任务模型 + unbind 即销毁导致每次都重新 spawn。可接受。

> **注意（实测后收回的一项优化建议）**：不要改成「延迟 N 秒 `stopSelf` 以复用进程」。§11.8 实测证明 Dalvik 堆只涨不缩——一次失败/中断的转换会把 `:convert` 的堆永久撑到接近上限，复用该进程会让下一次安装直接复刻今天的 OOM。**每次安装必须用全新进程，任务结束即销毁。**

### 11.4 必须修改的实现细节（会被低内存/一致性场景反咬）

#### 问题 1：`:convert` 复用 else 分支会跑 ACRA —— 错误且浪费 ⚠️⚠️
已核实：`EmulatorApplication.java:92-93` 的 `KeydroidxCrashReporter.install(this)` + `installCrashHandler()` 位于 `isMainProcess()` 判断**之前**，对所有进程生效；else 分支（`EmulatorApplication.java:156-160`）调用 `initAcra()`，内含 `ACRA.init(...)`、`isSignatureValid()`（`PackageManager.getPackageInfo` IPC，代码注释自己写明「签名校验等 IPC 较慢」）、再次 `installCrashHandler()`。

对一个**只活几秒、无 UI、无崩溃上报价值**的转换进程，这会：浪费几百 ms IPC 拖慢每次绑定；给短命进程挂长生命周期组件，语义错误；并引出 问题 2 的配额风险。

§4.5「预期零改动或仅补注释」与决策点 3「建议复用」均太轻率——else 分支是为 `:midlet`（长生命周期游戏进程）写的。

**建议（强制）**：新增 `isConvertProcess()`（cmdline 含 `:convert`，与 `isMainProcess()` 同款 `/proc/self/cmdline` 读法），`attachBaseContext` 改三分支：

- 主进程：现状；
- `:midlet`：现状（含 `initAcra`）；
- `:convert`：**仅**做最小初始化（`ContextHolder`、CrashReporter 是否安装见问题 2；**补 `KeydroidxLog.init`** 见问题 5），**不做** `initAcra`、**不做** `KeydroidxFeedback.init`、**不做** 主题/字体/夜间模式注入（无 UI）。

#### 问题 2：转换进程是否装 CrashReporter —— 文档回避了，必须明确 ⚠️
`KeydroidxCrashReporter.install(this)` 在分支判断之前执行（`EmulatorApplication.java:92`）。若 `:convert` 保持现状，其未捕获异常（native SIGSEGV、逃逸 OOM、dx worker 线程未捕获）会走 `fileCrash` → 落 `pending_report.json` → 下次主进程启动 `uploadPendingIfAny` 上传 → **计入服务端每日 20 次配额**。而低端机装大 JAR 失败是高频场景，配额被刷爆会连带手动反馈一起挂（服务端红线见 AGENTS.md）。

§4.6「catch 内用 `w` 不用 `e`」方向正确，但只覆盖被 catch 路径；§4.8 失败矩阵对「子进程 native/未知崩溃」只写 disconnect + 超时，没写崩溃标记去向。

**建议（二选一，写死进文档）**：

- **(A) 推荐**：`:convert` **不装** `KeydroidxCrashReporter` / `installCrashHandler`。转换是确定性操作，失败模式已知（OOM/格式错/IO），`RESULT_*` 码 + 主进程侧 `e` 日志已足够定位，不需要崩溃上报；子进程 native 崩溃本也抓不到 Java 栈。配额绝对安全。
- (B) 仍装，但在 `KeydroidxCrashReporter` 内按进程名豁免 `:convert`（不写 `pending_report.json`），并承认未捕获转换崩溃仅落盘不上报。

**本评审选定 (A)**，并据此修订 §4.8 失败矩阵：「子进程 native/未知崩溃」一行的服务端副作用为「无（不装 CrashReporter）」。

#### 问题 3：取消不能真正停掉 dx，会留大堆僵尸子进程 ⚠️⚠️
已核实：dx 的 `Main.main` 同步不可中断（现有代码注释亦承认「dispose 只会中断 computation 线程，dexer 可能仍在收尾」）。§4.7「不主动 killProcess」+ §4.4 取消仅 `unbind + cancel()` 的后果：用户取消后 dx 继续跑满峰值 → `:convert` 变空进程但堆不立即释放 → 412MB 设备上 LMK 可能转而去杀前台桌面——**把「取消」变成「桌面被杀」，比现状更糟**。

**建议（强制）**：取消路径与「主进程死亡」路径（服务端 `linkToDeath` 触发）均执行 `Process.killProcess(childPid)` + `stopSelf()`。`:convert` 是独立子进程，杀之安全、立即释放物理内存；随后主进程走 `onServiceDisconnected` 错误路径（用户取消无文案，异常终止报「安装失败」）。`:midlet` 的 killProcess 先例已验证此模式可行。

#### 问题 4：`onServiceDisconnected` 不应等超时 ⚠️
§4.4 / §4.8「disconnect 且未收到结果 → 等待超时兜底」是反 UX 的：bound-only 服务进程被杀后**系统不会重连**，`onServiceDisconnected` 在此场景 = 进程已死 = 终态，让用户盯着「正在安装...」等 5 分钟毫无道理。

**建议（强制）**：`onServiceDisconnected` 立即 `showError("安装失败")`。长超时仅保留给「`onServiceConnected` 一直未回调」（spawn 卡死）一种场景；阈值维持 5 分钟（见 DP1 修正理由）。

#### 问题 5：`RESULT_BUSY` 可能永久残留 ⚠️
单任务模型下 busy 标志若因异常路径（取消未杀进程、子进程崩溃前的最后状态）未复位，后续安装将永远拿到 `RESULT_BUSY`，用户看到「请等待当前安装完成」却永远等不到。

**建议（强制）**：服务端在任务结束（成功/失败/取消/客户端 `linkToDeath`）时于 `finally` 中复位 busy 标志；配合问题 3 的 killProcess 后，BUSY 不应跨任务残留。测试计划补一条「异常路径后再次安装」用例。

### 11.5 次要问题与首轮修正

6. **首轮修正：`:convert` 日志不落盘**。`KeydroidxLog.init(this)` 仅在主进程分支（`EmulatorApplication.java:134`），`:midlet` 也不落盘。§7.4 的「`adb logcat -s Convert:*`」验收只覆盖 logcat；转换进程的 `i/w` 不会进反馈 zip。**建议**：`:convert` 分支补 `KeydroidxLog.init(this)`（轻量、无 IPC），但注意两进程并发追加同一日志文件的极低概率轮转竞争，可接受。§4.6 的日志分级表维持不变。

7. **首轮修正：`System.exit` 风险不成立**。已对 dexlib 全量搜索：`com.android.dx` **无任何 `System.exit` / `Runtime.getRuntime()` 调用**。本 fork 的 `Main.main` 必然正常返回或抛异常，首轮评审该担忧作废。问题 4 的「disconnect 即报错」仍应保留，理由简化为「进程被杀的唯一可观测信号」。

8. **`:convert` 进程跑在 DEBUG 的 `MultiDex.install` 下**（`EmulatorApplication.java:83-85` 对全进程生效）：debug 变体每次 spawn 多付一次 multidex 安装，release 无此开销。已知悉即可，不必处理。

9. **`install()` 前置段归属（已在 §4.3 基础上细化）**：已核实 `AppInstaller.java:310-321` 把 `tmpDir` 创建、`srcJar==null` 时的 `downloadJar()` + `loadManifest` + `STATUS_UNMATCHED` 提前返回全部揉在 dx 之前。拆分后这段必须整体留在主进程、在 `bindService` 之前完成（含 `appRepository.isReady()` 门禁，`:convert` 无 DB），`convertDexOnly` 只保留纯 dx 段。实现时特别注意 `STATUS_UNMATCHED` 的提前返回分支不能丢。

10. **`srcJar` 路径约束**：`convert(jarPath, ...)` 传绝对路径的前提是 srcJar 已是真实文件。已核实 `loadInfo` 内 `FileUtils.getFileForUri` / `parseKjx` / `downloadJad` 均已把各种来源落到本地文件，install() 拿到的 `srcJar` 必是文件系统路径，无回归。文档加一句约束即可：「SAF/content URI 必须在主进程先落盘为文件，再传绝对路径给转换进程」。

11. **测试计划补充**：§7 增加两条——
    - 「异常路径后再次安装」：模拟 BUSY 残留场景（如转换中杀 `:convert` 后立即重装），验证第二次安装正常；
    - 「高端机连续安装 10 个小 JAR」：验证单任务模型反复 spawn/销毁不漏进程（`adb shell ps | grep convert` 最终为空）、主进程内存无爬升。

12. **文档行号勘误**：`AppInstaller.install()` 实际在 `AppInstaller.java:293`（dx 段 322-328），`startInstall()` 实际在 `KeydroidxInstallerDialog.java:582`，非文档 §1.1/§4.3/§4.4 所写的 284 / 308 / 558。

13. **Lint 红线**：文档承诺不用 `onBindingDied`（API 26+）、不 `-x lint`，符合 AGENTS.md。OK。

### 11.6 决策点回应（最终）

- **DP1（5 分钟超时）**：`onServiceDisconnected` 立即报错（问题 4）；仅「`onServiceConnected` 未回调」保留长超时。阈值**维持 5 分钟**——二次评审原本建议降到 2 分钟，但 §11.8 实测该机有 150MB zram（swappiness=100），dx 峰值会被 swap 吸收而不是 OOM，转换耗时可能显著拉长（现状在进程内跑了 2.5 分钟才耗尽堆），2 分钟会误杀本可成功的任务。建议做成常量，并在 UI 上显示已用时长 + 可取消。
- **DP2（单任务排队）**：同意不做排队，但须落实 11.4 问题 5 的 busy 复位。安装弹窗本就互斥。
- **DP3（复用 vs 新建 ConvertApplication）**：两者都不选——**三分支**。`:convert` 走最简初始化（问题 1）：不跑 `initAcra`/Feedback/主题字体，补 `KeydroidxLog.init`，是否装 CrashReporter 按问题 2 选 (A) 不装。
- **DP4（OOM 文案）**：主文案「应用过大，本机内存不足，无法安装」，附次要提示「可在更高配置的设备上重试」，避免用户误判 JAR 文件损坏（同一 JAR 换设备可装）。

### 11.7 一句话评审

**方案核心（独立进程跑 dx）正确且值得做，能可靠消除「安装闪退桌面」，对高内存设备速度影响可忽略（仅一次进程初始化 ~100-300ms）。落地前必须完成四件事：Application 三分支（`:convert` 最简初始化 + 不装 CrashReporter）、取消/客户端死亡路径 killProcess 子进程、`onServiceDisconnected` 立即报错、busy 标志 finally 复位；并且每次转换必须用全新进程（Dalvik 堆只涨不缩，不可复用）。首轮评审中「LMK 先杀 `:convert`」与「`System.exit` 风险」两条经代码核实不成立；二次评审中「桌面基线 40~60MB」与「超时降到 2 分钟」两条经实机实测不成立。改完即可进入实施。**

### 11.8 实机核实记录（2026-10-18，UNNO F3 / 5990a29a）

#### 11.8.1 设备画像（实测，与 §1.2 对照）

| 项 | 实测值 | 说明 |
|---|---|---|
| 系统 / SDK | Android 4.4.4 / 19 | 与文档一致 |
| 运行时 | **`libdvm.so`（Dalvik）**，非 ART | 坐实「GC 不整理」前提 |
| MemTotal | 422564 kB（412MB） | 与文档一致 |
| MemFree / SwapFree | **4.7MB / 98MB** | 开机空闲比文档的 ~15MB 还紧 |
| zram | **`/dev/block/zram0` 150MB，已用 55MB，swappiness=100** | 文档 §1.2 未提及，见 11.8.3 |
| `dalvik.vm.heapsize` / `heapgrowthlimit` | 128m / 48m | 应用 `flags` 含 `LARGE_HEAP`，各进程上限 128MB |
| 存储 | /data 剩余 1.5G | 非瓶颈 |

#### 11.8.2 桌面进程内存（推翻「基线 40~60MB」）

| 场景 | PSS | Dalvik 堆尺寸 / 存活 | Native / GL |
|---|---|---|---|
| 冷启动后 8 秒 | **约 33MB** | 7.5MB / 7.0MB | 6MB / 4.7MB |
| 故障机长驻态（12:25 崩溃前后） | **122MB** | **89.5MB / 15MB** | 28MB / 7.9MB |

关键结论：**Dalvik 堆尺寸只涨不缩**——存活仅 15MB，堆却扩张到 89.5MB（接近 128MB 上限）。冷启动空闲 60 秒内堆仅从 7.5MB 涨到 7.58MB（与安装无关），因此 89.5MB 的膨胀**极可能由失败的在进程内 dx 自己造成并永久保留**。这既是「现状为什么只剩 ~38MB 余量」的直接解释，也是本方案「把膨胀关进短命子进程」的最强论据；同时反证了「复用 `:convert` 进程」不可行。

#### 11.8.3 当天真实失败模式（不止一种）

| 时间 | 入口 | 结果 |
|---|---|---|
| 12:23 | `KeydroidxInstallerDialog` | 12:25:41 主线程 FATAL OOM（`onInitializeAccessibilityNodeInfoInternal` 分配 144 字节失败）→ 「停止运行」，与 §1.1 证据链一致 |
| 13:54 | 日志栈为 `InstallerDialog$$ExternalSyntheticLambda0`（上游遗留弹窗） | 13:56:42 `ConverterException: Dexing error`，cause 为 `Main.main(Main.java:195)` 的 `IOException` → **优雅报错，未崩进程** |
| 14:04 | 同上 | 14:07:02 同上，优雅报错 |
| 14:13 | `KeydroidxInstallerDialog` | 14:14:48 桌面 Activity 重建，1.7 秒后 inflate `HorizontalScrollView` 时 `BitmapFactory.nativeDecodeAsset` OOM → 崩溃（系统级内存枯竭，与安装动作无直接因果） |

三条推论：
1. 现状「失败」有两种形态：**崩进程** 与 **优雅报错**，取决于当时剩余堆/物理内存；文档只描述了前者；
2. `:convert` 方案消除的是「崩进程」形态及其连带的桌面状态丢失；
3. 14:14 那条说明**桌面本身在 0 可用内存时就会崩**，需要独立治理（例如压缩桌面位图/字体驻留、减少 GL 与 Native 占用），不在本方案范围。

#### 11.8.4 未完成的验证与后续做法

尝试在设备上以独立 VM（`dalvikvm` / `app_process`，指向 APK 内的 dx dex）复跑 `uc浏览器.jar` 以测「干净 128MB 是否够」，三种方式均被 ROM 限制挡住：

- `dalvikvm -cp` / `CLASSPATH` / `-Djava.class.path` 均不生效（`DexPathList` 为空）；
- `app_process` 在 shell 下于 `AndroidRuntime::startReg` → `jniRegisterNativeMethods` 处 `SIGABRT`（缺 `BOOTCLASSPATH`；显式补全后仍 abort），而 `CLASSPATH=/system/framework/am.jar app_process ...` 是正常的，说明是系统对非系统 classpath 的限制，不是我们的 dex 有问题。

该验证只能等 `:convert` 落地后实机做，建议验收时用以下命令记录硬指标：

```
adb -s <serial> shell am start -n io.github.cctyl.nokia.debug/ru.playsoftware.j2meloader.nokia.KeydroidxDesktopActivity
# 安装过程中另开窗口
adb -s <serial> shell "dumpsys meminfo io.github.cctyl.nokia.debug | grep -E 'Dalvik Heap|TOTAL:'"
adb -s <serial> shell "cat /proc/meminfo | grep -E 'MemFree|SwapFree'"
adb -s <serial> shell "ps | grep -E 'convert|nokia'"
```

判定标准：转换成功 或 `RESULT_OOM` 明确报错；桌面进程 pid 全程不变；`:convert` 结束后进程消失、`/data/.../.tmp` 无残留；`/proc/meminfo` 的 SwapFree 下降幅度可反映 dx 真实物理需求。

#### 11.8.5 另一项待确认（实施前）

源码中 `InstallerDialog` 已无调用点（仅 `KeydroidxInstallerDialog` 注释提及），但 13:54/14:04 的日志栈显示安装确实走了它 → 设备上安装的 APK 可能是旧构建，或仍存在未覆盖入口。实施前请用当前构建复测「百宝箱安装 / 应用列表重装 / 外部 VIEW 打开 JAR / JAD 两段式」四条入口，确认全部落在 `KeydroidxInstallerDialog`，否则 `:convert` 会留下仍能在主进程跑 dx 的旁路。

