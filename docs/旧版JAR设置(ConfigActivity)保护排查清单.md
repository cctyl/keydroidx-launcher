# 旧版 JAR 设置（含全局 JAR 设置）保护排查清单

> 用途：按键机版「JAR 全局设置」改造期间及以后，任何提交前都按本文档核对，确保**只改 UI、不动旧版 JAR 设置的逻辑**。
>
> 保护对象：`config.ConfigActivity` 承载的旧版 JAR 设置，共两种形态，共用同一个类：
> - **全局 JAR 设置**：`ACTION_EDIT_PROFILE` + `nokia_global`（`isGlobalProfile = true`），入口为按键机版设置页末行「原版设置界面」
> - **单应用配置编辑**：配置列表（`ProfilesActivity`）进入某个 profile；按键机版单应用设置页的「原版设置界面」也走这里
>
> 入口变化（2026-10）：百宝箱「JAR全局设置」格子与单应用的「选项 → 设置」**已改为进入按键机版界面**
> （`nokia/KeydroidxJarGlobalSettingsActivity`），旧界面不再直接暴露在百宝箱一级入口，
> 而是作为新界面里的「原版设置界面」兜底入口保留。旧界面本身与 `openGlobalSettings()` 逻辑未改动。
>
> 原则：旧界面与其依赖的配置模型、存储、对话框、布局、J2ME 运行时属于"骨架"，只允许新增新 UI 文件，不允许修改这些文件的逻辑。

---

## 一、排查流程（每次提交前）

```powershell
cd keydroidx-launcher

# 1. 列出本次改动涉及的文件
git diff --name-only <起始提交>..HEAD

# 2. 逐行对照表 A（禁止修改）
#    命中任意一项 => 本次改动不合规，必须回退

# 3. 命中表 B（共享类）=> 打开 diff 确认只改了注释/javadoc，方法体零改动

# 4. 命中表 C（新 UI）=> 可自由修改

# 5. 命中表 D（J2ME 运行时）=> 除注释外禁止修改
```

判定标准：**表 A 命中 0 个**，表 B 仅注释改动，表 D 仅注释改动，即视为未影响旧界面逻辑。

---

## 二、表 A：旧界面核心文件（禁止修改）

| 类别 | 文件 |
|---|---|
| 旧界面入口（全局 JAR 设置 / 单应用配置编辑共用） | `app/src/main/java/ru/playsoftware/j2meloader/config/ConfigActivity.java` |
| 配置列表入口 | `app/src/main/java/ru/playsoftware/j2meloader/config/ProfilesActivity.java` |
| 配置列表适配器 | `app/src/main/java/ru/playsoftware/j2meloader/config/ProfilesAdapter.java` |
| 配置模型 | `app/src/main/java/ru/playsoftware/j2meloader/config/ProfileModel.java` |
| 配置读写 | `app/src/main/java/ru/playsoftware/j2meloader/config/Config.java` |
| Profile 实体 | `app/src/main/java/ru/playsoftware/j2meloader/config/Profile.java` |
| Profile 管理 | `app/src/main/java/ru/playsoftware/j2meloader/config/ProfilesManager.java` |
| 旧加载配置弹窗 | `app/src/main/java/ru/playsoftware/j2meloader/config/LoadProfileDialog.java` |
| 旧保存配置弹窗 | `app/src/main/java/ru/playsoftware/j2meloader/config/SaveProfileDialog.java` |
| 旧改名弹窗 | `app/src/main/java/ru/playsoftware/j2meloader/config/EditNameDialog.java` |
| 旧着色器调节弹窗 | `app/src/main/java/ru/playsoftware/j2meloader/config/ShaderTuneDialog.java` |
| 着色器模型 | `app/src/main/java/ru/playsoftware/j2meloader/config/ShaderInfo.java` |
| 键位映射编辑器 | `app/src/main/java/ru/playsoftware/j2meloader/settings/KeyMapperActivity.java`（旧界面 `showKeyMappings` 入口打开，读写键位配置） |
| 旧界面基类 | `app/src/main/java/ru/playsoftware/j2meloader/base/BaseActivity.java` |
| 旧界面布局 | `res/layout/activity_config.xml` |
| 旧配置列表布局 | `res/layout/activity_profiles.xml`、`res/layout/list_row_profile.xml` |
| 旧弹窗布局 | `res/layout/dialog_load_profile.xml`、`dialog_save_profile.xml`、`dialog_change_name.xml`、`dialog_shader_tune.xml`、`dialog_shader_tune_item.xml` |
| 旧色板 | `yuku.ambilwarna.AmbilWarnaDialog`（第三方依赖 `com.github.yukuku:ambilwarna:2.0.1`，旧界面的 HSL 取色器，不可替换为新色板 `KeydroidxColorPaletteDialog`） |

