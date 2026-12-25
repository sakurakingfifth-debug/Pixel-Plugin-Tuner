package com.panl.hook.pixel.plugin.tuner.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.provider.Settings
import com.panl.hook.pixel.plugin.tuner.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

const val ACTION_HOOK_PING = "com.panl.hook.pixel.plugin.tuner.action.HOOK_PING"
const val SETTING_DUAL_SHADE = "dual_shade"
const val SETTING_GOOGLE_FEED_DISABLED = "pixel_tuner_google_feed_disabled"
const val SETTING_DUAL_SHADE_SPLIT_GESTURE = "pixel_tuner_dual_shade_split_gesture"
const val SETTING_DUAL_SHADE_HORIZONTAL_SWIPE = "pixel_tuner_dual_shade_horizontal_swipe"
const val SETTING_GESTURE_THREE_FINGER_SCREENSHOT =
    "pixel_tuner_gesture_three_finger_screenshot"
const val SETTING_GESTURE_THREE_FINGER_SPLIT_SCREEN =
    "pixel_tuner_gesture_three_finger_split_screen"
const val SETTING_GESTURE_FOUR_FINGER_PINCH_BUBBLE =
    "pixel_tuner_gesture_four_finger_pinch_bubble"
const val SETTING_GESTURE_FOUR_FINGER_SPREAD_EXIT =
    "pixel_tuner_gesture_four_finger_spread_exit"
const val SETTING_GESTURE_FOUR_FINGER_BUBBLE =
    "pixel_tuner_gesture_four_finger_bubble"
const val SETTING_GESTURE_DOUBLE_TAP_SLEEP =
    "pixel_tuner_gesture_double_tap_sleep"
const val SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP =
    "double_tap_sleep_gesture"
const val SETTING_RECENTS_STACKED_STYLE =
    "pixel_tuner_recents_stacked_style"
const val SETTING_DOZE_ALWAYS_ON = "doze_always_on"
const val SETTING_DOZE_WALLPAPER_ENABLED = "doze_always_on_wallpaper_enabled"
const val SETTING_TRANSPARENT_SHADE_PANEL = "pixel_tuner_transparent_shade_panel"

data class ShellResult(
    val ok: Boolean,
    val exitCode: Int,
    val output: String,
)

data class RestartProgress(
    val current: Int,
    val total: Int,
    val packageName: String?,
)

/**
 * UI-facing system operations. Technical diagnostics live in logs, not on the
 * launcher screen; the only non-setting call is the Hook health handshake.
 */
object SystemController {

    private const val KEY_DOZE_ALWAYS_ON = SETTING_DOZE_ALWAYS_ON
    private const val KEY_DOZE_WALLPAPER = SETTING_DOZE_WALLPAPER_ENABLED

    fun readDualShade(context: Context): Boolean = readDualShadeRaw(context) == 1

    fun readGoogleFeedDisabled(context: Context): Boolean =
        readSecureInt(context, SETTING_GOOGLE_FEED_DISABLED, 0) == 1

    fun readDualShadeRaw(context: Context): Int = readSecureInt(context, SETTING_DUAL_SHADE, -1)

    fun readDualShadeSplitGesture(context: Context): Boolean =
        readSecureInt(context, SETTING_DUAL_SHADE_SPLIT_GESTURE, 0) == 1

    fun readDualShadeHorizontalSwipe(context: Context): Boolean =
        readSecureInt(context, SETTING_DUAL_SHADE_HORIZONTAL_SWIPE, 0) == 1

    fun readGestureThreeFingerScreenshot(context: Context): Boolean =
        readSecureInt(context, SETTING_GESTURE_THREE_FINGER_SCREENSHOT, 0) == 1

    fun readGestureThreeFingerSplitScreen(context: Context): Boolean =
        readSecureInt(context, SETTING_GESTURE_THREE_FINGER_SPLIT_SCREEN, 0) == 1

