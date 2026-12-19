package com.panl.hook.pixel.plugin.tuner.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

enum class AppLanguageOption(val storageValue: String) {
    FollowSystem("system"),
    SimplifiedChinese("zh-CN"),
    English("en"),
}

enum class EffectiveLanguage {
    Chinese,
    English,
}

val LocalAppLanguageOption = staticCompositionLocalOf { AppLanguageOption.FollowSystem }
val LocalAppLanguage = staticCompositionLocalOf { EffectiveLanguage.Chinese }
val LocalSetAppLanguage = staticCompositionLocalOf<(AppLanguageOption) -> Unit> { {} }

private const val PREFS_NAME = "pixel_tuner_prefs"
private const val LANGUAGE_KEY = "app_language"

fun readStoredLanguage(context: Context): AppLanguageOption {
    val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(LANGUAGE_KEY, AppLanguageOption.FollowSystem.storageValue)
    return AppLanguageOption.entries.firstOrNull { it.storageValue == stored }
        ?: AppLanguageOption.FollowSystem
}

private fun storeLanguage(context: Context, option: AppLanguageOption) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(LANGUAGE_KEY, option.storageValue)
        .apply()
}

@Composable
fun AppLanguageProvider(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var option by remember { mutableStateOf(readStoredLanguage(context)) }
    val configuration = LocalConfiguration.current
    val locales = configuration.locales
    val systemLanguage = if (locales.isEmpty) {
        Locale.getDefault().language
    } else {
        locales[0].language
    }
    val effective = when (option) {
        AppLanguageOption.FollowSystem -> {
            if (systemLanguage.startsWith("zh", ignoreCase = true)) {
                EffectiveLanguage.Chinese
            } else {
                EffectiveLanguage.English
            }
        }
        AppLanguageOption.SimplifiedChinese -> EffectiveLanguage.Chinese
        AppLanguageOption.English -> EffectiveLanguage.English
    }
    CompositionLocalProvider(
        LocalAppLanguageOption provides option,
        LocalAppLanguage provides effective,
        LocalSetAppLanguage provides { selected ->
            option = selected
            storeLanguage(context, selected)
        },
    ) {
        content()
    }
}

@Composable
fun tr(template: String, vararg args: Any?): String {
    return translate(LocalAppLanguage.current, template, *args)
}

fun translate(language: EffectiveLanguage, template: String, vararg args: Any?): String {
    var result = if (language == EffectiveLanguage.English) {
        EnglishTexts[template] ?: template
    } else {
        template
    }
    for (arg in args) {
        result = result.replaceFirst("%s", arg?.toString() ?: "")
    }
    return result
}

/**
 * Data-layer exceptions are plain strings. Translate the known templates and
 * common prefixes so error snackbars also follow the selected app language.
 */
fun localizeDataMessage(language: EffectiveLanguage, message: String): String {
    if (language == EffectiveLanguage.Chinese) return message
    EnglishTexts[message]?.let { return it }
    Regex("^GitHub API 暂时不可用（HTTP (\\d+)）$").matchEntire(message)?.let {
        return "GitHub API is temporarily unavailable (HTTP ${it.groupValues[1]})"
    }
    Regex("^无法写入系统设置（su 退出码 (\\d+)）$").matchEntire(message)?.let {
        return "Unable to write system settings (su exit code ${it.groupValues[1]})"
    }
    Regex("^系统设置未生效：(.+) 期望 (.+)，实际 (.+)$").matchEntire(message)?.let {
        return "Setting did not take effect: ${it.groupValues[1]} expected ${it.groupValues[2]}, got ${it.groupValues[3]}"
    }
    Regex("^系统设置未生效：(.+)$").matchEntire(message)?.let {
        return "Setting did not take effect: ${it.groupValues[1]}"
    }
    Regex("^退出码 (\\d+)$").matchEntire(message)?.let {
        return "exit code ${it.groupValues[1]}"
    }
    val prefixes = listOf(
        "网络连接失败：" to "Network error: ",
        "检查更新失败：" to "Update check failed: ",
        "操作失败：" to "Operation failed: ",
        "重启失败：" to "Restart failed: ",
        "部分应用重启失败：" to "Failed to restart some apps: ",
        "无法读取状态栏设置：" to "Unable to read status bar settings: ",
    )
    for ((chinese, english) in prefixes) {
        if (message.startsWith(chinese)) {
            val rest = message.removePrefix(chinese)
            return english + (EnglishTexts[rest] ?: rest)
        }
    }
    return message
}