> 注意：`ConfigActivity` 继承的是 `base/BaseActivity`，**不继承** `KeydroidxCompatBaseActivity`。任何针对按键机基类的改动都不会作用于旧界面。
>
> 「全局 JAR 设置」没有独立的类：`KeydroidxGlobalProfile.openGlobalSettings()` 打开 `ConfigActivity`，全局身份由 `KeydroidxGlobalProfile.PROFILE_NAME = "nokia_global"` 判定（`ConfigActivity` 第 111 行）。因此修改 `nokia_global` 名称常量或 `openGlobalSettings` 等同于修改旧界面入口。
> 该方法现在由按键机版设置页的「原版设置界面」调用（`KeydroidxJarGlobalSettingsActivity.openLegacySettings()`），调用前会先 `persist()` 落盘。

---

## 三、表 B：旧界面依赖的共享类（修改前必须评审）

| 类 | 旧界面用途 | 修改风险 |
|---|---|---|
| `nokia/KeydroidxGlobalProfile` | 全局 profile 名称 `nokia_global`、自动同步键位 | 改常量或同步逻辑会影响旧界面的 profile 解析与默认配置 |
| `nokia/KeydroidxKeyBinding` | 旧弹窗的按键解析（`ShaderTuneDialog`、`LoadProfileDialog`、`SaveProfileDialog`、`EditNameDialog`、`Config`） | 改 keyCode 映射会改变旧弹窗的操作键 |
| `nokia/KeydroidxSettingsStorage` | `ConfigActivity` 判断是否触屏模式（4 处）：决定默认画布 240×320、强制关闭虚拟键盘开关 | 改 `isTouchMode` 会直接改变旧界面的默认值与开关状态 |
| `nokia/KeydroidxTouchWindowController` | `ConfigActivity` 计算键盘高度与屏幕总高 | 改计算会影响旧界面初始屏幕尺寸 |
| `io.github.cctyl.nokia.common.log.KeydroidxLog` | 日志输出 | 无行为影响，但不要改接口 |
| `util/FileUtils` | 配置文件复制、删除（`ProfilesManager`、`ConfigActivity` 都用它） | 改删除/复制语义会影响旧界面的加载与重置 |
| `util/XmlUtils` | 键位布局 XML 序列化（`ProfilesManager` 保存/加载按键布局） | 改序列化会破坏已保存的键位文件 |
| `util/SparseIntArrayAdapter` | 键位映射的 JSON 适配（`KeyMapperActivity`） | 改序列化会破坏键位配置 |

判定方法：命中表 B 时，`git diff` 必须只有注释/javadoc 变化；出现任何方法体、常量、字段改动即视为影响旧逻辑，需要单独评审。

---

## 四、表 C：新 UI 文件（可自由修改）