    fun readGestureFourFingerPinchBubble(context: Context): Boolean =
        readSecureInt(context, SETTING_GESTURE_FOUR_FINGER_PINCH_BUBBLE, 0) == 1

    fun readGestureFourFingerSpreadExit(context: Context): Boolean =
        readSecureInt(context, SETTING_GESTURE_FOUR_FINGER_SPREAD_EXIT, 0) == 1

    fun readGestureFourFingerBubble(context: Context): Boolean {
        val combined = readSecureInt(context, SETTING_GESTURE_FOUR_FINGER_BUBBLE, -1)
        if (combined >= 0) return combined == 1
        return readGestureFourFingerPinchBubble(context) ||
            readGestureFourFingerSpreadExit(context)
    }

    fun readGestureDoubleTapSleep(context: Context): Boolean =
        readSecureInt(context, SETTING_GESTURE_DOUBLE_TAP_SLEEP, 0) == 1

    fun readGestureDoubleTapLockscreenSleep(context: Context): Boolean =
        readSystemInt(context, SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP, 0) == 1

    fun readRecentsStackedStyle(context: Context): Boolean =
        readSecureInt(context, SETTING_RECENTS_STACKED_STYLE, 0) == 1

    fun readAodEnabled(context: Context): Boolean = readSecureInt(context, KEY_DOZE_ALWAYS_ON, 0) == 1

    fun readAodWallpaperEnabled(context: Context): Boolean =
        readSecureInt(context, KEY_DOZE_WALLPAPER, 0) == 1

    /** Default is enabled: the shade panel backdrop is removed out of the box. */
    fun readTransparentShadePanel(context: Context): Boolean =
        readSecureInt(context, SETTING_TRANSPARENT_SHADE_PANEL, 1) == 1

    private fun readSecureInt(context: Context, key: String, default: Int): Int {
        return try {
            Settings.Secure.getInt(context.contentResolver, key, default)
        } catch (_: SecurityException) {
            // Hidden Secure keys such as doze_always_on_wallpaper_enabled are
            // write-only to ordinary apps on Android 12+; read them through
            // the rooted shell instead of reporting a false -1.
            readWithRoot(key) ?: default
        } catch (_: Throwable) {
            default
        }
    }

    private fun readWithRoot(key: String): Int? {
        val result = RootShell.exec("settings get secure $key")
        return if (result.ok) result.output.trim().toIntOrNull() else null
    }

    private fun readSystemInt(context: Context, key: String, default: Int): Int {
        return try {
            Settings.System.getInt(context.contentResolver, key, default)
        } catch (_: SecurityException) {
            val result = RootShell.exec("settings get system $key")
            if (result.ok) result.output.trim().toIntOrNull() ?: default else default
        } catch (_: Throwable) {
            default
        }
    }

    suspend fun setDualShade(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_DUAL_SHADE, enabled)

    suspend fun setGoogleFeedDisabled(context: Context, disabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GOOGLE_FEED_DISABLED, disabled)

    suspend fun setDualShadeSplitGesture(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_DUAL_SHADE_SPLIT_GESTURE, enabled)

    suspend fun setDualShadeHorizontalSwipe(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_DUAL_SHADE_HORIZONTAL_SWIPE, enabled)

    suspend fun setGestureThreeFingerScreenshot(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GESTURE_THREE_FINGER_SCREENSHOT, enabled)

    suspend fun setGestureThreeFingerSplitScreen(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GESTURE_THREE_FINGER_SPLIT_SCREEN, enabled)

    suspend fun setGestureFourFingerPinchBubble(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GESTURE_FOUR_FINGER_PINCH_BUBBLE, enabled)

    suspend fun setGestureFourFingerSpreadExit(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GESTURE_FOUR_FINGER_SPREAD_EXIT, enabled)

    suspend fun setGestureFourFingerBubble(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GESTURE_FOUR_FINGER_BUBBLE, enabled)

    suspend fun setGestureDoubleTapSleep(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_GESTURE_DOUBLE_TAP_SLEEP, enabled)

