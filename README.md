# Pixel Plugin Tuner — Dual Shade 与息屏显示的 LSPosed 模块

一个面向已 root 的 Pixel 测试机的实验性 LSPosed 模块。它把系统在构建期裁掉的
**Dual Shade（通知与快捷设置各自独立展开）** 切换点补回来，并把 Pixel 的
**熄屏显示（Always-on Display）** 原厂设置页接进 App；功能入口是一个参考
Pixel 系统设置、按 Material 3 Expressive 原则精简的插件主页。

## 应用身份

| 项目 | 值 |
| --- | --- |
| 应用名称 | **Pixel Plugin Tuner** |
| Application ID / namespace | **`com.panl.hook.pixel.plugin.tuner`** |
| 版本 | 1.5.0（versionCode 17） |
| minSdk | **36**（Android 16） |
| targetSdk / compileSdk | **37** / **37** |
| Xposed 入口 | `com.panl.hook.pixel.plugin.tuner.hook.DualShadeHook` |
| Hook 广播 Action | `com.panl.hook.pixel.plugin.tuner.action.HOOK_PING` |
| LSPosed 作用域 | `com.android.systemui`、`com.android.settings` |

> 旧包名 `io.github.dualquickpanel` 的版本已从实机卸载；LSPosed 数据库里可能还留有
> 一条无启用状态、无作用域的旧模块记录，不影响使用，LSPosed 重启后会自动清理。

## 当前实机

| 项目 | 值 |
| --- | --- |
| 设备 | Google Pixel 9 Pro XL（`komodo`） |
| 系统版本 | **Android 17**，API 37（`DP21.261204.009`，`user`，`DEV`） |
| 安全补丁 | 2026-12-05 |
| Root | KernelSU 3.3.2（`3.3.2-8-gaa2bf79f`） |
| LSPosed | v2.2.2 (7982)，API 102 |
| 状态 | 新包已安装、已启用；`pixel_tuner_transparent_shade_panel=1`（双面板外层底板与合并样式下半部遮罩均已移除）；`config_dozeSupportsAodWallpaper=true`；SystemUI 与 Settings 已注入。验证息屏时 `doze_always_on=1`、`doze_always_on_wallpaper_enabled=1`；当前用户已关闭熄屏显示（`doze_always_on=0`） |

> 任务里写的是「Android 18 系」，但实机 `getprop`、LSPosed Manager 和系统构建号均
> 报告 **Android 17 / API 37**（LSPosed Manager 显示 `17 Preview (API 37.2)`）。
> 本模块和验证记录以实机实际版本为准。

## 交付物

- `artifacts/Pixel-Plugin-Tuner-v1.5.0.apk` — 可安装的 debug 签名 APK
- `artifacts/SHA256SUMS.txt` — APK / 源码包的 SHA-256
- `artifacts/Pixel-Plugin-Tuner-v1.5.0-source.zip` — 干净源码包（不含缓存与构建产物）
- `artifacts/screenshots/` — 实机截图（深浅主题主页、系统界面内页、息屏显示页面、桌面图标深浅模式、原厂设置页、两个独立面板、关闭回退）
- `artifacts/verification/` — 设备、LSPosed 状态、Hook 日志、edge-to-edge 窗口信息、崩溃缓冲区记录
- 工程源码：本目录（`app/src/main/java/com/panl/hook/pixel/plugin/tuner`、`app/src/main/res`、`app/src/main/assets`）
- 逆向与界面研究材料：`research/`（反编译代码、AOSP 参考源码、APK 资源表等）

## 隐藏功能确实存在，并且已经恢复

参考的 Android Authority 文章描述了 Android 16 QPR1 测试版里「Separate（分隔）」
布局的字符串与设置页。实机的 Android 17 Preview 构建里，这条功能链基本完整地
保留着，但对外入口被藏起来了：

1. **Settings 的可用性被硬编码为不可用。**
   `com.android.settings.system.ShadePanelsPreferenceController$Companion`
   的 `getDualShadeAvailability$Settings_core__android_common(Context)` 会直接
   返回 `2`（不可用）并记录 `Dual Shade is disabled`。所以
   「设置 → 通知 → 通知和快捷设置」页面不会出现。
2. **SystemUI 的 Dual 分支在构建时被裁掉。**
   `com.android.systemui.dual_shade` feature flag 在 release 优化构建中被折叠为
   false，导致实机的 `ShadeModeInteractorImpl.getShadeMode()` 只会返回
   `Single` / `Split`，并且场景配置不再登记两个独立的 Overlay：
   `Overlays.NotificationsShade` 与 `Overlays.QuickSettingsShade`。
3. **只写 `dual_shade=1` 不够。** 我们先把 `Settings.Secure.dual_shade` 设为 1，
   重启 SystemUI；界面仍保持原来的单面板形态。因为缺失的是运行时的模式判断和
   Overlay 登记，不只是设置值。

同时，Dagger 里两个 Overlay 的内容 provider、相关 composable、转场和
`ShadeConfigRepository` 的 `dual_shade` 设置观察都还在。因此模块只补回三个决策点：

| Hook | 目标 | 作用 |
| --- | --- | --- |
| Settings 入口 | `ShadePanelsPreferenceController$Companion.getDualShadeAvailability$Settings_core__android_common` | 返回 `0`（可用），恢复原厂设置页 |
| SystemUI 模式 | `ShadeModeInteractorImpl.getShadeMode()`、`isFullWidthShade()` | 读取与系统相同的 Compose 状态；仅当 `dual_shade=1` 时返回 `ShadeMode.Dual`，并采用 `ShadeConfigRepository.isFullWidthShade`；否则严格沿用原公式 |
| SystemUI 场景配置 | `SceneContainerFrameworkModule_Companion_ContainerConfigFactory.containerConfig()` 的返回结果 | 向 `SceneContainerConfig.overlayKeys` 补回 `NotificationsShade` 与 `QuickSettingsShade` |

模块不会修改系统分区、APK 或资源。`dual_shade=0` 时所有模式 Hook 都走回系统原有
的 Single / Split 公式。若某个目标类或方法不存在，Hook 安装失败会安全地保持原状。

此外，模块在 SystemUI 的 `Application.onCreate` 中注册一个仅用于健康检查的动态
receiver。主页在 Hook 不可用时显示一条简短提示；该广播不接受任何修改系统状态的命令。

## 实机验证结果（Pixel Plugin Tuner 1.3.5）

记录时间：2026-12-19，Asia/Shanghai。

