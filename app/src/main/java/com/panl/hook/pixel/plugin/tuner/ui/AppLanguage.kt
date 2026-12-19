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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

data class AppLanguageOption(
    val tag: String,
    val nativeName: String,
)

object AppLanguages {
    const val SYSTEM_TAG = "system"
    val systemDefault = AppLanguageOption(SYSTEM_TAG, "")

    val suggested: List<AppLanguageOption> = listOf(
        systemDefault,
        AppLanguageOption("zh-Hant-HK", "繁體中文（香港）"),
        AppLanguageOption("zh-Hans-HK", "简体中文（香港）"),
        AppLanguageOption("zh-CN", "简体中文（中国）"),
        AppLanguageOption("en-HK", "English (Hong Kong)"),
        AppLanguageOption("en-US", "English (United States)"),
    )

    val all: List<AppLanguageOption> = listOf(
        AppLanguageOption("zh-Hant", "繁體中文"),
        AppLanguageOption("zh-Hans", "简体中文"),
        AppLanguageOption("ja", "日本語"),
        AppLanguageOption("zh-CN", "中文（中国）"),
        AppLanguageOption("af", "Afrikaans"),
        AppLanguageOption("az-Latn", "Azərbaycan (latın)"),
        AppLanguageOption("bs-Latn", "Bosanski (latinica)"),
        AppLanguageOption("ca", "Català"),
        AppLanguageOption("cs", "Čeština"),
        AppLanguageOption("da", "Dansk"),
        AppLanguageOption("de", "Deutsch"),
        AppLanguageOption("et", "Eesti"),
        AppLanguageOption("en", "English"),
        AppLanguageOption("es", "Español"),
        AppLanguageOption("eu", "Euskara"),
        AppLanguageOption("fil", "Filipino"),
        AppLanguageOption("fr", "Français"),
        AppLanguageOption("gl", "Galego"),
        AppLanguageOption("hr", "Hrvatski"),
        AppLanguageOption("id", "Indonesia"),
        AppLanguageOption("zu", "IsiZulu"),
        AppLanguageOption("it", "Italiano"),
        AppLanguageOption("sw", "Kiswahili"),
        AppLanguageOption("lv", "Latviešu"),
        AppLanguageOption("lt", "Lietuvių"),
        AppLanguageOption("hu", "Magyar"),
        AppLanguageOption("ms", "Melayu"),
        AppLanguageOption("nl", "Nederlands"),
        AppLanguageOption("nb", "Norsk bokmål"),
        AppLanguageOption("uz-Latn", "O‘zbek (lotin)"),
        AppLanguageOption("pl", "Polski"),
        AppLanguageOption("pt", "Português"),
        AppLanguageOption("ro", "Română"),
        AppLanguageOption("sq", "Shqip"),
        AppLanguageOption("sk", "Slovenčina"),
        AppLanguageOption("sl", "Slovenščina"),
        AppLanguageOption("sr-Latn", "Srpski (latinica)"),
        AppLanguageOption("fi", "Suomi"),
        AppLanguageOption("sv", "Svenska"),
        AppLanguageOption("vi", "Tiếng Việt"),
        AppLanguageOption("tr", "Türkçe"),
        AppLanguageOption("el", "Ελληνικά"),
        AppLanguageOption("be", "Беларуская"),
        AppLanguageOption("bg", "Български"),
        AppLanguageOption("ky", "Кыргызча"),
        AppLanguageOption("kk", "Қазақ тілі"),
        AppLanguageOption("mk", "Македонски"),
        AppLanguageOption("mn", "Монгол"),
        AppLanguageOption("ru", "Русский"),
        AppLanguageOption("sr-Cyrl", "Српски (ћирилица)"),
        AppLanguageOption("uk", "Українська"),
        AppLanguageOption("ka", "ქართული"),
        AppLanguageOption("hy", "Հայերեն"),
        AppLanguageOption("he", "עברית"),
        AppLanguageOption("ur", "اردو"),
        AppLanguageOption("ar", "العربية"),
        AppLanguageOption("fa", "فارسی"),
        AppLanguageOption("am", "አማርኛ"),
        AppLanguageOption("ne", "नेपाली"),
        AppLanguageOption("hi", "हिन्दी"),
        AppLanguageOption("as", "অসমীয়া"),
        AppLanguageOption("bn", "বাংলা"),
        AppLanguageOption("pa", "ਪੰਜਾਬੀ (ਗੁਰਮੁਖੀ)"),
        AppLanguageOption("gu", "ગુજરાતી"),
        AppLanguageOption("or", "ଓଡ଼ିଆ"),
        AppLanguageOption("ta", "தமிழ்"),
        AppLanguageOption("te", "తెలుగు"),
        AppLanguageOption("kn", "ಕನ್ನಡ"),
        AppLanguageOption("ml", "മലയാളം"),
        AppLanguageOption("si", "සිංහල"),
        AppLanguageOption("th", "ไทย"),
        AppLanguageOption("lo", "ລາວ"),
        AppLanguageOption("my", "မြန်မာ"),
        AppLanguageOption("km", "ខ្មែរ"),
        AppLanguageOption("ko", "한국어"),
    )

    private val knownOptions = suggested.drop(1) + all

    fun optionForTag(tag: String): AppLanguageOption =
        knownOptions.firstOrNull { it.tag == tag } ?: systemDefault

    fun isKnownTag(tag: String): Boolean =
        tag == SYSTEM_TAG || knownOptions.any { it.tag == tag }
}

data class EffectiveLanguage(
    val code: String,
    val translations: Map<String, String>? = null,
) {
    val isChinese: Boolean get() = code.startsWith("zh", ignoreCase = true)
    val isSimplifiedChinese: Boolean
        get() = code == "zh-Hans" || code == "zh-CN" || code == "zh-Hans-HK"
}