    suspend fun setGestureDoubleTapLockscreenSleep(
        context: Context,
        enabled: Boolean,
    ): Result<Unit> = setSystemFlag(
        context,
        SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP,
        enabled,
    )

    suspend fun setRecentsStackedStyle(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_RECENTS_STACKED_STYLE, enabled)

    suspend fun setAodEnabled(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, KEY_DOZE_ALWAYS_ON, enabled)

    suspend fun setAodWallpaperEnabled(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, KEY_DOZE_WALLPAPER, enabled)

    suspend fun setTransparentShadePanel(context: Context, enabled: Boolean): Result<Unit> =
        setSecureFlag(context, SETTING_TRANSPARENT_SHADE_PANEL, enabled)

    /**
     * All writes go through Settings.Secure first. A normal app cannot hold
     * WRITE_SECURE_SETTINGS, so a rooted shell is the fallback on this test
     * device. Reads are verified immediately after every write.
     */
    private suspend fun setSecureFlag(
        context: Context,
        key: String,
        enabled: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val value = if (enabled) 1 else 0
            var written = false
            try {
                written = Settings.Secure.putInt(context.contentResolver, key, value)
            } catch (_: SecurityException) {
                // Expected for a non-system app. Fall through to KernelSU root.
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

            val actual = readSecureInt(context, key, -1)
            if (actual != value) {
                error("系统设置未生效：$key 期望 $value，实际 $actual")
            }
        }
    }