| 验证 | 结果 |
| --- | --- |
| 应用身份 | `aapt2`：package=`com.panl.hook.pixel.plugin.tuner`，versionName=1.3.5，versionCode=11，minSdk=36，targetSdk=37，application-label=`Pixel Plugin Tuner`；`assets/xposed_init` 指向新入口 |
| 安装 | 旧包已卸载，新包安装成功；`/data/adb/lspd/config/modules_config.db` 中 `modules_state=(user 0, enabled 1)`；scope 只有 `com.android.settings`、`com.android.systemui` |
| Hook 注入 | SystemUI 新进程的日志出现 `[DualQuickPanel] SystemUI hooks installed` 与 `Dual Shade overlays registered`，日志的模块名已是 `com.panl.hook.pixel.plugin.tuner`；主页在 Hook 正常时不显示错误提示 |
| 主页层级 | 根页为系统设置式大标题页眉 + 三张独立圆角功能卡：「系统界面」（副标题「双面板开关与预览」）、「息屏」（副标题「熄屏显示与锁屏壁纸」）与「重启系统界面」；点按「系统界面」进入同名内页（下方有「双面板」与「移除面板背景」两张卡片）。点按「息屏」进入标题为「熄屏显示」的 AOD 页（说明、原厂三态预览插画、主开关、壁纸选项与锁屏壁纸开关）。两处内页都有圆形 tonal 返回按钮，系统返回键与返回按钮均回到根页 |
| 转场动画 | 根页 → 内页：内页从右滑入，根页左移 25% 并淡出，约 320ms；退出时反向。点击后立即抓帧能看到两页交叠的中间帧（`research` 截图与 `artifacts/verification/motion-verification.txt`） |
| 预测性返回 | `PredictiveBackHandler` 将手势进度交给 `SeekableTransitionState`：滑动中前页实时露出并显示系统返回指示；取消回到内页，完成手势后返回根页。`PPTMotion` 日志记录 started / progress / cancelled / committed |
| App 内快捷入口 | 1.3.2 已按要求删除「系统界面」内页的「通知和快捷设置」入口卡片；根页摘要同步为「双面板开关与预览」。原厂页面的 Hook 恢复逻辑与系统设置入口保持不变 |
| 息屏入口 | 根页新增第三张卡片「息屏」（时钟图标、副标题「熄屏显示与锁屏壁纸」）；uiautomator 点击该卡片进入「熄屏显示」页，圆形返回按钮可回到根页 |
| 熄屏显示主开关 | 主开关绑定 `Settings.Secure.doze_always_on`；实测 1→0→1，Switch 与系统设置值同步。关闭时「显示锁屏壁纸」开关禁用（保留其 checked=true），插画切换为 off 状态 |
| 显示锁屏壁纸 | 「壁纸选项」仅在 Android framework bool `config_dozeSupportsAodWallpaper=true` 时显示（本机 `cmd overlay lookup` 返回 true）。开关绑定 `doze_always_on_wallpaper_enabled`；实测 1→0→1，Switch 与系统设置值同步；切换时插画在 with_wallpaper / no_wallpaper 之间切换 |
| 息屏预览 | 从 Settings 原厂矢量 `ambient_display_{off,no_wallpaper,with_wallpaper}` 转为 App 资源并引用 Android 动态色。三种状态实测显示：关=黑屏手机；开但无壁纸=黑屏 + 09:30 时钟；开且有壁纸=壁纸形状 + 时钟。插画约 362dp×264dp，与 Settings 的 `lottie_view` 在密度 524 下的 1186×864px 一致；浅/深色均正常 |
| 息屏隐藏设置读取 | `doze_always_on_wallpaper_enabled` 在 Android 12+ 是普通 App 不可读的隐藏 Secure key（SecurityException: not readable）；实现回退到 root 的 `settings get secure` 读取，因此初始开关为 true，写后校验也正确，不会误报“实际 -1” |
| 原厂单选切换 | 新包下点选「合并（传统）」→ `dual_shade=0` 且单选更新；再选「分隔」→ `dual_shade=1` 且单选更新 |
| App 总开关 | 在「系统界面」内页拨动「双面板」Switch，`dual_shade` 实测 1→0→1；内页开关状态、Snackbar 提示与系统值同步；切深浅主题时仍停留在内页 |
| 双面板预览动画 | 从本机 SettingsGoogle.apk 原样提取 `lottie_shade_panels_{separate,combined}_{ltr,rtl}.json` 并放入 `res/raw`；`lottie-compose 6.7.1` 循环播放；开启时播 separate，关闭时播 combined；预览按当前动态 ColorScheme 重新着色。预览位于同一张「双面板」卡片的顶部，下面紧接标题、一行摘要和 Switch，不是独立卡片 |
| 移除面板背景 | 「系统界面」内页新增「移除面板背景」Switch（默认开启，`Settings.Secure` key `pixel_tuner_transparent_shade_panel=1`）。双面板 Hook `ShadeColors.shadePanel(Context, boolean, boolean)` 返回透明色，通知与快捷设置最外层大圆角底色消失。合并一体样式再 Hook `NotificationsKt$NestedScrollingNotificationPanel$7$3$1.invoke()`（原 `surfaceEffect0` 通知底层），返回透明 Compose Color，QS 下方通知区域的半圆角遮罩也消失。单条通知卡片、单个磁贴、双面板 Lottie 预览均不变；合并与双面板两种样式均实测 0↔1 双向生效，无需重启 SystemUI |
| 开启后的左上角手势 | 从屏幕左上角下滑，打开**独立的通知 Overlay**（不是合并面板），高度随内容、下方仍露出桌面 |
| 开启后的右上角手势 | 从屏幕右上角下滑，打开**独立的快捷设置 Overlay**，不再附带通知列表 |
| 关闭后的回退 | `dual_shade=0` 后不重启 SystemUI，左上角下滑恢复为全宽合并面板（快捷设置 + 通知） |
| edge-to-edge | 新包 `MainActivity` 的窗口属性为 `EDGE_TO_EDGE_ENFORCED FIT_INSETS_CONTROLLED`，`fitSides=` 为空；系统栏、手势导航栏透明且关闭对比度遮罩；列表视口延伸到导航栏下方，`bottom` 内容留白为 `32dp + 系统栏 inset` |
| 桌面图标 | 浅色：白色圆底 + 灰色 Designtools 图形；深色：灰色圆底 + 白色图形。切换 `uiMode` 后 SystemUI Hook 自动切换 `.LauncherLight` / `.LauncherDark` 别名并触发 Launcher 刷新；Hook 日志记录 `launcher icon -> light/dark` |
| 图标切换稳定性 | 从图标启动后任务为 `.MainActivity`；在 App 位于前台时切换深浅模式，任务保持前台不关闭、不崩溃；启动图标 trampoline 不会留在最近任务中 |
| 稳定性 | 最终 1.3.5 构建与验证期间 App / SystemUI 无崩溃。开发合并遮罩 Hook 的第一次探针曾因直接返回 `Long` 触发一次 SystemUI 的 `ClassCastException`，改为返回 Compose `Color.box-impl(0L)` 的盒装 Color 后修复。更早的扩展测试还出现过无关的 `com.android.vending:isolated_service` 扫描服务崩溃（缺 PUI overlay，未出现本模块包名）。最终干净安装的 `logcat -b crash` 为空（见 `artifacts/verification/crash-buffer.txt`） |
| 权限 | `WRITE_SECURE_SETTINGS: granted=true`（通过 `adb shell pm grant com.panl.hook.pixel.plugin.tuner android.permission.WRITE_SECURE_SETTINGS`；失败时 App 仍会回退到 `su`） |

