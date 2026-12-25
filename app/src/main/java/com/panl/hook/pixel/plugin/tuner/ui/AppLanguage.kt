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
        AppLanguageOption("yue-Hans", "粤语（简体）"),
        AppLanguageOption("yue-Hant", "粤语（繁体）"),
        AppLanguageOption("en-HK", "English (Hong Kong)"),
        AppLanguageOption("en-US", "English (United States)"),
    )

    val all: List<AppLanguageOption> = listOf(
        AppLanguageOption("zh-Hant", "繁體中文"),
        AppLanguageOption("zh-Hans", "简体中文"),
        AppLanguageOption("ja", "日本語"),
        AppLanguageOption("zh-CN", "中文（中国）"),
        AppLanguageOption("yue-Hans", "粤语（简体）"),
        AppLanguageOption("yue-Hant", "粤语（繁体）"),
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
    val isChinese: Boolean
        get() = code.startsWith("zh", ignoreCase = true) ||
            code.startsWith("yue", ignoreCase = true)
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
    if (language == "yue") {
        val script = locale.script
        val country = locale.country.uppercase(Locale.ROOT)
        val traditional = script.equals("Hant", ignoreCase = true) ||
            (script.isEmpty() && (country == "HK" || country == "MO"))
        return if (traditional) "yue-Hant" else "yue-Hans"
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
    "Root 检测" to "Root check",
    "正在检测 Root…" to "Checking root…",
    "已获取 Root 权限" to "Root access granted",
    "未获取 Root 权限" to "Root access not granted",
    "重新检测" to "Check again",
    "关闭" to "Close",
    "正在重启作用域应用…" to "Restarting scoped apps…",
    "正在重启 %s/%s：%s" to "Restarting %s/%s: %s",
    "漫游" to "Roaming",
    "提高息屏亮度" to "Boost AOD brightness",
    "开启后会提高常驻息屏显示的最低亮度" to "Raises the minimum brightness of Always-on display when enabled",
    "息屏亮度" to "AOD brightness",
    "亮度" to "Brightness",
    "锁屏壁纸模糊" to "Lockscreen wallpaper blur",
    "关闭后，熄屏显示中的锁屏壁纸将不再模糊" to "Turn off to keep the lockscreen wallpaper sharp in Always-on display",
    "指纹" to "Fingerprint",
    "指纹识别界面选项" to "Fingerprint recognition screen options",
    "指纹白色背景" to "Fingerprint white background",
    "关闭后，指纹识别时不再显示白色背景" to "Turn off to hide the white background while scanning your fingerprint",
    "自定义指纹样式" to "Custom fingerprint style",
    "支持单个汉字、英文字母、emoji，以及任意尺寸的 SVG / PNG / WebP 图片" to "Supports a single Chinese character, English letter, or emoji, and SVG / PNG / WebP images of any size",
    "样式大小" to "Style size",
    "自定义大小" to "Custom size",
    "自定义指纹大小" to "Custom fingerprint size",
    "请输入 10 到 400 之间的整数（px）" to "Enter a whole number from 10 to 400 (px)",
    "大小（px）" to "Size (px)",
    "当前：系统默认" to "Current: System default",
    "当前：文字 %s" to "Current: %s",
    "当前：自定义图片" to "Current: Custom image",
    "文字 / Emoji" to "Text / Emoji",
    "载入图片" to "Load image",
    "恢复默认" to "Restore default",
    "自定义指纹文字" to "Custom fingerprint text",
    "请输入单个汉字、英文字母或 emoji" to "Enter a single Chinese character, English letter, or emoji",
    "指纹文字" to "Fingerprint text",
    "应用" to "Apply",
    "仅支持 SVG、PNG、WebP 图片" to "Only SVG, PNG, and WebP images are supported",
    "图片载入失败" to "Could not load image",
    "图片过大" to "Image is too large",
    "气泡" to "Bubbles",
    "添加已安装应用，点击图标以气泡方式打开" to "Add installed apps and tap an icon to open it as a bubble",
    "应用气泡" to "App bubbles",
    "点击应用图标，以气泡形式打开。" to "Tap an app icon to open it as a bubble.",
    "还没有添加应用，点击加号选择应用。" to "No apps added yet. Tap the plus button to choose apps.",
    "添加应用" to "Add app",
    "管理应用" to "Manage apps",
    "选择应用" to "Choose apps",
    "勾选要在气泡页面显示的应用" to "Select the apps to show on the Bubbles page",
    "搜索应用" to "Search apps",
    "未找到应用" to "No apps found",
    "完成" to "Done",
    "气泡打开失败" to "Could not open the app in a bubble",
    "侧滑返回呼出添加面板" to "Swipe back to open app panel",
    "用侧面返回手势并按住设定时间后松手，打开气泡添加应用的面板。" to "Swipe back from the edge, hold for the set time, then release to open the bubble app panel.",
    "侧滑时间" to "Swipe-back hold time",
    "%s 秒" to "%s sec",
    "不用松手即可呼出" to "Open without releasing",
    "开启后，侧滑并按住到设定时间会立即打开面板。" to "When on, hold the side-back gesture for the set time to open the panel immediately.",
    "左右分区下拉" to "Left/right split swipe",
    "状态栏左半边下滑打开通知中心，右半边下滑打开控制中心。" to "Swipe down on the left half of the status bar for notifications, or on the right half for Control Center.",
    "已开启左右分区下拉。" to "Left/right split swipe enabled.",
    "已关闭左右分区下拉。" to "Left/right split swipe disabled.",
    "左右滑动切换面板" to "Swipe between panels",
    "在通知中心左滑打开控制中心，在控制中心右滑打开通知中心。" to "Swipe left in Notifications to open Control Center; swipe right in Control Center to open Notifications.",
    "已开启左右滑动切换面板。" to "Panel swipe switching enabled.",
    "已关闭左右滑动切换面板。" to "Panel swipe switching disabled.",
    "手势" to "Gestures",
    "三指截图" to "Three-finger screenshot",
    "三指下滑截图" to "Three-finger swipe to take a screenshot",
    "三指下滑截取当前屏幕。" to "Swipe down with three fingers to capture the current screen.",
    "已开启三指截图。" to "Three-finger screenshot enabled.",
    "已关闭三指截图。" to "Three-finger screenshot disabled.",
    "三指截图与四指气泡手势" to "Three-finger screenshot and four-finger bubble gestures",
    "四指收拢" to "Four-finger pinch",
    "四指张开" to "Four-finger spread",
    "四指收拢将当前应用放入气泡模式。" to "Pinch with four fingers to put the current app into bubble mode.",
    "四指张开让气泡应用退出气泡模式。" to "Spread four fingers to take the bubbled app out of bubble mode.",
    "已开启四指收拢进入气泡。" to "Four-finger pinch to bubble enabled.",
    "已关闭四指收拢进入气泡。" to "Four-finger pinch to bubble disabled.",
    "已开启四指张开退出气泡。" to "Four-finger spread to exit bubble enabled.",
    "已关闭四指张开退出气泡。" to "Four-finger spread to exit bubble disabled.",
    "三指上滑分屏" to "Three-finger swipe up to split screen",
    "三指上滑让当前应用进入分屏模式。" to "Swipe up with three fingers to put the current app into split screen.",
    "已开启三指上滑分屏。" to "Three-finger swipe up to split screen enabled.",
    "已关闭三指上滑分屏。" to "Three-finger swipe up to split screen disabled.",
    "三指截图、分屏与四指气泡手势" to "Three-finger screenshot, split screen, and four-finger bubble gestures",
    "四指气泡手势" to "Four-finger bubble gestures",
    "四指收拢将当前应用放入气泡模式，四指张开让气泡应用退出气泡模式。" to "Pinch with four fingers to put the current app into bubble mode; spread four fingers to take the bubbled app out of bubble mode.",
    "已开启四指气泡手势。" to "Four-finger bubble gestures enabled.",
    "已关闭四指气泡手势。" to "Four-finger bubble gestures disabled.",
    "双击桌面锁屏" to "Double-tap home to lock",
    "双击桌面空白处进去锁屏状态" to "Double-tap an empty area of the home screen to lock the screen",
    "已开启双击桌面空白处锁屏。" to "Double-tap empty home area to lock enabled.",
    "已关闭双击桌面空白处锁屏。" to "Double-tap empty home area to lock disabled.",
    "双击锁屏区域锁屏" to "Double-tap lock screen area to sleep",
    "在锁屏界面空白区域双击后熄灭屏幕。" to "Double-tap an empty area of the lock screen to turn the screen off.",
    "已开启双击锁屏区域锁屏。" to "Double-tap lock screen area to sleep enabled.",
    "已关闭双击锁屏区域锁屏。" to "Double-tap lock screen area to sleep disabled.",
    "系统桌面" to "System launcher",
    "最近任务卡片样式" to "Recents card style",
    "最近任务管理样式" to "Recent tasks style",
    "堆叠" to "Stacked",
    "平铺" to "Tiled",
    "关闭时使用系统默认平铺样式，开启时使用 iOS 堆叠样式。" to "Off uses the system's default flat style; on uses the iOS stacked style.",
    "已切换为 iOS 堆叠样式。" to "Switched to the iOS stacked style.",
    "已切换为系统默认平铺样式。" to "Switched to the system's default flat style.",
    "日志" to "Logs",
    "旧日志" to "Legacy log",
    "未知进程" to "Unknown process",
    "模块加载" to "Module load",
    "模块日志" to "Module logs",
    "详细日志" to "Detailed logs",
    "日志已保存到 下载/PixelPluginTuner" to "Logs saved to Download/PixelPluginTuner",
    "保存日志失败或日志为空" to "Could not save logs, or logs are empty",
    "保存到本地" to "Save locally",
    "Pixel Plugin Tuner 模块日志" to "Pixel Plugin Tuner module logs",
    "（日志为空）" to "(Logs are empty)",
    "分享模块日志" to "Share module logs",
    "没有可用的分享应用" to "No app available to share",
    "分享" to "Share",
    "刷新" to "Refresh",
    "清空" to "Clear",
    "暂无模块加载日志。请先重启作用域应用（或重启 SystemUI/Launcher），再回到此页查看。" to "No module load logs yet. Restart the scoped apps (or SystemUI/Launcher), then return here.",
    "暂无详细日志。复现失效的功能后再回来查看，或打开对应开关后重试。" to "No detailed logs yet. Reproduce the issue and return here, or enable the relevant switch and try again.",
    "清空模块日志？" to "Clear module logs?",
    "将删除当前已记录的全部模块日志，此操作无法撤销。" to "All recorded module logs will be deleted. This cannot be undone.",
    "确认清空" to "Clear",
    "日志已清空" to "Logs cleared",
    "当前最近任务样式预览" to "Preview of the current recent tasks style",
    "较旧的任务向左收拢叠放，新任务从右侧覆盖。" to "Older tasks gather and overlap to the left while new tasks slide in from the right.",
    "早期版本 · 不稳定" to "Early version · Unstable",
    "任务等宽并排展示，左右滑动浏览应用。" to "Tasks sit side by side at equal width and scroll horizontally.",
    "保存失败，请检查写入安全设置的权限。" to "Could not save. Check permission to modify secure settings.",
    "关闭 Google Feed" to "Turn off Google Feed",
    "关闭后，系统桌面最右侧的 Google 资讯页将不再显示。切换后请重启桌面或手机使布局刷新。" to "When turned off, the Google News page at the far right of the home screen is hidden. Restart the launcher or phone after switching to refresh the layout.",
)