| 文件 | 说明 |
|---|---|
| `nokia/KeydroidxJarGlobalSettingsActivity.java` | 按键机版 JAR 设置主界面：同一 Activity 承载全局设置（`templates/nokia_global`）与单个 JAR 设置（`configs/<jar 目录名>`）两种形态 |
| `nokia/KeydroidxColorPaletteDialog.java` | 新界面 4×4 色板 |
| `nokia/KeydroidxCompatBaseActivity.java` | 按键机 UI 兼容基类（桌面、新设置共用） |
| `nokia/KeydroidxDesktopActivity.java` | 按键机桌面 |
| `nokia/KeydroidxPageFragment.java` | 按键机页面骨架 |
| `nokia/KeydroidxFontSettingsFragment.java` | 桌面字体设置 |
| `nokia/StatusBarController.java` | 按键机顶栏（信号/电量） |
| `res/layout/activity_keydroidx_jar_settings.xml` | 新设置界面布局 |
| `res/layout/keydroidx_bottom_bar.xml` | 按键机底栏 |

---

## 五、表 D：J2ME 运行时（禁止修改，专项除外）

以下类直接读取 `ProfileModel`（`params.*`），是新界面所有设置项的最终消费方：

| 文件 | 消费的配置 |
|---|---|
| `shell/MicroActivity.java` | 启动加载 profile、density 吸附（仅允许改注释） |
| `shell/MicroLoader.java` | JAR 启动时读配置 |
| `lcdui/Font.java` | 三档字号、`fontApplyDimensions`、`fontAA`（`Font.applySettings`） |
| `lcdui/keyboard/VirtualKeyboard.java` | 虚拟键盘布局、颜色、透明度、延迟等 |
| `lcdui/keyboard/KeyMapper.java` | 键位映射默认表与序列化 |
| `lcdui/Displayable.java` | 屏幕尺寸/全屏状态 |
| `lcdui/Screen.java` | 屏幕、标题栏、软键绘制 |
| `lcdui/Item.java`、`lcdui/ChoiceGroup.java`、`lcdui/TextFieldImpl.java` | 字体与输入相关设置 |

> 这些类把"新界面写的配置"变成实际运行表现。新界面只负责写配置，不得改动消费逻辑。

---

## 六、表 E：共享资源（改动前确认旧界面是否引用）

| 资源 | 注意事项 |
|---|---|
| `res/values/strings.xml` | 旧界面使用 `pref_*`、`PREF_*` 等文案；新增文案请追加，不要重命名或改写已有 key |
| 安装流程布局/弹窗（`dialog_installer.xml` 等） | 属于 JAR 安装流程，不在本次改造范围 |
| 主题/颜色资源 | 旧界面使用系统主题，新界面自绘；不要把两者混用 |

---

## 七、历史审核记录

| 提交范围 | 表 A 命中 | 表 B 命中 | 表 D 命中 | 结论 |
|---|---|---|---|---|
| `6858e04..fa114e1`（11 个提交） | 0 | `KeydroidxSettingsStorage`（仅 1 行 javadoc：`{@link KeydroidxBaseActivity#attachBaseContext}` → `KeydroidxCompatBaseActivity`） | `MicroActivity`（仅 1 行注释，类名引用更新） | 未影响旧界面逻辑；旧界面触屏冒烟（复选框、旧 HSL 色板、滚动、返回）通过，无 FATAL |

复核命令：

```powershell
git diff --name-only 6858e04^..fa114e1
git diff 6858e04^..fa114e1 -- app/src/main/java/ru/playsoftware/j2meloader/config app/src/main/java/ru/playsoftware/j2meloader/base
```

第二条命令输出为空，即证明旧界面代码目录零改动。

---

## 八、已知边界

- 旧界面与按键机界面**共享配置文件**（`templates/<profile>/config.json`）。修改配置值属于运行行为，不是代码改动，本文档只约束代码与资源。
- 新界面「加载配置文件」会写当前 profile，与旧界面的加载逻辑调用同一个 `ProfilesManager.load` 路径，不构成对旧逻辑的修改。
- `KeydroidxSettingsStorage` 是唯一被旧界面引用的新体系类，历史原因来自触屏模式适配（`66a6b98`、`35316ff`），后续若需重构该类，必须先评估旧界面 4 处 `isTouchMode` 调用。
