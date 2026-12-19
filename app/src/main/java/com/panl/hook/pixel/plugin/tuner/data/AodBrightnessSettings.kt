package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AodBrightnessState(
    val enabled: Boolean,
    val level: Int,
)

/**
 * Settings shared with the SystemUI AOD brightness hook. Values are stored in
 * Settings.Secure so both the app process and SystemUI can read them.
 */
object AodBrightnessSettings {
    const val KEY_ENABLED = "pixel_tuner_aod_brightness_boost"
    const val KEY_LEVEL = "pixel_tuner_aod_brightness_level"
    const val DEFAULT_LEVEL = 5

    fun read(context: Context): AodBrightnessState {
        val enabled = readSecureInt(context, KEY_ENABLED, 0) != 0
        val level = readSecureInt(context, KEY_LEVEL, DEFAULT_LEVEL).coerceIn(0, 100)
        return AodBrightnessState(enabled = enabled, level = level)
    }

    suspend fun setEnabled(context: Context, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(context, KEY_ENABLED, if (enabled) 1 else 0).getOrThrow()
            }
        }

    suspend fun setLevel(context: Context, level: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(context, KEY_LEVEL, level.coerceIn(0, 100)).getOrThrow()
            }
        }

}

/**
 * Controls the ambient-AOD wallpaper blur (SceneTransitionBlurViewModel).
 * Blur stays enabled by default, preserving the stock AOD wallpaper look.
 */
object AodWallpaperBlurSettings {
    const val KEY_WALLPAPER_BLUR = "pixel_tuner_aod_wallpaper_blur"

    fun read(context: Context): Boolean =
        readSecureInt(context, KEY_WALLPAPER_BLUR, 1) != 0

    suspend fun setEnabled(context: Context, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(
                    context,
                    KEY_WALLPAPER_BLUR,
                    if (enabled) 1 else 0,
                ).getOrThrow()
            }
        }
}

internal fun readSecureInt(context: Context, key: String, default: Int): Int {
    return try {
        Settings.Secure.getInt(context.contentResolver, key, default)
    } catch (_: Throwable) {
        val result = RootShell.exec("settings get secure $key")
        if (result.ok) result.output.trim().toIntOrNull() ?: default else default
    }
}

internal fun readSecureString(context: Context, key: String, default: String?): String? {
    return try {
        Settings.Secure.getString(context.contentResolver, key) ?: default
    } catch (_: Throwable) {
        val result = RootShell.exec("settings get secure $key")
        val value = result.output.trimEnd('\r', '\n')
        if (result.ok && value != "null") value else default
    }
}

internal fun writeSecureInt(context: Context, key: String, value: Int): Result<Unit> {
    return runCatching {
        var written = false
        try {
            written = Settings.Secure.putInt(context.contentResolver, key, value)
        } catch (_: SecurityException) {
            // Non-system apps cannot write all Secure values; use root.
        }
        if (!written) {
            val result = RootShell.exec("settings put secure $key $value")
            if (!result.ok) {
                error(
                    result.output.ifBlank {
                        "无法写入系统设置（su 退出码 ${result.exitCode}）"
                    },
                )
            }
        }
        val actual = try {
            Settings.Secure.getInt(context.contentResolver, key, -1)
        } catch (_: Throwable) {
            RootShell.exec("settings get secure $key").takeIf { it.ok }
                ?.output?.trim()?.toIntOrNull() ?: -1
        }
        if (actual != value) error("系统设置未生效：$key")
    }
}

internal fun writeSecureString(context: Context, key: String, value: String): Result<Unit> {
    return runCatching {
        var written = false
        try {
            written = Settings.Secure.putString(context.contentResolver, key, value)
        } catch (_: SecurityException) {
            // Non-system apps cannot write all Secure values; use root.
        }
        if (!written) {
            val quoted = "'" + value.replace("'", "'\\''") + "'"
            val result = RootShell.exec("settings put secure $key $quoted")
            if (!result.ok) {
                error(
                    result.output.ifBlank {
                        "无法写入系统设置（su 退出码 ${result.exitCode}）"
                    },
                )
            }
        }
        if (readSecureString(context, key, null) != value) {
            error("系统设置未生效：$key")
        }
    }
}