对应的截图在 `artifacts/screenshots/`：

- `home-dark.png` / `home-light.png`：1.3.5 主页根页（深/浅动态取色）
- `system-ui-dark.png` / `system-ui-light.png`：1.3.5「系统界面」内页（双面板卡片 + 移除面板背景卡片）
- `aod-dark.png` / `aod-light.png`：1.3.5「息屏」→「熄屏显示」页面（原厂三态插画、主开关、壁纸选项与锁屏壁纸开关）
- `panel-notifications.png` / `panel-quick-settings.png`：开启「移除面板背景」后的通知面板与快捷设置面板
- `panel-notifications-original.png` / `panel-quick-settings-original.png`：关闭开关、恢复原厂大圆角面板底色的对照截图
- `panel-merged.png`：合并一体样式、开启「移除面板背景」后（通知与 QS 外层及下半部圆角遮罩均消失）
- `panel-merged-original.png`：合并一体样式、关闭开关时的原厂外观对照
- `predictive-back-mid.png`：预测性返回手势进行中的实机抓帧（前页预览 + 系统返回指示）
- `icon-light.png` / `icon-dark.png`：桌面应用列表中的最终图标（浅色白底灰图形；深色灰底白图形，1.8 倍居中缩放）
- `icon-light-dark.png`：浅色/深色图标的并排对比裁剪图（`icon-light-crop.png`、`icon-dark-crop.png` 为单张）
- `native-settings-separate.png`：原厂「通知和快捷设置」页面（历史验证截图；App 内快捷入口现已删除）
- `dual-notifications.png`：开启后左上角滑动 → 独立通知面板
- `dual-quick-settings.png`：开启后右上角滑动 → 独立快捷设置面板
- `fallback-combined.png`：关闭后左上角滑动 → 系统原有合并面板

设备与日志证据见 `artifacts/verification/`。

## 桌面图标（Designtools.svg）

- 源文件为 `C:\Users\sakur\Downloads\Telegram Desktop\Designtools.svg`（24×24，五段路径，其中两段带 40% alpha）。
- 自适应前景保留原始路径与透明层次。在 108dp 画布的 `translate=32.4dp`、`scale=1.8` 组中居中：字形框 43.2dp、实际图形约 38dp，四周留白；这是从首轮 2.25 倍缩放缩小 20% 后的最终尺寸。
- 颜色：**浅色＝白色背景 `#FFFFFF` + 灰色图标 `#707070`**；**深色＝灰色背景 `#707070` + 白色图标 `#FFFFFF`**。半透明路径仍保留 40% alpha，叠加后形成原图的浅色层次。
- Pixel Launcher 会按包缓存单个自适应图标位图，单纯给 adaptive-icon 资源加 `-night` 颜色不会在切换深浅模式时立刻刷新（已在实机确认，Settings 应用详情页则能正常读取 night 颜色）。
  为得到真正即时的切换：Manifest 声明 `.LauncherLight` / `.LauncherDark` 两个 `activity-alias`，各自指向固定配色的 `ic_launcher_light` / `ic_launcher_dark`；别名目标是一个透明的 `.LauncherEntry` trampoline（独立 `taskAffinity`），它用新任务打开真正的 `.MainActivity`，因此切换别名不会结束当前 App 任务。常驻 SystemUI 的 LSPosed Hook 监听 `uiMode` 变化并通过 `setComponentEnabledSetting` 切换别名（SystemUI 已持有 `CHANGE_COMPONENT_ENABLED_STATE`），Launcher 收到包变更后立刻重载图标；App 自身在 `MainActivity.onCreate` 也做一次幂等同步。
- 实测结果：浅色列表显示白色圆底 + 灰色图形；切深色后无需重装，自动变为灰色圆底 + 白色图形（日志 `launcher icon -> dark`）；切回浅色后再次自动变回（`launcher icon -> light`）。从图标启动并在前台切换主题，App 仍在原任务中正常运行。

### 过程中修复的两个实际 Bug

1. **不能从普通 App 直接启动 `SubSettings`。**
   日志显示 `Permission Denial: ... com.android.settings/.SubSettings ... not exported from uid 1000`。
   Settings 清单里存在导出的 `Settings$ShadeSettingsActivity`，Action 为
   `com.android.settings.SHADE_SETTINGS`。v1.2.0 起改用它做过 App 内快捷入口；
   v1.3.2 按反馈删除了这个入口，原厂页面仍留在系统设置中。
2. **第一版 App 的实际 window flags 已允许 edge-to-edge，但内容视口被整体缩进，
   看起来像“没铺满”。** 现在只将顶部/左右安全 inset 当作视口边距，列表底部
   延伸进导航栏，并用 `contentPadding.bottom = 32dp + navInset` 保证最后一项不被手势条挡住。

## 功能中心主页（1.3.5）