private val EnglishTexts: Map<String, String> = mapOf(
    "功能" to "Features",
    "关于" to "About",
    "搜索" to "Search",
    "返回" to "Back",
    "清除搜索" to "Clear search",
    "搜索功能、设置和关于信息" to "Search features, settings and info",
    "全部功能 · 输入关键词可过滤" to "All features · Type to filter",
    "没有找到与“%s”匹配的功能" to "No features match “%s”",
    "重试" to "Retry",
    "取消" to "Cancel",
    "操作失败" to "Operation failed",
    "操作失败：%s" to "Operation failed: %s",
    "未知错误" to "Unknown error",
    "重启失败：%s" to "Restart failed: %s",
    "已请求重启作用域应用。" to "Requested restart of scoped apps.",
    "已开启双面板。" to "Dual shade enabled.",
    "已关闭双面板。" to "Dual shade disabled.",
    "已移除面板背景。" to "Panel background removed.",
    "已恢复面板背景。" to "Panel background restored.",
    "已开启熄屏显示。" to "Always-on display enabled.",
    "已关闭熄屏显示。" to "Always-on display disabled.",
    "已开启锁屏壁纸显示。" to "Lock-screen wallpaper enabled.",
    "已关闭锁屏壁纸显示。" to "Lock-screen wallpaper disabled.",
    "双面板" to "Dual shade",
    "通知与快捷设置各自独立展开。" to "Notifications and Quick Settings open independently.",
    "双面板开关与预览。" to "Dual shade switch and preview.",
    "双面板开关与预览" to "Dual shade switch and preview",
    "移除面板背景" to "Remove panel background",
    "去掉面板底色，自动切换文字与不可用磁贴对比色。" to "Remove the panel surface and auto-adjust text and unavailable tile contrast.",
    "去掉通知与控制中心的面板底色，保留卡片底色。" to "Remove the notification and Control Center panel surface, keeping card backgrounds.",
    "控制中心" to "Control Center",
    "息屏" to "Always-on display",
    "熄屏显示" to "Always-on display",
    "熄屏显示与锁屏壁纸" to "Always-on display and lock-screen wallpaper",
    "熄屏显示与锁屏壁纸。" to "Always-on display and lock-screen wallpaper.",
    "启用后会增加耗电量" to "Uses more battery",
    "启用后会增加耗电量。" to "Uses more battery.",
    "锁屏壁纸" to "Lock-screen wallpaper",
    "在熄屏显示中显示锁屏壁纸。" to "Show the lock-screen wallpaper in Always-on display.",
    "状态栏图标" to "Status bar icons",
    "关闭状态栏上不需要的图标" to "Hide unwanted status bar icons",
    "选择要显示在状态栏的图标。" to "Choose which icons to show in the status bar.",
    "重启作用域勾选的APP" to "Restart scoped apps",
    "重启 LSPosed 作用域中勾选的应用。" to "Restart the apps selected in the LSPosed scope.",
    "桌面 Logo、GitHub 地址与版本信息。" to "Desktop logo, GitHub address and version info.",
    "GitHub 地址" to "GitHub address",
    "查看源码、发布版本与项目更新。" to "View source, releases and project updates.",
    "查看版本信息并检查软件更新。" to "View version info and check for software updates.",
    "控制中心 Hook 未生效" to "Control Center hook is inactive",
    "请在 LSPosed 中启用本模块并重启控制中心。" to "Enable this module in LSPosed, then restart Control Center.",
    "在屏幕处于关闭状态时显示时间、日期等信息" to "Show time, date and more while the screen is off",
    "壁纸选项" to "Wallpaper options",
    "显示锁屏壁纸" to "Show lock-screen wallpaper",
    "使用“熄屏显示”功能时，显示锁屏壁纸" to "Show the lock-screen wallpaper while Always-on display is on",
    "版本 %s" to "Version %s",
    "Pixel Plugin Tuner 桌面图标" to "Pixel Plugin Tuner desktop icon",
    "没有可用的浏览器来打开 GitHub。" to "No browser available to open GitHub.",
    "没有可用的浏览器来打开下载页面。" to "No browser available to open the download page.",
    "自动旋转屏幕" to "Auto-rotate screen",
    "耳机" to "Headset",
    "工作资料" to "Work profile",
    "投放" to "Cast",
    "热点" to "Hotspot",
    "VPN" to "VPN",
    "蓝牙" to "Bluetooth",
    "相机权限" to "Camera access",
    "勿扰" to "Do Not Disturb",
    "音量" to "Volume",
    "WLAN" to "Wi-Fi",
    "以太网" to "Ethernet",
    "移动数据" to "Mobile data",
    "飞行模式" to "Airplane mode",
    "电池" to "Battery",
    "闹钟" to "Alarm",
    "时间" to "Time",
    "显示低优先级的通知图标" to "Show low-priority notification icons",
    "一律显示百分比" to "Always show percentage",
    "充电时显示百分比（默认）" to "Show percentage when charging (default)",
    "不显示此图标" to "Don't show this icon",
    "显示小时、分钟和秒" to "Show hours, minutes and seconds",
    "显示小时和分钟（默认）" to "Show hours and minutes (default)",
    "软件更新" to "Software update",
    "软件已是最新版本" to "Software is up to date",
    "发现新版本" to "New version available",
    "尚未发布新版本" to "No new version released yet",
    "检查更新失败" to "Update check failed",
    "正在检查更新" to "Checking for updates",
    "正在检查更新…" to "Checking for updates…",
    "尚未检查更新" to "Not checked yet",
    "上次检查更新的时间：%s" to "Last checked: %s",
    "正在检查…" to "Checking…",
    "下载 APK" to "Download APK",
    "查看发布页" to "View release page",
    "检查更新" to "Check for updates",
    "当前版本：%s" to "Current version: %s",
    "最新版本：%s" to "Latest version: %s",
    "无法读取状态栏设置" to "Unable to read status bar settings",
    "无法读取状态栏设置：%s" to "Unable to read status bar settings: %s",
    "部分应用重启失败：%s" to "Failed to restart some apps: %s",
    "没有找到可重启的 LSPosed 作用域应用" to "No LSPosed scoped apps to restart",
    "GitHub Release 缺少版本号" to "GitHub release is missing a version",
    "网络连接失败：%s" to "Network error: %s",
    "检查更新失败：%s" to "Update check failed: %s",
    "无法写入系统设置（su 退出码 %s）" to "Unable to write system settings (su exit code %s)",
    "退出码 %s" to "exit code %s",
    "等待 root 授权超时，请在 KernelSU 中允许本应用" to "Timed out waiting for root; allow this app in KernelSU",
    "系统设置未生效：%s" to "Setting did not take effect: %s",
    "系统设置未生效：%s 期望 %s，实际 %s" to "Setting did not take effect: %s expected %s, got %s",
    "语言" to "Language",
    "选择应用显示语言" to "Choose the app display language",
    "跟随语言" to "Follow language",
    "简体中文" to "简体中文",
    "English" to "English",
    "跟随语言（使用系统当前语言）" to "Follow language (use the system language)",
    "英语" to "English",
    "最新版本日志" to "Latest release notes",
    "正在获取更新日志…" to "Loading release notes…",
    "暂无更新日志" to "No release notes available.",
    "重启作用域应用？" to "Restart scoped apps?",
    "将重启 LSPosed 作用域中勾选的应用。确定继续吗？" to "The apps selected in the LSPosed scope will be restarted. Continue?",
    "确认" to "Confirm",
)