val LocalAppLanguageOption = staticCompositionLocalOf { AppLanguages.systemDefault }
val LocalAppLanguage = staticCompositionLocalOf { EffectiveLanguage("zh-Hans") }
val LocalSetAppLanguage = staticCompositionLocalOf<(AppLanguageOption) -> Unit> { {} }

private const val PREFS_NAME = "pixel_tuner_prefs"
private const val LANGUAGE_KEY = "app_language"

fun readStoredLanguage(context: Context): AppLanguageOption {
    val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(LANGUAGE_KEY, AppLanguages.SYSTEM_TAG)
    return if (stored != null && AppLanguages.isKnownTag(stored)) {
        AppLanguages.optionForTag(stored)
    } else {
        AppLanguages.systemDefault
    }
}

private fun storeLanguage(context: Context, option: AppLanguageOption) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(LANGUAGE_KEY, option.tag)
        .apply()
}

private object TranslationRepository {
    private val cache = mutableMapOf<String, Map<String, String>>()

    fun load(context: Context, code: String): Map<String, String> {
        cache[code]?.let { return it }
        val loaded = runCatching {
            val jsonText = context.assets
                .open("i18n/$code.json")
                .bufferedReader()
                .use { it.readText() }
            val json = org.json.JSONObject(jsonText)
            val result = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                result[key] = json.optString(key)
            }
            result
        }.getOrDefault(emptyMap())
        cache[code] = loaded
        return loaded
    }
}

private fun resolveSystemLanguageCode(locale: Locale): String {
    val language = locale.language.lowercase(Locale.ROOT)
    if (language == "zh") {
        val script = locale.script
        val country = locale.country.uppercase(Locale.ROOT)
        val traditional = script.equals("Hant", ignoreCase = true) ||
            (script.isEmpty() && (country == "TW" || country == "HK" || country == "MO"))
        return if (traditional) "zh-Hant" else "zh-Hans"
    }
    if (language == "sr") {
        return if (locale.script.equals("Latn", ignoreCase = true)) "sr-Latn" else "sr-Cyrl"
    }
    val normalized = when (language) {
        "az" -> "az-Latn"
        "bs" -> "bs-Latn"
        "uz" -> "uz-Latn"
        "iw" -> "he"
        "in" -> "id"
        "tl" -> "fil"
        "no" -> "nb"
        else -> language
    }
    return AppLanguages.all.firstOrNull { it.tag == normalized }?.tag ?: "en"
}

private fun loadEffectiveLanguage(context: Context, code: String): EffectiveLanguage {
    return when {
        code == "zh-Hans" || code == "zh-CN" || code == "zh-Hans-HK" ->
            EffectiveLanguage(code, null)
        code == "en" || code.startsWith("en-") ->
            EffectiveLanguage(code, EnglishTexts)
        else -> EffectiveLanguage(code, TranslationRepository.load(context, code))
    }
}

@Composable
fun AppLanguageProvider(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var option by remember { mutableStateOf(readStoredLanguage(context)) }
    val configuration = LocalConfiguration.current
    val locales = configuration.locales
    val systemLocale = if (locales.isEmpty) Locale.getDefault() else locales[0]
    val effectiveCode = if (option.tag == AppLanguages.SYSTEM_TAG) {
        resolveSystemLanguageCode(systemLocale)
    } else {
        option.tag
    }
    val effective = remember(effectiveCode) {
        loadEffectiveLanguage(context, effectiveCode)
    }
    val isRtl = effective.code == "ar" || effective.code == "he" ||
        effective.code == "fa" || effective.code == "ur"
    CompositionLocalProvider(
        LocalAppLanguageOption provides option,
        LocalAppLanguage provides effective,
        LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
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
    var result = when {
        language.isSimplifiedChinese -> template
        else -> language.translations?.get(template) ?: EnglishTexts[template] ?: template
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
    if (language.isSimplifiedChinese) return message
    val direct = language.translations?.get(message) ?: EnglishTexts[message]
    if (direct != null) return direct
    val regexTemplates = listOf(
        Regex("^GitHub API 暂时不可用（HTTP (\\d+)）$") to "GitHub API 暂时不可用（HTTP %s）",
        Regex("^无法写入系统设置（su 退出码 (\\d+)）$") to "无法写入系统设置（su 退出码 %s）",
        Regex("^系统设置未生效：(.+) 期望 (.+)，实际 (.+)$") to "系统设置未生效：%s 期望 %s，实际 %s",
        Regex("^系统设置未生效：(.+)$") to "系统设置未生效：%s",
        Regex("^退出码 (\\d+)$") to "退出码 %s",
    )
    for ((pattern, template) in regexTemplates) {
        val match = pattern.matchEntire(message)
        if (match != null) {
            return translate(language, template, *match.groupValues.drop(1).toTypedArray())
        }
    }
    val prefixes = listOf(
        "网络连接失败：",
        "检查更新失败：",
        "操作失败：",
        "重启失败：",
        "部分应用重启失败：",
        "无法读取状态栏设置：",
    )
    for (prefix in prefixes) {
        if (message.startsWith(prefix)) {
            val rest = message.removePrefix(prefix)
            val restText = language.translations?.get(rest) ?: EnglishTexts[rest] ?: rest
            return translate(language, prefix + "%s", restText)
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
    "GitHub API 暂时不可用（HTTP %s）" to "GitHub API is temporarily unavailable (HTTP %s)",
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
    "应用语言" to "App language",
    "系统默认设置" to "System default",
    "建议的语言" to "Suggested languages",
    "所有语言" to "All languages",
    "搜索语言" to "Search languages",
    "未找到语言" to "No languages found",
)