这一版按「参考系统设置、合并为系统界面入口」的反馈重做。它同时遵循
[Material 3 Expressive 的构建原则](https://m3.material.io/blog/building-with-m3-expressive)：
所有表达手法都应把注意力引向最重要的内容，过多的 hero card、状态标签与说明就是噪音。
因此移除了大标题宣传区、示意面板、设备/Root/LSPosed 参数、Hook 在线胶囊、刷新按钮、
「工作原理」折叠区与版本页脚。

参考页面：<https://developer.android.com/design/ui> 与
<https://m3.material.io/blog/building-with-m3-expressive>；界面也对照了本机
Android 17 的「设置」应用（`research/system-settings-current.png`）。

### 页面结构

- **根页**：`PageHeader` 大标题页眉（标题为 `headlineMedium` 27sp 粗体、行高 64dp，
  上方只加 status bar 安全 inset，不保留大块空白）
  + 三张独立功能卡：
  - **系统界面**：副标题「双面板开关与预览」；点按进入同名内页。
  - **息屏**：副标题「熄屏显示与锁屏壁纸」；点按进入「熄屏显示」页。
  - **重启系统界面**：直接重新载入 SystemUI 与主题图标。
- **「系统界面」内页**：大号粗体「系统界面」标题 + 左侧的圆形 tonal 返回按钮
  （`FilledTonalIconButton`，40dp；与本机 Android 17「设置」内页的标题形式一致）
  + 两张功能卡：
  - **双面板**：顶部为原厂 Settings 的同款 Lottie 预览动画，下方是同一张卡片内的
    标题、一行摘要与开关（不再拆成两张卡片）。
  - **移除面板背景**：去掉双面板的外层大圆角底色，以及合并一体样式下半部的半圆角
    遮罩；摘要说明保留卡片底色，默认开启（开启 = 移除），可在内页直接切换。
- **「息屏」页面**：标题为「熄屏显示」+ 圆形返回按钮；从上到下为说明文字、原厂
  `AmbientDisplayIllustration` 三态矢量插画、主开关卡片、壁纸选项标题与锁屏壁纸
  Switch 卡片。页面由 `AodPage` 按原厂 Settings 的 `AmbientDisplayAlwaysOnPreferenceScreen`
  结构定制；根页和「系统界面」页仍使用 `FeaturePage` + `FeatureEntryList`。

### 为什么这样更像系统设置

- **系统设置式大标题**：根页与内页都只有一个左对齐的大号粗体标题（`headlineMedium`），
  内页标题左侧配圆形 tonal 返回按钮。页眉行高仅 64dp，不会像旧版 `LargeTopAppBar`
  那样在标题上方留下大块空白。
- **列表形态**：每项是一张独立的 `24dp` 圆角 `surfaceContainerLow` 卡片，卡间距 6dp，
  组间距由页面自然分隔；不再有分区标题、状态卡或装饰性按钮。
- **图标**：沿用系统设置列表的**实心彩色圆形图标徽章**，使用 `primaryFixed` /
  `secondaryFixed` / `tertiaryFixed` 与对应 `on*FixedVariant` 颜色；深色模式也保持
  柔和的粉/桃色，与实机 Settings 的彩色圆形图标一致。
- **排版**：`titleMedium` 半粗 + 一行 `bodyMedium` 副标题；不显示本机型号、版本、
  Root 方案、Hook / LSPosed 版本、作用域等诊断参数。
- **克制的操作提示**：与系统设置列表一致，行尾不放大量箭头；只有开关项保留 Switch。
- **导航**：页面状态由 `rememberSaveable` 保存；
  手势返回由 `PredictiveBackHandler` 驱动 `SeekableTransitionState`；返回箭头走同一
  `animateTo` 退场动画；三个页面共用一个 `pageKey`，从任一内页都能返回根页；
  切深浅主题或从原厂设置返回时仍停留在当前内页。
- **动态色彩与 Edge-to-edge**：保留 `dynamicDarkColorScheme` / `dynamicLightColorScheme`、
  透明系统栏、`enableEdgeToEdge` 与过渡动画；`MainActivity.onResume` 通过 `resumeKey`
  触发状态刷新，回到 App 即同步系统值。

参考的官方指南（本机已读取并保存在 `research/`）：

- <https://developer.android.com/design/ui>
- <https://developer.android.com/design/ui/mobile/guides/styles/themes>
- <https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-basics>
- <https://developer.android.com/design/ui/mobile/guides/components/material-overview>
- <https://developer.android.com/design/ui/mobile/guides/foundations/accessibility>
- <https://m3.material.io/blog/building-with-m3-expressive>

## 双面板卡片内的原生预览动画

「系统界面」内页的「双面板」卡片顶部嵌入了 Pixel 系统设置「通知和快捷设置」页面的
同款 Lottie 预览，并与该选项的标题、摘要和 Switch 合并在同一张 24dp 圆角卡片里。

- 动画文件来自实机 `/system_ext/priv-app/SettingsGoogle/SettingsGoogle.apk` 的
  `res/raw/lottie_shade_panels_separate_{ltr,rtl}.json` 与
  `lottie_shade_panels_combined_{ltr,rtl}.json`。反编译的 `ShadePanelsFragment`
  原本也通过这四个 `R.raw` 资源与 `IllustrationType.LOTTIE_ANIMATION` 切换预览。
- 四个 JSON 原样保存在 `app/src/main/res/raw/`。播放使用
  `com.airbnb.android:lottie-compose:6.7.1`，`LottieConstants.IterateForever` 循环；
  `dual_shade=1` 播 separate，`dual_shade=0` 播 combined；RTL 系统语言选择 `_rtl`。
- 原厂 JSON 使用固定的 M3 深色角色值；`DualShadePreview` 在解析前把颜色替换为当前
  `ColorScheme` 的 `primary` / `onPrimary` / `onPrimaryContainer` /
  `secondaryContainer` / `surface` / `outline` / `tertiaryFixedDim` /
  `onTertiaryFixed`，所以浅色/深色以及壁纸动态色都能同步。
- 预览通过 `FeatureEntry.Toggle.preview` 与共享的 `FeatureEntryList` 渲染；新的
  Toggle 条目只需传入一个 `@Composable` 预览即可获得同样的“动画与选项同一张卡”结构。

实机验证见 `artifacts/verification/lottie-verification.txt`：暗色/亮色下都能看到预览
循环帧，切换 1→0→1 时预览随开关切换 separate/combined，且没有影响预测性返回或
返回按钮。

## 息屏（Always-on Display）页面

根页第三张卡片「息屏」打开一个「熄屏显示」页，结构对照本机 Android 17 Settings 的
`AmbientDisplayAlwaysOnActivity` → `AmbientDisplayAlwaysOnPreferenceScreen`：
说明文字、原厂预览插画、主开关卡片、「壁纸选项」标题与「显示锁屏壁纸」开关。

| 控件 | Android Settings 实现 | App 行为 |
| --- | --- | --- |
| 熄屏显示 | `Settings.Secure.DOZE_ALWAYS_ON`（`doze_always_on`，1/0） | Switch 读取并写入同一个 key；关闭后「显示锁屏壁纸」开关禁用，插画变成 off 状态 |
| 显示锁屏壁纸 | `Settings.Secure.DOZE_ALWAYS_ON_WALLPAPER_ENABLED`（`doze_always_on_wallpaper_enabled`，默认 false） | 仅在主开关开启时可操作；读写同一个 key；原厂 `AmbientWallpaperPreference.isEnabled` 的规则一致 |
| 壁纸选项是否出现 | framework bool `config_dozeSupportsAodWallpaper` | `AodPage` 通过 `resources.getIdentifier(..., "android")` 读取；本机 `cmd overlay lookup` 为 `true`，因此显示整个「壁纸选项」分组；若为 false 则隐藏 |

- 预览插画来自 Settings APK 的 `res/drawable/ambient_display_off.xml`、
  `ambient_display_no_wallpaper.xml`、`ambient_display_with_wallpaper.xml`。
  `tools/convert_aod_drawables.py` 把它们转换成 `app/src/main/res/drawable/aod_preview_*.xml`
  并把 Settings 的颜色引用映射到 Android 动态色（`system_accent1_100` 以及
  `values/` / `values-night/` 中的 `system_on_primary_fixed*`、
  `system_on_secondary_fixed*`、浅/深色变体）。状态选择与原厂
  `AmbientDisplayIllustration.updateImage` 相同：主开关关 → off；开且壁纸开且
  bool 支持 → with_wallpaper；开但壁纸关 → no_wallpaper。
- 尺寸与原厂一致：Settings 的 `lottie_view` 在 1344×2992、override density 524 下
  实测为 1186×864 px（约 362dp×264dp）。App 插画在页面 16dp 边距内再留 8dp
  水平内边距并保持 412:300 比例，得到约 362dp×264dp。原厂插画的圆角背景是
  Settings 页面底色，已去掉外层背景路径，避免在 App 的 surface 页面上出现多余色块。
- `doze_always_on_wallpaper_enabled` 是 Android 12+ 的隐藏 Secure key：普通 App
  即使有 `WRITE_SECURE_SETTINGS` 也只能写、读取会抛
  `SecurityException: Settings key ... is not readable`。`SystemController`
  在读取异常时回退 root 的 `settings get secure`，写入后也会用同一方式校验实际值，
  因此开关初始状态与 Toast 结果都正确。该回退只在关键常量上执行，不使用用户输入。

实机验证见 `artifacts/verification/aod-verification.txt`；截图见
`screenshots/aod-dark.png` / `aod-light.png`。

## 移除面板背景（Shade Panel Backdrop）

「系统界面」内页新增 Switch「移除面板背景」，摘要为「去掉通知与控制中心的面板底色，
保留卡片底色。」，默认开启。它去掉两类大面积底色，但都不涉及单条通知的卡片或单个
磁贴的卡片：

1. **双面板（独立通知 / 快捷设置）**：最外层那一整张大圆角底板。
2. **合并一体（单面板）**：展开快捷设置后，下半部分通知列表所在区域那层带圆角的
   遮罩（同一份合并面板里 QS 下方的大圆角背景）。

- 双面板底板：`com.android.systemui.shade.ui.ShadeColors.shadePanel(Context,
  boolean, boolean)`。`ShadePanelScrimKt.ShadePanelScrim` 用这个颜色作为
  `Shade.Elements.BackgroundScrim` 的大面积背景；通知面板和快捷设置面板共用同一
  颜色方法，所以一个 Hook 同时覆盖两边。
- 合并样式下半部遮罩：`NotificationsKt.NestedScrollingNotificationPanel` 的
  `animatedBackground`。它从 `AndroidColorScheme.surfaceEffect0` 取色，并按
  `ShadeScrimRounding` 的 top/bottom rounded 状态画圆角。对应 Kotlin lambda 为
  `NotificationsKt$NestedScrollingNotificationPanel$7$3$1.invoke()`，返回值是
  boxed Compose `Color`。
- `SystemUiHooks.hookShadePanelBackground()` 对前者挂 after-hook，返回
  `android.graphics.Color.TRANSPARENT`；`hookNotificationScrimBackground()` 对后者
  挂 after-hook，返回通过 `Color.box-impl(0L)` 生成的透明 Compose Color。
- 两个 Hook 共用 `Settings.Secure` key `pixel_tuner_transparent_shade_panel`
  （默认 1）。`Application.onCreate` 注册该 key 的 `ContentObserver`，把当前值缓存
  到 `transparentShadePanel`；开关改变时 SystemUI 无需重启。任一目标方法在别的系统
  版本找不到时只记录 unavailable 日志，不阻断其他 Hook。
- App 内 `SystemController.readTransparentShadePanel` / `setTransparentShadePanel`
  读写同一个 key，`DashboardUiState.transparentShadePanel` 驱动那一个 Switch；没有
  新增第二个开关。
- 保留项：通知卡片仍使用原厂 `notification_background` 等颜色，磁贴容器背景也保留；
  双面板 Lottie 预览与面板背景开关互不影响。

对照截图：
`screenshots/panel-notifications.png` / `panel-quick-settings.png`（双面板移除后）、
`panel-notifications-original.png` / `panel-quick-settings-original.png`（原厂）、
`panel-merged.png`（合并一体，移除后）与 `panel-merged-original.png`（原厂）。

实机验证见 `artifacts/verification/panel-background-verification.txt`。

## 移除背景后的自动对比色（1.3.6–1.3.8）

移除面板背景后，以下原本依托浅色底板的前景不再固定使用浅色主题的深色值，而是根据
当前实际背景自动选纯黑或纯白；卡片、磁贴、通知正文等仍有自身底板的元素不变。

- 覆盖范围：合并面板与完整 QS 的时钟、日期、状态图标、运营商行；通知分组标题
  （如「静音」）；QS 底部 `DEV (...)` 版本文字、分页指示点与编辑按钮；双面板 QS
  顶部的运营商行、安全提示文字及钥匙/电源/编辑工具图标。
- 不可用磁贴（1.3.8）：Hook `TileDefaults.getColorForState(TileUiState, boolean,
  Composer, int)`，只对 `visualState` 既不是 inactive(1) 也不是 active(2) 的不可用
  磁贴替换颜色；保留原 `background` / `iconBackground`，只把 `label` / `icon`
  设为当前对比前景色的 80% 透明度、`secondaryLabel` 设为 65%。因此「省电模式 不可用」
  等磁贴在深色背景上是浅色文字、在浅色背景上是深色文字，原厂开启/不可用层次仍保留。
  该项仅在「移除面板背景」开启时生效，关闭后回退原厂不可用磁贴配色。
- 通知分组标题：Hook `SectionHeaderView.onFinishInflate` 并重新应用
  `NotificationStackScrollLayout.updateDecorViews` 的颜色；记录标题与清除按钮的原始
  颜色，设置关闭时恢复。
- 版本文字：`BuildNumberKt` 的两个含 Compose `Color`（long）参数的 `BuildNumber`
  重载在调用前替换颜色；分页点：`PageIndicator` 构造与 `setNumPages` 后覆盖
  `ImageView` tint。
- Compose 文字：`BuildNumberKt`、`SecurityInfoKt` 与
  `ShadeHeaderKt.CarrierText*` 内部最终都调用 Material3 `TextKt.Text`
  （String / AnnotatedString 两个重载）。在对应调用栈命中时覆盖颜色参数，清除该
  参数的默认位并把 changed 位中的 color 位标记为变化，避免 Compose 跳过重组继续
  使用旧的深色文字。
- QS 编辑按钮：`EditModeButtonKt` 通过 `LocalContentColor` 提供
  `colorScheme.onSurface`；在 `ProvidableCompositionLocal.provides` 返回的
  `ProvidedValue` 上替换该次调用的颜色盒，只影响编辑按钮作用域。
  双面板 QS 顶部的 `ToolbarIcon` long 颜色参数在 dual 模式下单独替换；合并面板的
  底部按钮仍有自己的 tonal pill，不在这里改动。
- 现代运营商组（`ModernShadeCarrierGroupMobileView.constructAndBind`）返回的
  `AutoMarqueeTextView` 会在 attach 后异步绑定文字；在构造后、250ms、800ms、1800ms
  重新应用对比色，避免初始颜色被后续绑定覆盖。
- 头部文字/图标：Hook `androidx.compose.foundation.isSystemInDarkTheme`，仅对
  `ShadeHeaderKt` 调用栈返回由对比色控制器决定的布尔值。
- 自动判定（1.3.7 改为真实背景采样）：遮罩打开时用
  `IWindowManager.captureDisplay` 抓取当前屏幕（HARDWARE Bitmap 转 ARGB_8888
  软件位图），取左右各 2% 宽度的边缘条（避开圆角卡片、头部 chips、底部 DEV 行）
  计算平均 WCAG 相对亮度：< 0.179 用白字，否则用深色字（黑白对比度的数学分界点）。
  遮罩内容出现后等待 800ms 再采样以避开展开动画；锁屏/解锁状态切换会开启新的采样
  窗口，避免在解锁后仍沿用锁屏背景的旧判定。采样值优先于基于顶层任务 / 壁纸
  的启发式，解决浅色主题 App 内聊天或媒体页面本身是深色背景的误判（Telegram
  深色聊天底图、相机黑底等）。采样由遮罩内容出现触发，3500ms 窗口内每 450ms
  节流一次；截图不可用时回退到壁纸 Drawable 平均亮度与顶层任务主题。
- 动态刷新：把结果发布到 Compose `SnapshotState`，并在头部颜色判断中读取它，这样
  Compose 重组作用域会订阅该状态；在「主页深色壁纸 → 浅色应用页 → 再回主页」之间切换
  时无需重启 SystemUI，头部与 QS 底部会自动在浅色/深色前景之间切换。
- 回退：移除面板背景关闭时，这些 Hook 不修改前景，分页点与分组标题恢复原始颜色。

实测（Pixel 9 Pro XL，Android 17）：

| 场景 | 结果 |
| --- | --- |
| 深色森林壁纸 · 合并面板顶部 | 时钟、日期、运营商、状态图标自动变白；不再依赖黑色图标 |
| 深色森林壁纸 · 完整 QS 底部 | `DEV (DP21.261204.009)`、分页点、编辑按钮自动变白 |
| 深色森林壁纸 · 通知分组 | 「静音」分组标题自动变白；通知卡片文字/背景不变 |
| 浅色 App 页面 · 合并面板与完整 QS | 头部、`静音`、`DEV`、分页点、编辑按钮自动切回深色 |
| 主页 ↔ 浅色 App 连续切换 | 不重启 SystemUI，前景随当前背景双向切换 |
| 双面板通知 Overlay | 顶部时钟/日期胶囊保持原样；通知分组「静音」按背景自动变白 |
| 双面板 QS · 森林/锁屏 | 运营商行、安全提示文字、钥匙/电源图标、`DEV` 全部自动变白 |
| 双面板 QS · 浅色主题相机黑底 | 启发式会判成深色，但边缘采样亮度判为深背景 → 全部自动变白 |
| 相机黑底 → 浅色 App | 不重启 SystemUI，采样亮度翻转为浅背景 → 运营商、安全提示、`DEV` 自动切回深色 |
| 深色森林壁纸 · 不可用磁贴 | 「省电模式 不可用」图标/主标签（80%）/副标签（65%）自动变浅 |
| 浅色 App 页面 · 不可用磁贴 | 同一磁贴自动切回深色前景；背景仍保留禁用态 |
| 移除面板背景关闭 | 不可用磁贴恢复原厂配色（该 Hook 不修改结果） |

边界：采样只取遮罩两侧边缘条而不是逐像素分析整幅背景；若居中的图片与左右边缘亮度
差异很大，仍可能与视觉预期不一致。此时没有其他人工开关，仍是纯自动判定。

## 桌面图标 Monet 主题图标（1.5.0）

Pixel Launcher 的「主题图标」会读取 adaptive-icon 中的 `<monochrome>` 图层，用壁纸
提取的 Material You 颜色着色；1.4.0 的图标只有 background/foreground，因此无法被
主题化。1.5.0 新增 `drawable/ic_launcher_monochrome.xml`（与 Designtools 前景相同
的 108dp 矢量轮廓和 40% 半透明层次），并把它加入：

- `mipmap-anydpi-v26/ic_launcher.xml`
- `mipmap-anydpi-v26/ic_launcher_round.xml`
- `mipmap-anydpi-v26/ic_launcher_light.xml`
- `mipmap-anydpi-v26/ic_launcher_dark.xml`

原厂浅/深色别名切换保持不变：关闭主题图标时仍按系统的浅/深色使用灰度与白色版本；
开启 Pixel Launcher 的主题图标后，Light/Dark 两个 `activity-alias` 都向启动器提供
monochrome 图层，图标由 Launcher 使用当前壁纸动态色（Monet）着色。桌面实际截图见
`artifacts/screenshots/v141-icon-monet.png`（浅/深主题切换仍可用）。

## 悬浮栏、搜索与关于页（1.4.0）

主页面新增底部悬浮 Dock（参考 Material 3 Expressive 的胶囊导航）：

- 左侧大胶囊内是「功能」与「关于」两个目的地 Tab，当前目的地用 dynamic
  `primaryContainer` 胶囊高亮；右侧是独立的圆形搜索按钮。Dock 通过
  `navigationBarsPadding()` 避让手势导航条，列表底部额外留出 92dp 空间，Snackbar
  也上移 76dp，不会被 Dock 遮住。
- `功能`：保留「系统界面」「息屏」两张设置卡以及内部页面的滑入/返回转场；子页面
  不显示 Dock，返回后恢复。原「重启系统界面」卡已移到「关于」页并改为
  「重启作用域勾选的APP」。
- `关于`：顶部是使用启动器自适应图标资源（`ic_launcher_background` /
  `ic_launcher_foreground`，深色模式自动使用夜间颜色）的 104dp 桌面 Logo；下方显示
  app 名称与版本（不显示「关于」页标题、简介文案或底部说明）。
- GitHub 地址卡显示 `https://github.com/sakurakingfifth-debug/Pixel-Plugin-Tuner`，
  点击用浏览器打开。需要 `INTERNET` 权限（1.4.0 新增，仅用于 HTTPS 打开链接与
  更新检测）。
- 更新检测卡自动请求 `https://api.github.com/repos/sakurakingfifth-debug/Pixel-Plugin-Tuner/releases/latest`，
  比较 `tag_name` 与当前包版本（语义化数字比较）；有更新时显示最新版本与下载
  APK/查看发布页按钮，无更新显示「已是最新版本」，404 显示「尚未发布 Release」，
  网络/HTTP 错误显示具体原因。可点右侧刷新按钮重试。
- 搜索：点击 Dock 右侧搜索按钮进入独立搜索页，自动聚焦 `OutlinedTextField`；
  支持标题、描述与关键词过滤，默认列出全部功能。搜索覆盖双面板、移除面板背景、
  系统界面、息屏/锁屏壁纸、重启作用域勾选的APP、关于、GitHub 与更新检测；点击结果进入
  对应页面，返回回到进入搜索前的 Tab（预测性返回也已处理）。
- 关于页与功能页都在主层，切换用淡入淡出；内部页/搜索页保持原滑入和预测性返回。

实机验证（Pixel 9 Pro XL）：Dock 在功能页/关于页显示，搜索按钮打开搜索页并自动
弹出键盘；输入 `update` 后只显示「更新检测」结果；关于页显示桌面 Logo、GitHub
地址、更新检测卡与「重启作用域勾选的APP」卡；1.4.0 Release 发布后更新检测显示
「已是最新版本（v1.4.0）」。
截图：`artifacts/screenshots/v150-home.png`、`v150-about.png`、`v140-search.png`。

### 重启作用域勾选的APP（1.5.0）

- 入口位于「关于」页的更新检测卡下方；主「功能」页不再提供重启卡片。
- 点击后通过 root 读取 LSPosed Manager 的 `modules_config.db`（连同 `-wal`/`-shm`
  复制到 app 私有缓存后用 Android `SQLiteDatabase` 查询 `scope` 表），筛选当前
  `module_pkg_name`、当前 `user_id`、已安装且非 `system` 的 `app_pkg_name`；读不到
  数据库时回退到清单中声明的 `xposedscope` 数组。
- 逐一执行 `pidof <pkg>`，跳过未运行的包；`com.android.systemui` 用
  `killall com.android.systemui`，其余作用域应用用 `am force-stop <pkg>`；最后重启
  SystemUI 以避免中途状态栏/导航条消失。任何一步失败都会在 Snackbar 中给出原因。
- 实机验证：从关于页点击卡片后 SystemUI PID `19011→31577`，Settings PID
  `15665→31725`，app 仍在前台且卡片可用。

## 转场与预测性返回

点击「系统界面」或「息屏」不再是瞬切：内页从右侧滑入，根页同时左移 25% 并淡出，
320ms 的 `FastOutSlowInEasing` 转场；返回时反向播放。动画由
`SeekableTransitionState` + `rememberTransition` + `transition.AnimatedContent`
驱动，既支持点击返回箭头，也支持系统预测性返回手势。

`PredictiveBackHandler` 在手势中持续读取 `BackEventCompat.progress`，并调用
`transitionState.seekTo(progress, AppPage.Home)`，所以手指拖动时前页会实时露出，
页面同时跟随移动，并显示系统返回指示。松手完成手势时走 `animateTo(Home)`；
取消时 `animateTo(当前内页)` 回弹并保持内页。Manifest 已设置
`android:enableOnBackInvokedCallback="true"`。

实测（见 `artifacts/verification/motion-verification.txt` 与
`predictive-back-sequence.txt`）：取消手势后仍显示内页；完整左缘返回滑动后
`PPTMotion` 记录 `predictive back committed` 并回到根页；顶部返回箭头和硬件返回键
同样回到根页。手势过程中的 `predictive-back-mid.png` 抓帧能看到前页预览。

## 构建

构建环境脚本是根目录的 `build.ps1`。所有工程、Gradle 用户目录、Android 用户
目录、wrapper 分发、临时文件、构建产物都在 `D:\DualQuickPanel` 之下；构建中只
只读复用了 C 盘已安装的 JDK 17 与 Android SDK（不会向它们写入文件）。

- Gradle 8.13（wrapper 分发位于 `gradle-home/`，不联网下载）
- Android Gradle Plugin 8.13.2
- Kotlin 2.2.20，Compose Compiler 插件 2.2.20
- compileSdk / targetSdk 37，minSdk 36
- Compose BOM 2025.10.00，Material3 1.4.0，Activity Compose 1.11.0
- `com.airbnb.android:lottie-compose:6.7.1`（播放原厂 shade 预览动画）
- 息屏预览 `res/drawable/aod_preview_*.xml` 与 `values*/colors.xml` 的动态系统色引用
  （由 `tools/convert_aod_drawables.py` 从 Settings 的原厂矢量生成）
- `de.robv.android.xposed:api:82`（`compileOnly`，不打包进 APK）

```powershell
# 重新构建 APK
cmd /c "powershell.exe -NoProfile -ExecutionPolicy Bypass -File D:\DualQuickPanel\build.ps1 :app:assembleDebug --console=plain --no-daemon"
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk`。本次交付的 APK 是它的副本。

> 开发时遇到 Kotlin 增量编译缓存保留旧源文件的报错；用 `--stop` 后清除工程内
> `.gradle`、`.kotlin`、`app/build` 再做一次无 daemon、无构建缓存的全量构建可稳定
> 通过。最终 1.5.0 已用这种方式全量构建并重新安装验证。

## 安装与使用

已验证的设备上模块和权限已就绪；如需在另一台 Android 16+ 测试机复现：

```powershell
adb install -r D:\DualQuickPanel\artifacts\Pixel-Plugin-Tuner-v1.5.0.apk

# 允许普通 App 直接写 Settings.Secure（可选；不授权时 App 会回退到 su）
adb shell pm grant com.panl.hook.pixel.plugin.tuner android.permission.WRITE_SECURE_SETTINGS
```

1. 打开 **LSPosed Manager → 模块 → Pixel Plugin Tuner**，启用模块；
   作用域只勾选 **设置（com.android.settings）** 与 **系统界面（com.android.systemui）**。
2. 重启 SystemUI 或整机（`adb shell killall com.android.systemui` 也可）。
3. 打开 **Pixel Plugin Tuner**。若模块未生效，主页会显示一条 Hook 提示；正常时主页显示
   「系统界面」与「息屏」两个功能入口；重启入口在「关于」页。
4. 两种开启/关闭方式任选其一：
   - 在 App 中进入「系统界面」，拨动「双面板」开关；
   - `adb shell settings put secure dual_shade 1`（1 开 / 0 关）。
   原厂「通知和快捷设置」页仍由模块的 Settings Hook 恢复，可从系统设置进入；App 内
   的快捷入口已按要求删除。
5. 「系统界面」内页还可切换「移除面板背景」（默认开启）。它同时去掉双面板的最外层
   大圆角底板，以及合并一体样式（关闭双面板时）下半部通知区域的半圆角遮罩。关闭后
   重新展开通知或快捷设置面板，即恢复原厂外观；不影响单条通知卡片或磁贴卡片背景。
6. 打开「息屏」→「熄屏显示」，可切换「熄屏显示」和「显示锁屏壁纸」。它们分别读写
   `doze_always_on` 与 `doze_always_on_wallpaper_enabled`；「显示锁屏壁纸」只在
   `config_dozeSupportsAodWallpaper=true` 时出现，且主开关关闭时不可用。
7. 启用双面板后：**左上角下滑**打开通知，**右上角下滑**打开快捷设置。两块面板可分别
   用上滑/返回关闭。关闭开关后，左上角下滑恢复为系统原来的合并面板。

### 恢复 / 卸载

```powershell
adb shell settings put secure dual_shade 0
adb shell killall com.android.systemui
```

如果不再使用，在 LSPosed Manager 中停用或卸载模块并重启 SystemUI 即可。建议先
把开关设为 0 再卸载，这样即使卸载后残留了设置值，系统也会按现有的
`ShadeModeInteractorImpl` 逻辑回到单面板。

## 已知限制与注意事项

- 这是针对 **这台实机当前构建** 的运行时补丁；不是对 Android 16/17/18 所有系统
  的通用解锁。不同 Pixel 分支或 OEM 若改了类名/方法签名，Hook 会安全地不生效，
  需要重新按 `research/` 里的方法分析。
- 原厂设置页的单选切换依赖 Settings 进程里的 Hook；安装/更新模块后，
  LSPosed 会提示受影响应用需要重启。此时请强制停止 Settings（或重启 SystemUI）。
- 实机安装了 PUI 主题叠加层并调大了显示密度/字体，独立快捷设置的顶部信息较密，
  这是当前系统主题叠加层的样式；独立面板本身已确认可用。关闭 PUI 主题后应回到
  更接近原生 Android 17 的紧凑头部。
- 原厂设置项虽然可写 `dual_shade`，但模块开关为 0 时 Hook 不接管，所以不会出现
  “设置了但界面不一致”的情况；只有模块作用域包含 SystemUI 时才会出现 Dual。
- 该模块不会联网，也不收集数据；导出的广播只返回 `active/inactive`，没有控制接口。
- `doze_always_on_wallpaper_enabled` 的读取需要 root 回退（Android 12+ 的隐藏
  Secure key 对普通 App 不可读）；模块本身要求已 root，本机已按此验证。若目标机没有
  root 或 `su` 不可用，只能保证写入，无法正确回显与校验该开关。
- 「显示锁屏壁纸」分组严格遵循 `config_dozeSupportsAodWallpaper`；该 bool 为 false
  的机型不会渲染壁纸选项。调试时可用
  `adb shell cmd overlay lookup --user 0 android android:bool/config_dozeSupportsAodWallpaper`
  查看运行时值。
- 「移除面板背景」依赖 `ShadeColors.shadePanel` 这个 SystemUI 内部入口；不同系统
  版本改名或改签名时 Hook 会记录 unavailable，并保持原厂背景。切换后在下次展开
  面板生效，无需重启；也可用
  `adb shell settings put secure pixel_tuner_transparent_shade_panel 0` 恢复原厂底色。
- 开启「移除面板背景」时，同一个 `ShadeColors.shadePanel` 颜色方法也被用于极少数
  锁屏/用户切换过渡；这些位置对应的底色也会变透明，但通知卡片、磁贴容器、双面板
  预览及开关均不受影响。
- 合并一体样式的下半部遮罩 Hook 依赖 `NotificationsKt$NestedScrollingNotificationPanel$7$3$1`
  与 Compose `Color.box-impl`；这些是当前 Android 17 构建的内部实现。关闭开关
  （`pixel_tuner_transparent_shade_panel=0`）即恢复原厂遮罩与背景。

## 参考

- Android Authority，[Don’t panic: Google is still working on splitting Quick Settings, but it’ll be optional](https://www.androidauthority.com/android-16-qpr1-split-quick-settings-3562165/)
- Android Authority，[Android 17 leak shows Google may fix one UI mistake and double down on another](https://www.androidauthority.com/android-17-quick-settings-notifications-shade-split-wifi-mobile-data-toggles-leak-3632251/)
- AOSP `android-17.0.0_r1` / `android17-qpr2-release`：`ShadeModeInteractor.kt`、
  `ShadeConfigRepository.kt`、`DualShadeFlag.kt`、`SceneContainerFrameworkModule.kt`
  （本机实机拆包与字节码分析见 `research/`）
- Google，[UI Design](https://developer.android.com/design/ui) 及移动端主题、布局、
  Material 组件与无障碍指南（链接见上）
- Android Developers，[Add support for predictive back animations](https://developer.android.com/guide/navigation/custom-back/support-animations)
- Android Developers，[Add support for the predictive back gesture](https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture)
- Android Authority，[Android 16 QPR1's 'Ambient AOD' brings your wallpaper to the Pixel's always-on display](https://www.androidauthority.com/wallpaper-on-aod-android-16-qpr1-3563717/)
