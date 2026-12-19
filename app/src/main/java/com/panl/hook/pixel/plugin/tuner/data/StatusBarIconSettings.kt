package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class BatteryDisplayMode {
    AlwaysPercent,
    Charging,
    Hidden,
}

enum class ClockDisplayMode {
    Seconds,
    HoursMinutes,
    Hidden,
}

data class StatusBarIconState(
    val hiddenTokens: Set<String>,
    val batteryMode: BatteryDisplayMode,
    val clockMode: ClockDisplayMode,
    val showLowPriority: Boolean,
)

/**
 * Mirrors SystemUI Tuner's status bar preferences. SystemUI reads the comma
 * separated icon_blacklist through TunerService, so writing the same Secure
 * settings hides or restores icons immediately without a SystemUI restart.
 */
object StatusBarIconSettings {
    const val KEY_ICON_HIDE_LIST = "icon_blacklist"
    const val KEY_SHOW_BATTERY_PERCENT = "status_bar_show_battery_percent"
    const val KEY_CLOCK_SECONDS = "clock_seconds"
    const val KEY_LOW_PRIORITY = "low_priority"
    const val TOKEN_BATTERY = "battery"
    const val TOKEN_CLOCK = "clock"

    fun read(context: Context): StatusBarIconState {
        val hidden = readHiddenTokens(context)
        val batteryMode = when {
            TOKEN_BATTERY in hidden -> BatteryDisplayMode.Hidden
            readSystemInt(context, KEY_SHOW_BATTERY_PERCENT, 0) != 0 ->
                BatteryDisplayMode.AlwaysPercent
            else -> BatteryDisplayMode.Charging
        }
        val clockMode = when {
            TOKEN_CLOCK in hidden -> ClockDisplayMode.Hidden
            readSecureInt(context, KEY_CLOCK_SECONDS, 0) != 0 -> ClockDisplayMode.Seconds
            else -> ClockDisplayMode.HoursMinutes
        }
        return StatusBarIconState(
            hiddenTokens = hidden,
            batteryMode = batteryMode,
            clockMode = clockMode,
            showLowPriority = readSecureInt(context, KEY_LOW_PRIORITY, 0) != 0,
        )
    }

    suspend fun setIconVisible(
        context: Context,
        token: String,
        visible: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val hidden = readHiddenTokens(context).toMutableSet()
            if (visible) hidden.remove(token) else hidden.add(token)
            putSecureString(context, KEY_ICON_HIDE_LIST, hidden.joinToString(",")).getOrThrow()
        }
    }

    suspend fun setBatteryMode(
        context: Context,
        mode: BatteryDisplayMode,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val hidden = readHiddenTokens(context).toMutableSet()
            val percent = if (mode == BatteryDisplayMode.AlwaysPercent) 1 else 0
            if (mode == BatteryDisplayMode.Hidden) {
                hidden.add(TOKEN_BATTERY)
            } else {
                hidden.remove(TOKEN_BATTERY)
            }
            putSystemInt(context, KEY_SHOW_BATTERY_PERCENT, percent).getOrThrow()
            putSecureString(context, KEY_ICON_HIDE_LIST, hidden.joinToString(",")).getOrThrow()
        }
    }

    suspend fun setClockMode(
        context: Context,
        mode: ClockDisplayMode,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val hidden = readHiddenTokens(context).toMutableSet()
            val seconds = if (mode == ClockDisplayMode.Seconds) 1 else 0
            if (mode == ClockDisplayMode.Hidden) {
                hidden.add(TOKEN_CLOCK)
            } else {
                hidden.remove(TOKEN_CLOCK)
            }
            putSecureString(context, KEY_CLOCK_SECONDS, seconds.toString()).getOrThrow()
            putSecureString(context, KEY_ICON_HIDE_LIST, hidden.joinToString(",")).getOrThrow()
        }
    }

    suspend fun setShowLowPriority(
        context: Context,
        show: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            putSecureString(context, KEY_LOW_PRIORITY, if (show) "1" else "0").getOrThrow()
        }
    }

    private fun readHiddenTokens(context: Context): Set<String> {
        return readSecureString(context, KEY_ICON_HIDE_LIST)
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun readSecureString(context: Context, key: String): String? {
        return try {
            Settings.Secure.getString(context.contentResolver, key)
        } catch (_: Throwable) {
            val result = RootShell.exec("settings get secure $key")
            if (result.ok) result.output.trim().takeUnless { it == "null" } else null
        }
    }

    private fun readSecureInt(context: Context, key: String, default: Int): Int {
        return try {
            Settings.Secure.getInt(context.contentResolver, key, default)
        } catch (_: Throwable) {
            RootShell.exec("settings get secure $key").takeIf { it.ok }?.output?.trim()?.toIntOrNull()
                ?: default
        }
    }

    private fun readSystemInt(context: Context, key: String, default: Int): Int {
        return try {
            Settings.System.getInt(context.contentResolver, key, default)
        } catch (_: Throwable) {
            RootShell.exec("settings get system $key").takeIf { it.ok }?.output?.trim()?.toIntOrNull()
                ?: default
        }
    }

    private fun putSecureString(context: Context, key: String, value: String): Result<Unit> {
        return runCatching {
            val written = try {
                Settings.Secure.putString(context.contentResolver, key, value)
            } catch (_: Throwable) {
                false
            }
            if (!written) {
                val result = RootShell.exec("settings put secure $key ${shellQuote(value)}")
                if (!result.ok) {
                    error(result.output.ifBlank { "无法写入系统设置（su 退出码 ${result.exitCode}）" })
                }
            }
            if (readSecureString(context, key) != value) {
                error("系统设置未生效：$key")
            }
        }
    }

    private fun putSystemInt(context: Context, key: String, value: Int): Result<Unit> {
        return runCatching {
            val written = try {
                Settings.System.putInt(context.contentResolver, key, value)
            } catch (_: Throwable) {
                false
            }
            if (!written) {
                val result = RootShell.exec("settings put system $key $value")
                if (!result.ok) {
                    error(result.output.ifBlank { "无法写入系统设置（su 退出码 ${result.exitCode}）" })
                }
            }
            if (readSystemInt(context, key, Int.MIN_VALUE) != value) {
                error("系统设置未生效：$key")
            }
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