    private suspend fun setSystemFlag(
        context: Context,
        key: String,
        enabled: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val value = if (enabled) 1 else 0
            var written = false
            try {
                written = Settings.System.putInt(context.contentResolver, key, value)
            } catch (_: SecurityException) {
                // Normal apps usually lack WRITE_SETTINGS; KernelSU supplies it.
            }

            if (!written) {
                val result = RootShell.exec("settings put system $key $value")
                if (!result.ok) {
                    error(
                        result.output.ifBlank {
                            "无法写入系统设置（su 退出码 ${result.exitCode}）"
                        },
                    )
                }
            }

            val actual = readSystemInt(context, key, -1)
            if (actual != value) {
                error("系统设置未生效：$key 期望 $value，实际 $actual")
            }
        }
    }

    suspend fun restartScopedApps(
        context: Context,
        onProgress: suspend (RestartProgress) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // 系统框架(android)是旋转锁的 hook 作用域之一，但 force-stop android
            // 会直接杀 system_server；批量“重启作用域应用”绝不能包含它。
            val packages = readLsposedScope(context).filterNot { it == "android" }
            if (packages.isEmpty()) error("没有找到可重启的 LSPosed 作用域应用")
            val ordered = packages.sortedBy { if (it == "com.android.systemui") 1 else 0 }
            val total = ordered.size
            val failed = mutableListOf<String>()
            onProgress(RestartProgress(current = 0, total = total, packageName = null))
            // Restart SystemUI last so the other scoped apps are stopped
            // before the status/navigation bars briefly disappear.
            ordered.forEachIndexed { index, pkg ->
                onProgress(
                    RestartProgress(
                        current = index + 1,
                        total = total,
                        packageName = pkg,
                    ),
                )
                // Leave each step readable while the native restart runs.
                delay(700)
                val pid = RootShell.exec("pidof $pkg")
                if (pid.ok && pid.output.isNotBlank()) {
                    val command = if (pkg == "com.android.systemui") {
                        "killall $pkg"
                    } else {
                        "am force-stop $pkg"
                    }
                    val result = RootShell.exec(command)
                    if (!result.ok) {
                        failed += "$pkg: ${result.output.ifBlank { "退出码 ${result.exitCode}" }}"
                    }
                }
            }
            onProgress(RestartProgress(current = total, total = total, packageName = null))
            if (failed.isNotEmpty()) error("部分应用重启失败：${failed.joinToString("; ")}")
        }
    }

    /**
     * Read the apps ticked in LSPosed Manager for this module. The manager
     * keeps its per-user scope in modules_config.db; we copy the DB (and its
     * WAL) to our own cache with root and query it through Android's SQLite.
     */
    private fun readLsposedScope(context: Context): List<String> {
        val installed = { pkg: String ->
            pkg != "system" &&
                pkg != context.packageName &&
                runCatching {
                    context.packageManager.getApplicationInfo(pkg, 0)
                    true
                }.getOrDefault(false)
        }
        try {
            val dir = File(context.cacheDir, "lsposed_scope")
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) return fallbackScope(context, installed)
            val root = "/data/adb/lspd/config"
            val uid = android.os.Process.myUid()
            val copy = RootShell.exec(
                "cp $root/modules_config.db '${dir.absolutePath}/modules_config.db' " +
                    "&& (cp $root/modules_config.db-wal '${dir.absolutePath}/modules_config.db-wal' 2>/dev/null || true) " +
                    "&& (cp $root/modules_config.db-shm '${dir.absolutePath}/modules_config.db-shm' 2>/dev/null || true) " +
                    "&& chown $uid:$uid '${dir.absolutePath}'/* " +
                    "&& chmod 600 '${dir.absolutePath}'/*",
            )
            if (!copy.ok) return fallbackScope(context, installed)
            val found = mutableListOf<String>()
            val db = SQLiteDatabase.openDatabase(
                File(dir, "modules_config.db").absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            )
            db.rawQuery(
                "SELECT app_pkg_name FROM scope WHERE module_pkg_name = ? AND user_id = ?",
                arrayOf(context.packageName, (android.os.Process.myUid() / 100000).toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val pkg = cursor.getString(0)
                    if (installed(pkg) && pkg !in found) found.add(pkg)
                }
            }
            db.close()
            if (found.isNotEmpty()) return found
        } catch (_: Throwable) {
            // Fall back to the static scope declared in the module manifest.
        }
        return fallbackScope(context, installed)
    }

    private fun fallbackScope(
        context: Context,
        installed: (String) -> Boolean,
    ): List<String> {
        return context.resources.getStringArray(R.array.xposedscope)
            .filter(installed)
            .distinct()
    }

    /**
     * A small ordered-broadcast handshake with the module running in SystemUI.
     * It is deliberately cheap and only used to show a single warning when the
     * module has not been enabled for SystemUI yet.
     */
    suspend fun isHookOnline(context: Context): Boolean = withContext(Dispatchers.IO) {
        val latch = CountDownLatch(1)
        val answer = AtomicReference<String?>(null)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                answer.set(resultData)
                latch.countDown()
            }
        }

        try {
            val intent = Intent(ACTION_HOOK_PING).setPackage("com.android.systemui")
            context.sendOrderedBroadcast(intent, null, receiver, null, 0, "offline", null)
            latch.await(1_500, TimeUnit.MILLISECONDS)
            // Android17 部分 ROM 对跨进程 ordered broadcast 的返回结果不稳定；
            // SystemUI hook 成功注册 receiver 后会写入此就绪标记。
            answer.get() == "active" ||
                Settings.Secure.getInt(context.contentResolver, "pixel_tuner_systemui_hooks_ready", 0) == 1 ||
                Settings.Global.getInt(context.contentResolver, "pixel_tuner_systemui_hooks_ready", 0) == 1 ||
                // 部分 ROM 拒绝 SystemUI 写入 Secure 标记，但模块日志已通过广播落盘。
                ModuleLog.read(context).contains("SystemUI hooks installed")
        } catch (_: Throwable) {
            false
        }
    }
}

object RootShell {
    fun exec(command: String, timeoutSeconds: Long = 20): ShellResult {
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            process.outputStream.close()

            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return ShellResult(false, -1, "等待 root 授权超时，请在 KernelSU 中允许本应用")
            }

            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            ShellResult(process.exitValue() == 0, process.exitValue(), output)
        } catch (t: Throwable) {
            ShellResult(false, -1, t.message ?: t.javaClass.simpleName)
        }
    }
}
