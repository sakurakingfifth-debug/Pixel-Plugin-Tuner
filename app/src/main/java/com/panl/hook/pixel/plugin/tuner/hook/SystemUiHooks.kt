package com.panl.hook.pixel.plugin.tuner.hook

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.KeyguardManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import com.panl.hook.pixel.plugin.tuner.data.ModuleLog
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.panl.hook.pixel.plugin.tuner.data.ACTION_HOOK_PING
import com.panl.hook.pixel.plugin.tuner.data.AodBrightnessSettings
import com.panl.hook.pixel.plugin.tuner.data.AodWallpaperBlurSettings
import com.panl.hook.pixel.plugin.tuner.data.BubbleLauncher
import com.panl.hook.pixel.plugin.tuner.data.BubbleBackGestureSettings
import com.panl.hook.pixel.plugin.tuner.data.FingerprintSettings
import com.panl.hook.pixel.plugin.tuner.data.FingerprintCustomStyle
import com.panl.hook.pixel.plugin.tuner.data.FingerprintStyleRenderer
import com.panl.hook.pixel.plugin.tuner.data.FingerprintStyleSettings
import com.panl.hook.pixel.plugin.tuner.data.SETTING_DUAL_SHADE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_DUAL_SHADE_HORIZONTAL_SWIPE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_DUAL_SHADE_SPLIT_GESTURE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_THREE_FINGER_SCREENSHOT
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_THREE_FINGER_SPLIT_SCREEN
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_FOUR_FINGER_BUBBLE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_FOUR_FINGER_PINCH_BUBBLE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_FOUR_FINGER_SPREAD_EXIT
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP
import com.panl.hook.pixel.plugin.tuner.data.SETTING_TRANSPARENT_SHADE_PANEL
import com.panl.hook.pixel.plugin.tuner.data.StatusBarIconSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * This Android 17 PixelOS/Nothing SystemUI keeps the Dual Shade view models but
 * removed the wiring when its feature flag was folded away:
 *
 * 1. ShadeModeInteractorImpl can only return Single or Split.
 * 2. SceneContainerConfig does not register the two Dual Shade overlays.
 * 3. ART-compiled isDualShade()/getShadeMode() call sites were folded to the
 *    single-shade result. Hooking getShadeMode alone therefore works for direct
 *    reflection calls but not for the live flow, gesture targets, overlay
 *    validation, or Compose overlay fold/unfold guards.
 *
 * The hooks below restore the overlay keys, replace the live shade-mode flow
 * with a mutable Dual/Single flow driven by Settings.Secure "dual_shade", route
 * left/right pulls to the matching native overlay, and bypass the stale folded
 * checks which otherwise reject or immediately close those overlays. When the
 * setting is off, the original single-shade path is used.
 */
internal const val ACTION_LOCK_SCREEN =
    "com.panl.hook.pixel.plugin.tuner.action.LOCK_SCREEN"

internal class SystemUiHooks(private val lpparam: XC_LoadPackage.LoadPackageParam) {
    private val classLoader = lpparam.classLoader
    private val stateAccess by lazy { ShadeStateAccess(classLoader) }

    /**
     * 双击桌面空白处锁屏：Launcher 进程没有 DEVICE_POWER 权限，改由已有
     * 权限的 SystemUI 进程执行 goToSleep。仅监听本模块专用 action。
     */
    private fun hookLockScreenReceiver() {
        try {
            val activityThreadClass = XposedHelpers.findClass(
                "android.app.ActivityThread",
                classLoader,
            )
            // DualShadeHook 在 handleLoadPackage 阶段调用 install 时 Application
            // 可能尚未创建，currentApplication() 为 null；投递到主线程延迟重试。
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var attempts = 0
            fun registerIfReady() {
                try {
                    val app = XposedHelpers.callStaticMethod(
                        activityThreadClass,
                        "currentApplication",
                    ) as? Context
                    if (app == null) {
                        if (attempts++ < 100) handler.postDelayed({ registerIfReady() }, 200L)
                        return
                    }
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent?) {
                            if (intent?.action != ACTION_LOCK_SCREEN) return
                            try {
                                val pm = context.getSystemService(Context.POWER_SERVICE)
                                    as? android.os.PowerManager ?: return
                                val uptime = SystemClock.uptimeMillis()
                                var last: Throwable? = null
                                for (args in arrayOf(
                                    arrayOf<Any>(uptime),
                                    arrayOf<Any>(uptime, 0),
                                    arrayOf<Any>(uptime, 0, 0),
                                )) {
                                    try {
                                        XposedHelpers.callMethod(pm, "goToSleep", *args)
                                        last = null
                                        break
                                    } catch (t: Throwable) {
                                        last = t
                                    }
                                }
                                if (last != null) {
                                    XposedBridge.log("[DualQuickPanel] lock screen failed: ${last.message}")
                                }
                            } catch (t: Throwable) {
                                XposedBridge.log("[DualQuickPanel] lock screen receiver failed: ${t.message}")
                            }
                        }
                    }
                    app.registerReceiver(
                        receiver,
                        IntentFilter(ACTION_LOCK_SCREEN),
                        Context.RECEIVER_EXPORTED,
                    )
                    XposedBridge.log("[DualQuickPanel] lock screen receiver registered")
                } catch (t: Throwable) {
                    XposedBridge.log("[DualQuickPanel] lock screen receiver install failed: ${t.message}")
                }
            }
            handler.postDelayed({ registerIfReady() }, 500L)
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] lock screen receiver install failed: ${t.message}")
        }
    }

    /**
     * Native lockscreen tap handling already knows how to distinguish blank
     * wallpaper taps from lockscreen controls. Its built-in double-tap sleep
     * branch is gated by a hidden setting and can stay disabled after the
     * feature was folded away on some builds. Intercept the callback itself
     * while our Gesture-page setting is on, then use the same PowerManager
     * sleep path as the stock implementation.
     */
    private fun sleepFromLockscreenDoubleTap(source: String): Boolean {
        return try {
            val context = appContextRef ?: resolveSystemUiContext() ?: return false
            val enabled = Settings.System.getInt(
                context.contentResolver,
                SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP,
                0,
            ) == 1
            if (!enabled) return false
            val keyguard = context.getSystemService(
                Context.KEYGUARD_SERVICE,
            ) as? KeyguardManager ?: return false
            if (!keyguard.isKeyguardLocked) return false
            val powerManager = context.getSystemService(
                Context.POWER_SERVICE,
            ) as? android.os.PowerManager ?: return false
            if (!powerManager.isInteractive) return false
            val now = SystemClock.uptimeMillis()
            if (now - lastLockscreenGestureSleepAt < 800L) return true
            var lastError: Throwable? = null
            for (args in arrayOf(
                arrayOf<Any>(now, 17, 0),
                arrayOf<Any>(now, 17),
                arrayOf<Any>(now),
            )) {
                try {
                    XposedHelpers.callMethod(powerManager, "goToSleep", *args)
                    lastError = null
                    break
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            if (lastError != null) {
                XposedBridge.log(
                    "[DualQuickPanel] lockscreen double-tap sleep failed: " +
                        lastError.stackTraceToString(),
                )
                return false
            }
            lastLockscreenGestureSleepAt = now
            XposedBridge.log("[DualQuickPanel] lockscreen double-tap sleep via $source")
            true
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] lockscreen double-tap handler failed: " +
                    t.stackTraceToString(),
            )
            false
        }
    }

    private fun hookLockscreenDoubleTapSleep() {
        fun sleepIfEnabled(source: String): Boolean = sleepFromLockscreenDoubleTap(source)

        try {
            val interactorClass = XposedHelpers.findClass(
                "com.android.systemui.keyguard.domain.interactor.KeyguardTouchHandlingInteractor",
                classLoader,
            )
            val hooks = XposedBridge.hookAllMethods(
                interactorClass,
                "onDoubleTap",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (sleepIfEnabled("native callback")) param.result = null
                    }
                },
            )
            XposedBridge.log(
                "[DualQuickPanel] lockscreen double-tap callback hook installed methods=${hooks.size}",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] lockscreen double-tap callback hook unavailable: " +
                    t.stackTraceToString(),
            )
        }

        // The Compose tap detector applies falsing heuristics and only covers
        // the part of the lockscreen that wins pointer hit-testing. The window
        // root sees physical touches across the whole lockscreen, so mirror the
        // home-screen detector here for the wallpaper area between the status
        // bar / notifications and the bottom shortcuts.
        try {
            val rootClass = XposedHelpers.findClass(
                "com.android.systemui.scene.ui.view.SceneWindowRootView",
                classLoader,
            )
            var firstUpAt = 0L
            var firstUpX = 0f
            var firstUpY = 0f
            var downX = 0f
            var downY = 0f
            var moved = true
            var multiTouch = false
            var loggedTouchError = false
            val touchHooks = XposedBridge.hookAllMethods(
                rootClass,
                "dispatchTouchEvent",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val event = param.args.firstOrNull() as? MotionEvent ?: return
                            val view = param.thisObject as? View ?: return
                            val context = appContextRef ?: resolveSystemUiContext() ?: return
                            val enabled = Settings.System.getInt(
                                context.contentResolver,
                                SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP,
                                0,
                            ) == 1
                            if (!enabled) {
                                firstUpAt = 0L
                                moved = true
                                return
                            }
                            val slop = android.view.ViewConfiguration.get(
                                context,
                            ).scaledTouchSlop.toFloat()
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = event.x
                                    downY = event.y
                                    moved = false
                                    multiTouch = false
                                }
                                MotionEvent.ACTION_POINTER_DOWN -> {
                                    moved = true
                                    multiTouch = true
                                    firstUpAt = 0L
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (!moved) {
                                        val dx = event.x - downX
                                        val dy = event.y - downY
                                        if (dx * dx + dy * dy > slop * slop) moved = true
                                    }
                                }
                                MotionEvent.ACTION_UP -> {
                                    val upX = event.x
                                    val upY = event.y
                                    val height = view.height
                                    val inWallpaperArea = height > 0 &&
                                        upY >= height * 0.34f && upY <= height * 0.84f
                                    if (!moved && !multiTouch && event.pointerCount == 1 &&
                                        inWallpaperArea
                                    ) {
                                        val now = SystemClock.uptimeMillis()
                                        val withinTime = firstUpAt != 0L &&
                                            now - firstUpAt <= 420L
                                        val dx = upX - firstUpX
                                        val dy = upY - firstUpY
                                        val withinSlop = dx * dx + dy * dy <= slop * slop
                                        if (withinTime && withinSlop) {
                                            firstUpAt = 0L
                                            sleepIfEnabled("lockscreen window")
                                        } else {
                                            firstUpAt = now
                                            firstUpX = upX
                                            firstUpY = upY
                                        }
                                    } else {
                                        firstUpAt = 0L
                                    }
                                }
                                MotionEvent.ACTION_CANCEL -> firstUpAt = 0L
                            }
                        } catch (t: Throwable) {
                            if (!loggedTouchError) {
                                loggedTouchError = true
                                XposedBridge.log(
                                    "[DualQuickPanel] lockscreen double-tap touch failed: " +
                                        t.stackTraceToString(),
                                )
                            }
                        }
                    }
                },
            )
            XposedBridge.log(
                "[DualQuickPanel] lockscreen double-tap window hook installed methods=${touchHooks.size}",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] lockscreen double-tap window hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
    }

    /**
     * Global gesture-monitor tap detector used for the lockscreen-only
     * double-tap-to-sleep setting. It observes the wallpaper area between the
     * notification stack and the bottom lockscreen shortcuts, leaving controls
     * such as notifications, camera, flashlight and fingerprint untouched.
     */
    private fun handleLockscreenDoubleTapSleepInput(event: MotionEvent) {
        try {
            val action = event.actionMasked
            val context = appContextRef ?: resolveSystemUiContext() ?: return
            val enabled = Settings.System.getInt(
                context.contentResolver,
                SETTING_GESTURE_DOUBLE_TAP_LOCK_SCREEN_SLEEP,
                0,
            ) == 1
            val keyguard = context.getSystemService(
                Context.KEYGUARD_SERVICE,
            ) as? KeyguardManager
            val powerManager = context.getSystemService(
                Context.POWER_SERVICE,
            ) as? android.os.PowerManager
            if (!enabled || keyguard?.isKeyguardLocked != true ||
                powerManager?.isInteractive != true
            ) {
                lockscreenTapFirstUpAt = 0L
                lockscreenTapMoved = true
                return
            }
            val slop = android.view.ViewConfiguration.get(
                context,
            ).scaledTouchSlop.toFloat()
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    lockscreenTapDownX = event.rawX
                    lockscreenTapDownY = event.rawY
                    lockscreenTapMoved = false
                    lockscreenTapMultiTouch = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    lockscreenTapMoved = true
                    lockscreenTapMultiTouch = true
                    lockscreenTapFirstUpAt = 0L
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!lockscreenTapMoved) {
                        val dx = event.rawX - lockscreenTapDownX
                        val dy = event.rawY - lockscreenTapDownY
                        if (dx * dx + dy * dy > slop * slop) {
                            lockscreenTapMoved = true
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val upX = event.rawX
                    val upY = event.rawY
                    val height = context.resources.displayMetrics.heightPixels
                    val inWallpaperArea = height > 0 &&
                        upY >= height * 0.34f && upY <= height * 0.84f
                    if (!lockscreenTapMoved && !lockscreenTapMultiTouch &&
                        event.pointerCount == 1 && inWallpaperArea
                    ) {
                        val now = SystemClock.uptimeMillis()
                        val withinTime = lockscreenTapFirstUpAt != 0L &&
                            now - lockscreenTapFirstUpAt <= 420L
                        val dx = upX - lockscreenTapFirstUpX
                        val dy = upY - lockscreenTapFirstUpY
                        val withinSlop = dx * dx + dy * dy <= slop * slop
                        if (withinTime && withinSlop) {
                            lockscreenTapFirstUpAt = 0L
                            sleepFromLockscreenDoubleTap("input monitor")
                        } else {
                            lockscreenTapFirstUpAt = now
                            lockscreenTapFirstUpX = upX
                            lockscreenTapFirstUpY = upY
                        }
                    } else {
                        lockscreenTapFirstUpAt = 0L
                    }
                }
                MotionEvent.ACTION_CANCEL -> lockscreenTapFirstUpAt = 0L
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] lockscreen gesture monitor tap failed: ${t.message}",
            )
        }
    }

    @Volatile
    private var configHookInstalled = false

    @Volatile
    private var customShadeModeFlow: Any? = null

    private var shadeModeSettingObserver: ContentObserver? = null

    fun install() {
        ModuleLog.hook("SystemUiHooks", "install() 开始，pid=${android.os.Process.myPid()}")
        hookLockScreenReceiver()
        hookLockscreenDoubleTapSleep()
        stateAccess // Resolve all reflection fields before exposing any hook.
        try {
            hookShadeInteractorCapture()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade interactor capture unavailable: ${t.stackTraceToString()}",
            )
        }
        hookShadeMode()
        hookDualShadeOverlayFoldGuard()
        RecentsRotationLock.installSystemUi(classLoader) { resolveSystemUiContext() }
        try {
            hookStatusBarSplitGesture()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] status bar split gesture hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookLauncherShadeSwipe()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] launcher shade swipe hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookShadeHorizontalSwipe()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade horizontal swipe hook unavailable: ${t.stackTraceToString()}",
            )
        }
        hookContainerConfig()
        try {
            hookLegacyVpnStatusIcon()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] legacy VPN status icon hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookMobileRoamingIcon()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] roaming icon hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookMobileRoamingState()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] roaming icon state hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookAodBrightnessBoost()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] AOD brightness hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookAodDimmingScrims()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] AOD dimming scrim hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookAodDisplayState()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] AOD display state hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookAodWallpaperBlur()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] AOD wallpaper blur hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookFingerprintBackgroundProtection()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] fingerprint background hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookFingerprintCustomIcon()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] custom fingerprint icon hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookBubbleController()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble controller hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookSplitScreenController()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] split screen controller hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            hookBubbleBackGesture()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble back gesture hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookSystemStatusIconBlocklist()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] system status icon blocklist hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookShadePanelBackground()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade panel background hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            hookNotificationScrimBackground()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] notification scrim background hook unavailable: ${t.stackTraceToString()}",
            )
        }
        hookShadeContrast()
        hookPingReceiver()
        ensureGestureMonitorReady()
        XposedBridge.log(
            "[DualQuickPanel] SystemUI hooks installed " +
                "(shadeMode=${stateAccess.isDualNow()})",
        )
        ModuleLog.hook("SystemUiHooks", "install() 完成：SystemUI hooks 已注入（shadeMode=${stateAccess.isDualNow()}）")
    }

    private fun hookShadeMode() {
        val implClass = stateAccess.implClass
        try {
            val flowKtClass = XposedHelpers.findClass(
                "kotlinx.coroutines.flow.StateFlowKt",
                classLoader,
            )
            val initialDual = isDualShadeSettingOn()
            XposedBridge.hookAllConstructors(
                implClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val mutable = XposedHelpers.callStaticMethod(
                                flowKtClass,
                                "MutableStateFlow",
                                stateAccess.preferredMode(isDualShadeSettingOn()),
                            )
                            XposedHelpers.setObjectField(param.thisObject, "shadeModeFlow", mutable)
                            customShadeModeFlow = mutable
                            XposedBridge.log(
                                "[DualQuickPanel] shadeModeFlow rebuilt mutable=true " +
                                    "dual=${isDualShadeSettingOn()}",
                            )
                            registerShadeModeSettingObserver()
                            Handler(Looper.getMainLooper()).postDelayed(
                                { refreshCustomShadeModeFlow() },
                                500L,
                            )
                        } catch (t: Throwable) {
                            XposedBridge.log(
                                "[DualQuickPanel] shadeModeFlow override failed: " +
                                    t.stackTraceToString(),
                            )
                        }
                    }
                },
            )
            XposedBridge.log(
                "[DualQuickPanel] shade mode flow override installed initialDual=$initialDual",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade mode flow override unavailable: ${t.stackTraceToString()}",
            )
        }
        val modeCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val lastMode = java.util.concurrent.atomic.AtomicReference("")
        XposedHelpers.findAndHookMethod(
            implClass,
            "getShadeMode",
            object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: XC_MethodHook.MethodHookParam): Any? {
                    val calls = modeCalls.incrementAndGet()
                    if (calls <= 3) {
                        XposedBridge.log(
                            "[DualQuickPanel] getShadeMode entered call=$calls " +
                                "configHook=$configHookInstalled",
                        )
                    }
                    try {
                        val mode = stateAccess.shadeMode(param.thisObject, configHookInstalled)
                        val name = mode.javaClass.simpleName
                        val previous = lastMode.getAndSet(name)
                        if (calls <= 6 || previous != name) {
                            XposedBridge.log(
                                "[DualQuickPanel] shade mode -> $name " +
                                    "(call=$calls configHook=$configHookInstalled)",
                            )
                        }
                        return mode
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] getShadeMode replacement failed: " +
                                t.stackTraceToString(),
                        )
                        throw t
                    }
                }
            },
        )
        XposedHelpers.findAndHookMethod(
            implClass,
            "isFullWidthShade",
            object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: XC_MethodHook.MethodHookParam): Any {
                    return stateAccess.isFullWidth(param.thisObject, configHookInstalled)
                }
            },
        )
        val modeInterface = XposedHelpers.findClass(
            "com.android.systemui.shade.domain.interactor.ShadeModeInteractor",
            classLoader,
        )
        val dualCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val lastDual = java.util.concurrent.atomic.AtomicReference("")
        val dualHooks = XposedBridge.hookAllMethods(
            modeInterface,
            "isDualShade",
            object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: XC_MethodHook.MethodHookParam): Any {
                    val calls = dualCalls.incrementAndGet()
                    return try {
                        val mode = stateAccess.shadeMode(param.thisObject, configHookInstalled)
                        val dual = mode.javaClass.simpleName == "Dual"
                        val previous = lastDual.getAndSet(dual.toString())
                        if (calls <= 6 || previous != dual.toString()) {
                            XposedBridge.log(
                                "[DualQuickPanel] isDualShade -> $dual " +
                                    "(call=$calls receiver=${param.thisObject?.javaClass?.simpleName} " +
                                    "configHook=$configHookInstalled)",
                            )
                        }
                        dual
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] isDualShade replacement failed: " +
                                t.stackTraceToString(),
                        )
                        false
                    }
                }
            },
        )
        XposedBridge.log(
            "[DualQuickPanel] isDualShade direct hooks=${dualHooks.size} " +
                "methods=${modeInterface.declaredMethods.map { it.name + it.parameterCount }}",
        )
        try {
            val shadeInteractor = XposedHelpers.findClass(
                "com.android.systemui.shade.domain.interactor.ShadeInteractorSceneContainerImpl",
                classLoader,
            )
            val overlaysClass = XposedHelpers.findClass(
                "com.android.systemui.scene.shared.model.Overlays",
                classLoader,
            )
            val notificationsOverlay = XposedHelpers.getStaticObjectField(
                overlaysClass,
                "NotificationsShade",
            )
            val quickSettingsOverlay = XposedHelpers.getStaticObjectField(
                overlaysClass,
                "QuickSettingsShade",
            )
            val bouncerOverlay = XposedHelpers.getStaticObjectField(overlaysClass, "Bouncer")
            val transitionKeysClass = XposedHelpers.findClass(
                "com.android.systemui.scene.shared.model.TransitionKeys",
                classLoader,
            )
            val instantTransition = XposedHelpers.getStaticObjectField(
                transitionKeysClass,
                "Instant",
            )
            try {
                val legacySceneInteractor = XposedHelpers.findClass(
                    "com.android.systemui.scene.domain.interactor.LegacySceneInteractorImpl",
                    classLoader,
                )
                val validationHooks = XposedBridge.hookAllMethods(
                    legacySceneInteractor,
                    "validateOverlayChange\$default",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(
                            param: XC_MethodHook.MethodHookParam,
                        ) {
                            val newOverlay = param.args.getOrNull(2)
                            val isDualOverlay =
                                newOverlay === notificationsOverlay ||
                                    newOverlay === quickSettingsOverlay
                            if (isDualOverlay) {
                                // isDualShade() is inlined to false in this ROM's
                                // compiled validation, which otherwise throws
                                // "Can't show overlay ... when dual shade is off!".
                                // Our dualShadeFlow emits Dual, so the native scene
                                // reactions are allowed to show these overlays.
                                // Do not condition this on the current setting: if
                                // the user disables dual shade while a native scene
                                // reaction is in flight, throwing here crashes
                                // SystemUI. The fold guard below still restores the
                                // single scene when the setting is off.
                                param.result = true
                            }
                        }
                    },
                )
                XposedBridge.log(
                    "[DualQuickPanel] dual overlay validation bypass hooks=" +
                        validationHooks.size,
                )
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] overlay validation bypass failed: " +
                        t.stackTraceToString(),
                )
            }
            val fallbackLogs = java.util.concurrent.atomic.AtomicInteger(0)
            for (name in listOf(
                "expandNotificationsShade",
                "expandQuickSettingsShade",
                "collapseNotificationsShade",
                "collapseQuickSettingsShade",
            )) {
                val calls = java.util.concurrent.atomic.AtomicInteger(0)
                XposedBridge.hookAllMethods(
                    shadeInteractor,
                    name,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            val n = calls.incrementAndGet()
                            if (n <= 2) {
                                XposedBridge.log(
                                    "[DualQuickPanel] shade interactor $name entered " +
                                        "(call=$n args=${param.args.map { it?.javaClass?.simpleName }})",
                                )
                            }
                            try {
                                val expand = name.startsWith("expand")
                                val quickSettings = name.contains("QuickSettings")
                                val target = if (quickSettings) {
                                    quickSettingsOverlay
                                } else {
                                    notificationsOverlay
                                }
                                val other = if (quickSettings) {
                                    notificationsOverlay
                                } else {
                                    quickSettingsOverlay
                                }
                                val interactor = param.thisObject
                                val sceneInteractor = XposedHelpers.getObjectField(
                                    interactor,
                                    "sceneInteractor",
                                )
                                val transitionState = XposedHelpers.callMethod(
                                    sceneInteractor,
                                    "getTransitionState",
                                )
                                val currentOverlays = XposedHelpers.callMethod(
                                    transitionState,
                                    "getCurrentOverlays",
                                ) as? Collection<*>
                                val reason = param.args.getOrNull(0) as? String
                                    ?: "DualQuickPanel"
                                val transitionKey = param.args.getOrNull(1)
                                val context = appContextRef
                                val dualEnabled = context != null && try {
                                    Settings.Secure.getInt(
                                        context.contentResolver,
                                        SETTING_DUAL_SHADE,
                                        0,
                                    ) == 1
                                } catch (_: Throwable) {
                                    false
                                }
                                val targetShown = currentOverlays?.contains(target) == true
                                if (expand && dualEnabled) {
                                    // The ROM's isDualShade() checks are inlined to false
                                    // in ART-compiled code, so the stock dual branch in
                                    // this method can never run. Drive the same overlay
                                    // transition directly.
                                    if (currentOverlays?.contains(bouncerOverlay) == true) {
                                        param.result = null
                                        return
                                    }
                                    if (currentOverlays?.contains(other) == true) {
                                        XposedHelpers.callMethod(
                                            sceneInteractor,
                                            "hideOverlay",
                                            other,
                                            reason,
                                            transitionKey,
                                        )
                                    }
                                    val repository = XposedHelpers.getObjectField(
                                        sceneInteractor,
                                        "repository",
                                    )
                                    XposedHelpers.callMethod(
                                        repository,
                                        "showOverlay",
                                        target,
                                        transitionKey,
                                    )
                                    param.result = null
                                    if (fallbackLogs.incrementAndGet() <= 20) {
                                        XposedBridge.log(
                                            "[DualQuickPanel] dual overlay shown via $name " +
                                                "target=$target key=$transitionKey",
                                        )
                                    }
                                } else if (!expand && targetShown) {
                                    // Even after the user turns the setting off while
                                    // a dual overlay is open, it must still be closable.
                                    if (transitionKey != null &&
                                        transitionKey == instantTransition
                                    ) {
                                        XposedHelpers.callMethod(
                                            sceneInteractor,
                                            "instantlyHideOverlay",
                                            target,
                                            reason,
                                        )
                                    } else {
                                        XposedHelpers.callMethod(
                                            sceneInteractor,
                                            "hideOverlay",
                                            target,
                                            reason,
                                            transitionKey,
                                        )
                                    }
                                    param.result = null
                                    if (fallbackLogs.incrementAndGet() <= 20) {
                                        XposedBridge.log(
                                            "[DualQuickPanel] dual overlay hidden via $name " +
                                                "target=$target key=$transitionKey",
                                        )
                                    }
                                }
                            } catch (t: Throwable) {
                                if (fallbackLogs.incrementAndGet() <= 20) {
                                    XposedBridge.log(
                                        "[DualQuickPanel] dual overlay transition via $name " +
                                            "failed: ${t.stackTraceToString()}",
                                    )
                                }
                            }
                        }
                    },
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade interactor diagnostic failed: ${t.message}",
            )
        }
    }

    /**
     * The AOSP overlay content uses isDualShade() as a DisposableEffect key to
     * recover from folding a foldable while an overlay is open. This ROM inlined
     * that tiny interface method as false when it removed dual-shade mode, so
     * every newly shown overlay immediately snaps back to the single shade.
     * Together with the native scene -> overlay handoff that creates a rapid
     * QS <-> overlay loop. When our dual mode is enabled, leave the disposal
     * effect as a no-op instead of letting it fold the overlay back.
     */
    private fun hookDualShadeOverlayFoldGuard() {
        val disposableResultClass = XposedHelpers.findClass(
            "androidx.compose.runtime.DisposableEffectResult",
            classLoader,
        )
        val noopDisposable = java.lang.reflect.Proxy.newProxyInstance(
            disposableResultClass.classLoader,
            arrayOf(disposableResultClass),
            java.lang.reflect.InvocationHandler { proxy, method, args ->
                when (method.name) {
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "DualQuickPanelNoopDisposableEffectResult"
                    else -> null
                }
            },
        )
        val targets = arrayOf(
            arrayOf(
                "com.android.systemui.qs.ui.composable.QuickSettingsShadeOverlay\$\$ExternalSyntheticLambda7",
                "QS",
            ),
            arrayOf(
                "com.android.systemui.notifications.ui.composable.NotificationsShadeOverlay\$\$ExternalSyntheticLambda2",
                "Notifications",
            ),
        )
        for ((lambdaName, label) in targets) {
            try {
                val lambdaClass = XposedHelpers.findClass(lambdaName, classLoader)
                val logged = AtomicBoolean(false)
                val hooks = XposedBridge.hookAllMethods(
                    lambdaClass,
                    "invoke",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                if (!isDualShadeSettingOn()) return
                                val id = XposedHelpers.getObjectField(
                                    param.thisObject,
                                    "\$r8\$classId",
                                ) as? Byte ?: return
                                if (id.toInt() != 1) return
                                param.result = noopDisposable
                                if (logged.compareAndSet(false, true)) {
                                    XposedBridge.log(
                                        "[DualQuickPanel] $label overlay fold guard bypassed",
                                    )
                                }
                            } catch (t: Throwable) {
                                if (logged.compareAndSet(false, true)) {
                                    XposedBridge.log(
                                        "[DualQuickPanel] $label overlay fold guard failed: " +
                                            t.stackTraceToString(),
                                    )
                                }
                            }
                        }
                    },
                )
                XposedBridge.log(
                    "[DualQuickPanel] $label overlay fold guard hooks=${hooks.size}",
                )
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] $label overlay fold guard unavailable: " +
                        t.stackTraceToString(),
                )
            }
        }
    }

    private fun isDualShadeSettingOn(): Boolean {
        val context = appContextRef ?: resolveSystemUiContext() ?: return false
        return try {
            Settings.Secure.getInt(context.contentResolver, SETTING_DUAL_SHADE, 0) == 1
        } catch (_: Throwable) {
            false
        }
    }

    private fun registerShadeModeSettingObserver() {
        if (shadeModeSettingObserver != null) return
        val context = appContextRef ?: resolveSystemUiContext() ?: return
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    refreshCustomShadeModeFlow()
                }
            }
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(SETTING_DUAL_SHADE),
                false,
                observer,
            )
            shadeModeSettingObserver = observer
            XposedBridge.log("[DualQuickPanel] shadeModeFlow setting observer registered")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shadeModeFlow observer failed: ${t.message}",
            )
        }
    }

    private fun refreshCustomShadeModeFlow() {
        val flow = customShadeModeFlow ?: return
        val dual = isDualShadeSettingOn()
        try {
            val mode = stateAccess.preferredMode(dual)
            XposedHelpers.callMethod(flow, "setValue", mode)
            XposedBridge.log(
                "[DualQuickPanel] shadeModeFlow -> ${mode.javaClass.simpleName} dualSetting=$dual",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shadeModeFlow refresh failed: ${t.stackTraceToString()}",
            )
        }
    }

    /**
     * Optional dual-shade gesture routing: the stock system splits the
     * status bar at 75%, so only the rightmost quarter opens Quick Settings.
     * When the option in Control Center is enabled, split at 50% instead:
     * the left half opens notifications and the right half opens Quick
     * Settings.
     */
    /** Android17 QPR2 上 Application.onCreate 捕获可能晚于早期手势 hook，按需回退取当前 Application。 */
    private fun resolveSystemUiContext(): Context? {
        appContextRef?.let { return it }
        return try {
            val at = XposedHelpers.findClass("android.app.ActivityThread", classLoader)
            val app = XposedHelpers.callStaticMethod(at, "currentApplication") as? android.app.Application
            app?.applicationContext?.also {
                appContextRef = it
                ModuleLog.hook("SystemUI", "Context 回退成功：ActivityThread.currentApplication()")
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hookStatusBarSplitGesture() {
        val interactorClass = XposedHelpers.findClass(
            "com.android.systemui.shade.display.domain.interactor.ShadeExpansionTargetDisplayInteractor",
            classLoader,
        )
        val hooks = XposedBridge.hookAllMethods(
            interactorClass,
            "setExpansionIntentFromStatusBarEvent",
            object : XC_MethodHook() {
                private var loggedInactive: Long = 0L
                private fun logInactive(reason: String) {
                    val now = SystemClock.uptimeMillis()
                    if (now - loggedInactive > 1200L) {
                        loggedInactive = now
                        ModuleLog.info("分区下拉", reason)
                    }
                }

                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (param.args.size < 5) {
                            logInactive("失败：方法参数数量=${param.args.size}（预期至少 5），hook 可能不兼容")
                            return
                        }
                        val app = resolveSystemUiContext()
                        if (app == null) {
                            logInactive("失败：SystemUI Context 为空")
                            return
                        }
                        val splitGesture =
                            Settings.Secure.getInt(
                                app.contentResolver,
                                SETTING_DUAL_SHADE_SPLIT_GESTURE,
                                0,
                            ) == 1 ||
                            Settings.Secure.getInt(
                                app.contentResolver,
                                SETTING_DUAL_SHADE,
                                0,
                            ) == 1
                        if (!splitGesture) {
                            logInactive("未生效：左右分区下拉设置未开启")
                            return
                        }
                        val width = param.args[2] as? Int ?: return
                        if (width <= 0) return
                        param.args[0] as? Float ?: return
                        val orig1 = param.args[1]
                        val orig3 = param.args[3]
                        val orig4 = param.args[4]
                        param.args[3] = 0.5f
                        param.args[4] = false
                        logInactive("orig1=$orig1 orig3=$orig3 orig4=$orig4; " + "已拦截状态栏下拉：分界阈值改为 0.5，x=${param.args[0]} width=$width")
                    } catch (t: Throwable) {
                        ModuleLog.info("分区下拉", "before 异常：${t.message}")
                        XposedBridge.log("[DualQuickPanel] status bar split gesture failed: ${t.message}")
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        if (param.args.size < 5) return
                        val app = resolveSystemUiContext() ?: return
                        val splitGesture =
                            Settings.Secure.getInt(
                                app.contentResolver,
                                SETTING_DUAL_SHADE_SPLIT_GESTURE,
                                0,
                            ) == 1 ||
                            Settings.Secure.getInt(
                                app.contentResolver,
                                SETTING_DUAL_SHADE,
                                0,
                            ) == 1
                        if (!splitGesture) return
                        val width = param.args[2] as? Int ?: return
                        val x = param.args[0] as? Float ?: return
                        if (width <= 0) return
                        val useQuickSettings = x / width >= 0.5f
                        val expandMethod = if (useQuickSettings) "expandQuickSettingsShade" else "expandNotificationsShade"
                        // SystemUI17: qsShadeElement 与 notificationElement 可能持有不同的
                        // shadeInteractor 实现；优先使用横滑已捕获并可用的 SceneContainer 实现，
                        // 失败时再回退到当前目标 element 的 interactor，避免右半区调用无效。
                        val candidates = ArrayList<Any>()
                        shadeInteractorRef?.let { candidates.add(it) }
                        val elementField = if (useQuickSettings) "qsShadeElement" else "notificationElement"
                        try {
                            val elementLazy = XposedHelpers.getObjectField(param.thisObject, elementField)
                            val element = XposedHelpers.callMethod(elementLazy, "get")
                            val fromElement = XposedHelpers.getObjectField(element, "shadeInteractor")
                            if (candidates.none { it === fromElement }) candidates.add(fromElement)
                        } catch (_: Throwable) {}
                        var expandedCount = 0
                        var lastError: Throwable? = null
                        var lastGood: Any? = null
                        for (candidate in candidates) {
                            try {
                                XposedHelpers.callMethod(candidate, expandMethod, "DualQuickPanel status bar split swipe", null)
                                expandedCount++
                                lastGood = candidate
                                shadeInteractorRef = candidate
                            } catch (t: Throwable) { lastError = t }
                        }
                        if (expandedCount == 0) throw lastError ?: IllegalStateException("no shade interactor")
                        // 原生完成阈值判定后可能把面板拉回默认目标；在短暂延迟后
                        // 再明确调用一次目标面板展开，确保右半区分区不被覆盖。
                        val targetInteractor = lastGood
                        if (useQuickSettings && targetInteractor != null) {
                            val handler = android.os.Handler(android.os.Looper.getMainLooper())
                            // 桌面/状态栏下拉可能持续数百毫秒；只 reassert 一次会被仍在
                            // 进行的原生通知中心手势覆盖。整个手势落定前多次确认目标面板。
                            for (delay in longArrayOf(120L, 280L, 480L, 720L, 980L, 1250L)) {
                                handler.postDelayed({
                                    try {
                                        if (isQuickSettingsExpanded(targetInteractor) == true) return@postDelayed
                                        XposedHelpers.callMethod(targetInteractor, expandMethod, "DualQuickPanel split reassert", null)
                                        XposedBridge.log("[DualQuickPanel] split QS reassert after ${delay}ms")
                                    } catch (_: Throwable) {}
                                }, delay)
                            }
                        }
                        val now = SystemClock.uptimeMillis()
                        if (now - lastShadeSplitLogAt >= 1000L) {
                            // expandedCount retained for Xposed diagnostic below
                            lastShadeSplitLogAt = now
                            XposedBridge.log("[DualQuickPanel] split interactors invoked=$expandedCount")
                            XposedBridge.log("[DualQuickPanel] status bar split swipe -> " +
                                (if (useQuickSettings) "Control Center" else "notifications") +
                                " x=$x width=$width")
                            ModuleLog.info("分区下拉", "执行展开：${if (useQuickSettings) "控制中心" else "通知中心"} x=$x width=$width")
                        }
                    } catch (t: Throwable) {
                        ModuleLog.info("分区下拉", "展开异常：${t.message}")
                        XposedBridge.log("[DualQuickPanel] status bar split expand failed: " + t.stackTraceToString())
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] status bar split gesture hook installed methods=${hooks.size}")
        ModuleLog.hook("分区下拉", "hook 安装：setExpansionIntentFromStatusBarEvent 命中 ${hooks.size} 个方法")
    }

    /**
     * The launcher forwards non-status-bar home-screen pull-down gestures
     * through LauncherProxyService. They normally expand notifications no
     * matter where they start. Apply the same left/right half split to them:
     * left half opens notifications and right half opens Quick Settings.
     */
    private fun hookLauncherShadeSwipe() {
        val lambdaClass = try {
            XposedHelpers.findClass(
                "com.android.systemui.LauncherProxyService\$1\$\$ExternalSyntheticLambda17",
                classLoader,
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] launcher split swipe hook unavailable: ${t.stackTraceToString()}",
            )
            return
        }
        var downX = Float.NaN
        var width = 0
        val hooks = XposedBridge.hookAllMethods(
            lambdaClass,
            "run",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        // classId 0 is the touch gesture relay (1 is the trackpad relay).
                        val classId = XposedHelpers.getObjectField(
                            param.thisObject,
                            "\$r8\$classId",
                        ) as? Byte ?: return
                        if (classId.toInt() != 0) return
                        val event = XposedHelpers.getObjectField(
                            param.thisObject,
                            "f\$1",
                        ) as? MotionEvent ?: return
                        val action = event.actionMasked
                        if (action == MotionEvent.ACTION_DOWN) {
                            val app = resolveSystemUiContext() ?: return
                            val splitGesture = Settings.Secure.getInt(
                                app.contentResolver,
                                SETTING_DUAL_SHADE_SPLIT_GESTURE,
                                0,
                            ) == 1
                            downX = event.x
                            width = app.resources.displayMetrics.widthPixels
                            XposedBridge.log(
                                "[DualQuickPanel] launcher swipe DOWN x=$downX " +
                                    "width=$width splitGesture=$splitGesture",
                            )
                            return
                        }
                        if (action == MotionEvent.ACTION_CANCEL) {
                            downX = Float.NaN
                            return
                        }
                        if (action != MotionEvent.ACTION_UP) return
                        val sx = downX
                        val sw = width
                        downX = Float.NaN
                        if (sx.isNaN() || sw <= 0) return
                        val app = resolveSystemUiContext() ?: return
                        val splitGesture = Settings.Secure.getInt(
                            app.contentResolver,
                            SETTING_DUAL_SHADE_SPLIT_GESTURE,
                            0,
                        ) == 1
                        if (!splitGesture) return
                        val useQuickSettings = sx / sw >= 0.5f
                        val expandMethod = if (useQuickSettings) {
                            "expandQuickSettingsShade"
                        } else {
                            "expandNotificationsShade"
                        }
                        val proxy = XposedHelpers.getObjectField(param.thisObject, "f\$0")
                        val service = XposedHelpers.getObjectField(proxy, "this\$0")
                        val candidates = ArrayList<Any>()
                        shadeInteractorRef?.let { candidates.add(it) }
                        try {
                            val lazy = XposedHelpers.getObjectField(service, "mShadeInteractorLazy")
                            val fromService = XposedHelpers.callMethod(lazy, "get")
                            if (candidates.none { it === fromService }) candidates.add(fromService)
                        } catch (_: Throwable) {}
                        var ok = 0
                        var good: Any? = null
                        for (candidate in candidates) {
                            try {
                                XposedHelpers.callMethod(
                                    candidate,
                                    expandMethod,
                                    "DualQuickPanel home swipe",
                                    null,
                                )
                                ok++
                                good = candidate
                                shadeInteractorRef = candidate
                            } catch (t: Throwable) {
                                XposedBridge.log(
                                    "[DualQuickPanel] launcher expand candidate failed: ${t.message}",
                                )
                            }
                        }
                        XposedBridge.log(
                            "[DualQuickPanel] launcher swipe UP x=$sx width=$sw " +
                                "target=$expandMethod interactors=$ok",
                        )
                        if (good == null) return
                        // The stock LauncherProxyService always drags the notification
                        // shade first. Give that touch stream one frame to settle, then
                        // apply the right-half Quick Settings target if still needed.
                        Handler(Looper.getMainLooper()).postDelayed({
                            try {
                                val alreadyThere = if (useQuickSettings) {
                                    isQuickSettingsExpanded(good) == true
                                } else {
                                    isNotificationsExpanded(good) == true
                                }
                                if (alreadyThere) return@postDelayed
                                XposedHelpers.callMethod(
                                    good,
                                    expandMethod,
                                    "DualQuickPanel home reassert",
                                    null,
                                )
                                XposedBridge.log(
                                    "[DualQuickPanel] launcher target reassert +180ms " +
                                        "target=$expandMethod",
                                )
                            } catch (_: Throwable) {}
                        }, 180L)
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] launcher swipe handler failed: ${t.stackTraceToString()}",
                        )
                    }
                }
            },
        )
        XposedBridge.log(
            "[DualQuickPanel] launcher split swipe hook installed methods=${hooks.size}",
        )
    }

    private fun hookShadeInteractorCapture() {
        for (className in listOf(
            "com.android.systemui.shade.domain.interactor.ShadeInteractorSceneContainerImpl",
            "com.android.systemui.shade.domain.interactor.ShadeInteractorImpl",
        )) {
            try {
                val interactorClass = XposedHelpers.findClass(className, classLoader)
                XposedBridge.hookAllConstructors(
                    interactorClass,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val captured = param.thisObject
                            if (shadeInteractorRef == null ||
                                captured.javaClass.name.endsWith(
                                    "ShadeInteractorSceneContainerImpl",
                                )
                            ) {
                                shadeInteractorRef = captured
                            }
                            XposedBridge.log(
                                "[DualQuickPanel] shade interactor captured " +
                                    captured.javaClass.simpleName +
                                    " active=" +
                                    (shadeInteractorRef === captured),
                            )
                        }
                    },
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun flowBooleanValue(flow: Any?): Boolean? {
        if (flow == null) return null
        return try {
            XposedHelpers.callMethod(flow, "getValue") as? Boolean
        } catch (_: Throwable) {
            null
        }
    }

    private fun probeShadeBoolean(interactor: Any, candidates: List<String>): Pair<Boolean, String>? {
        for (name in candidates) {
            try {
                val value = XposedHelpers.callMethod(interactor, name)
                val result = when (value) {
                    is Boolean -> value
                    else -> flowBooleanValue(value)
                }
                if (result != null) return result to name
            } catch (_: Throwable) {}
            try {
                val value = XposedHelpers.getObjectField(interactor, name)
                val result = when (value) {
                    is Boolean -> value
                    else -> flowBooleanValue(value)
                }
                if (result != null) return result to name
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun isQuickSettingsExpanded(interactor: Any): Boolean? {
        // Android17 Preview / API37.2: properties may expose StateFlow,
        // plain Boolean getter, or renamed legacy aliases.
        return probeShadeBoolean(interactor, listOf(
            "isQsExpanded",
            "isQsExpandedFlow",
            "isQuickSettingsExpanded",
            "isQsVisibleAndAnyShadeExpanded",
            "legacyIsQsExpanded",
            "isQSExpanded",
        ))?.first
    }

    private fun isNotificationsExpanded(interactor: Any): Boolean? {
        return probeShadeBoolean(interactor, listOf(
            "isNotificationsExpanded",
            "isNotificationsExpandedFlow",
            "isNotificationShadeExpanded",
            "isShadeFullyExpanded",
            "isShadeExpanded",
        ))?.first
    }

    /**
     * Optional horizontal page switching inside an expanded dual shade:
     * left swipe in the notification center switches to Control Center;
     * right swipe in Control Center switches to notifications.
     */
    private fun hookShadeHorizontalSwipe() {
        val shadeWindowViewClass = XposedHelpers.findClass(
            "com.android.systemui.scene.ui.view.SceneWindowRootView",
            classLoader,
        )
        val callback = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (shadeSyntheticCancel) return
                try {
                    val event = param.args.firstOrNull() as? MotionEvent ?: return
                    val view = param.thisObject as? View ?: return
                    if (horizontalSwipeConsuming) {
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                            horizontalSwipeConsuming = false
                        } else {
                            param.setResult(true)
                            return
                        }
                    }
                    val triggered = handleShadeHorizontalSwipe(event, view)
                    if (triggered) {
                        horizontalSwipeConsuming = true
                        cancelSceneTouchGesture(view, event)
                        param.setResult(true)
                    }
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] shade horizontal swipe handling failed: ${t.message}",
                    )
                }
            }
        }
        val hooks = XposedBridge.hookAllMethods(
            shadeWindowViewClass,
            "dispatchTouchEvent",
            callback,
        )
        // Android17 QPR2 可能改为只覆写 onTouchEvent；两条入口共用同一份跟踪状态。
        val touchHooks = XposedBridge.hookAllMethods(
            shadeWindowViewClass,
            "onTouchEvent",
            callback,
        )
        XposedBridge.log(
            "[DualQuickPanel] shade horizontal swipe hook installed dispatch=${hooks.size} touch=${touchHooks.size}",
        )
        ModuleLog.hook("横滑切换", "hook 安装：dispatchTouchEvent=${hooks.size}，onTouchEvent=${touchHooks.size}")
    }

    private fun cancelSceneTouchGesture(view: View, event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        try {
            shadeSyntheticCancel = true
            view.dispatchTouchEvent(cancel)
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade swipe touch cancel failed: ${t.message}",
            )
        } finally {
            shadeSyntheticCancel = false
            cancel.recycle()
        }
    }

    private fun logSwipeReason(reason: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastShadeSwipeDiagAt > 1000L) {
            lastShadeSwipeDiagAt = now
            ModuleLog.info("横滑切换", reason)
        }
    }

    private var lastShadeSwipeDiagAt: Long = 0L

    private fun handleShadeHorizontalSwipe(event: MotionEvent, view: View): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            horizontalSwipeTracking = false
            horizontalSwipeTriggered = false
            if (shadeSlideAnimating) return false
            val app = resolveSystemUiContext() ?: return false
            val horizontalSwipe = Settings.Secure.getInt(
                app.contentResolver,
                SETTING_DUAL_SHADE_HORIZONTAL_SWIPE,
                0,
            ) == 1
            if (!horizontalSwipe) {
                logSwipeReason("未生效：左右滑动切换设置未开启")
                return false
            }
            val dualShade = Settings.Secure.getInt(
                app.contentResolver,
                SETTING_DUAL_SHADE,
                0,
            ) == 1
            if (!dualShade) {
                logSwipeReason("未生效：双面板总开关 dual_shade!=1")
                return false
            }
            val interactor = shadeInteractorRef
            if (interactor == null) {
                logSwipeReason("失败：ShadeInteractor 尚未捕获")
                return false
            }
            val qsExpanded = isQuickSettingsExpanded(interactor)
            val notificationsExpanded = isNotificationsExpanded(interactor)
            if (qsExpanded == null || notificationsExpanded == null) {
                logSwipeReason("失败：无法读取面板展开状态 qs=$qsExpanded notifications=$notificationsExpanded")
                return false
            }
            if (qsExpanded == notificationsExpanded) {
                logSwipeReason("未触发：当前没有单一展开的面板 qs=$qsExpanded notifications=$notificationsExpanded")
                return false
            }
            logSwipeReason("已进入横滑跟踪：${if (qsExpanded) "控制中心" else "通知中心"}")
            horizontalSwipeTracking = true
            horizontalSwipePageQs = qsExpanded
            horizontalSwipeStartX = event.x
            horizontalSwipeStartY = event.y
            return false
        }
        if (!horizontalSwipeTracking) return false
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            horizontalSwipeTracking = false
            horizontalSwipeTriggered = false
            return false
        }
        if (action != MotionEvent.ACTION_MOVE || horizontalSwipeTriggered) return false
        val width = view.width
        if (width <= 0) return false
        // The brightness slider lives at the top of the Quick Settings page.
        // Leave its horizontal drags alone instead of switching the page.
        if (horizontalSwipePageQs && horizontalSwipeStartY < view.height * 0.36f) return false
        val dx = event.x - horizontalSwipeStartX
        val dy = event.y - horizontalSwipeStartY
        val absDx = kotlin.math.abs(dx)
        if (absDx < width * 0.10f || absDx < kotlin.math.abs(dy) * 1.5f) return false
        val toQuickSettings = !horizontalSwipePageQs && dx < 0f
        val toNotifications = horizontalSwipePageQs && dx > 0f
        if (!toQuickSettings && !toNotifications) return false
        val interactor = shadeInteractorRef ?: return false
        horizontalSwipeTriggered = true
        val method = if (toQuickSettings) {
            "expandQuickSettingsShade"
        } else {
            "expandNotificationsShade"
        }
        animateShadePageSwitch(view, interactor, method, toQuickSettings)
        XposedBridge.log(
            "[DualQuickPanel] shade horizontal swipe -> " +
                (if (toQuickSettings) "Control Center" else "notifications") +
                " dx=$dx",
        )
        ModuleLog.info("横滑切换", "已触发：切换到${if (toQuickSettings) "控制中心" else "通知中心"} dx=$dx")
        return true
    }

    private fun animateShadePageSwitch(
        view: View,
        interactor: Any,
        expandMethod: String,
        toQuickSettings: Boolean,
    ) {
        if (shadeSlideAnimating) return
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) return
        shadeSlideAnimating = true
        val bitmap = try {
            android.graphics.Bitmap.createBitmap(
                width,
                height,
                android.graphics.Bitmap.Config.ARGB_8888,
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade snapshot bitmap failed: ${t.stackTraceToString()}",
            )
            null
        }
        if (bitmap == null) {
            finishShadeSwitchWithoutAnimation(interactor, expandMethod, toQuickSettings)
            shadeSlideAnimating = false
            return
        }
        val request = try {
            android.view.PixelCopy.Request.Builder.ofWindow(view)
                .setDestinationBitmap(bitmap)
                .build()
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade snapshot request failed: ${t.stackTraceToString()}",
            )
            null
        }
        if (request == null) {
            bitmap.recycle()
            finishShadeSwitchWithoutAnimation(interactor, expandMethod, toQuickSettings)
            shadeSlideAnimating = false
            return
        }
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var settled = false
        val timeout = Runnable {
            if (!settled) {
                settled = true
                bitmap.recycle()
                XposedBridge.log("[DualQuickPanel] shade snapshot timed out")
                finishShadeSwitchWithoutAnimation(interactor, expandMethod, toQuickSettings)
                shadeSlideAnimating = false
            }
        }
        mainHandler.postDelayed(timeout, 400L)
        val executor = java.util.concurrent.Executor { command -> mainHandler.post(command) }
        val consumer = object : java.util.function.Consumer<android.view.PixelCopy.Result> {
            override fun accept(result: android.view.PixelCopy.Result) {
                if (settled) return
                settled = true
                mainHandler.removeCallbacks(timeout)
                if (result.status != android.view.PixelCopy.SUCCESS) {
                    XposedBridge.log(
                        "[DualQuickPanel] shade snapshot capture failed status=" +
                            result.status,
                    )
                    bitmap.recycle()
                    finishShadeSwitchWithoutAnimation(
                        interactor,
                        expandMethod,
                        toQuickSettings,
                    )
                    shadeSlideAnimating = false
                    return
                }
                playShadeSnapshotSlide(
                    view,
                    interactor,
                    expandMethod,
                    toQuickSettings,
                    bitmap,
                    width,
                    height,
                )
            }
        }
        try {
            android.view.PixelCopy.request(request, executor, consumer)
        } catch (t: Throwable) {
            if (!settled) {
                settled = true
                mainHandler.removeCallbacks(timeout)
                bitmap.recycle()
                XposedBridge.log(
                    "[DualQuickPanel] shade snapshot request failed: ${t.stackTraceToString()}",
                )
                finishShadeSwitchWithoutAnimation(interactor, expandMethod, toQuickSettings)
                shadeSlideAnimating = false
            }
        }
    }

    private fun finishShadeSwitchWithoutAnimation(
        interactor: Any,
        expandMethod: String,
        toQuickSettings: Boolean,
    ) {
        try {
            switchShadeOverlayInstantly(interactor, expandMethod, toQuickSettings)
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] animated shade switch failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun playShadeSnapshotSlide(
        view: View,
        interactor: Any,
        expandMethod: String,
        toQuickSettings: Boolean,
        snapshot: android.graphics.Bitmap,
        width: Int,
        height: Int,
    ) {
        // The outgoing page follows the swipe direction: left for a
        // notification-center-to-Control-Center swipe, right for the reverse.
        val outSign = if (toQuickSettings) -1f else 1f
        view.translationX = 0f
        val parent = view as? android.view.ViewGroup
        if (parent == null) {
            snapshot.recycle()
            shadeSlideAnimating = false
            return
        }
        var snapshotView: android.widget.ImageView? = null
        val hiddenChildren = ArrayList<Pair<View, Int>>()
        try {
            val image = android.widget.ImageView(view.context)
            snapshotView = image
            image.setImageBitmap(snapshot)
            image.scaleType = android.widget.ImageView.ScaleType.FIT_XY
            image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            image.contentDescription = null
            image.isClickable = false
            image.isFocusable = false
            parent.addView(image, android.widget.FrameLayout.LayoutParams(width, height))
            image.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            image.layout(0, 0, width, height)
            image.translationZ = 1000f
            // The PixelCopy window bitmap is translucent where the old page
            // showed the wallpaper/blur behind it. While the snapshot covers
            // the screen, hide the actual (new) page underneath so it cannot
            // ghost through those transparent areas before the slide starts.
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index)
                if (child !== image) {
                    hiddenChildren.add(child to child.visibility)
                    if (child.visibility == View.VISIBLE) {
                        child.visibility = View.INVISIBLE
                    }
                }
            }
            // Put the snapshot on top before switching, so the new page can
            // never flash through for a frame between the snap and our slide.
            switchShadeOverlayInstantly(interactor, expandMethod, toQuickSettings)
            // Let the destination page compose at its final layout while the
            // old-page snapshot covers it. Then slide both pages together:
            // the root moves the new page in from the opposite side, while
            // the snapshot (offset by the inverse amount) glides out with it.
            val rootStart = -outSign * width
            view.postDelayed(
                {
                    try {
                        if (image.parent !== parent) {
                            for ((child, visibility) in hiddenChildren) {
                                if (child.parent === parent) child.visibility = visibility
                            }
                            snapshot.recycle()
                            shadeSlideAnimating = false
                            return@postDelayed
                        }
                        image.translationX = outSign * width
                        view.translationX = rootStart
                        for ((child, visibility) in hiddenChildren) {
                            if (child.parent === parent) child.visibility = visibility
                        }
                        view.animate()
                            .translationX(0f)
                            .setDuration(260L)
                            .setInterpolator(
                                android.view.animation.PathInterpolator(
                                    0.2f,
                                    0f,
                                    0f,
                                    1f,
                                ),
                            )
                            .withEndAction {
                                view.translationX = 0f
                                try {
                                    parent.removeView(image)
                                } catch (_: Throwable) {
                                }
                                snapshot.recycle()
                                shadeSlideAnimating = false
                            }
                            .start()
                    } catch (t: Throwable) {
                        view.translationX = 0f
                        for ((child, visibility) in hiddenChildren) {
                            if (child.parent === parent) child.visibility = visibility
                        }
                        try {
                            parent.removeView(image)
                        } catch (_: Throwable) {
                        }
                        snapshot.recycle()
                        shadeSlideAnimating = false
                        XposedBridge.log(
                            "[DualQuickPanel] shade paired slide failed: " +
                                t.stackTraceToString(),
                        )
                    }
                },
                100L,
            )
        } catch (t: Throwable) {
            // Restore any children hidden before the switch (if we got that
            // far) before discarding the snapshot.
            for ((child, visibility) in hiddenChildren) {
                if (child.parent === parent) child.visibility = visibility
            }
            try {
                snapshotView?.let {
                    (it.parent as? android.view.ViewGroup)?.removeView(it)
                }
            } catch (_: Throwable) {
            }
            snapshot.recycle()
            shadeSlideAnimating = false
            XposedBridge.log(
                "[DualQuickPanel] shade slide animation failed: ${t.stackTraceToString()}",
            )
        }
    }

    /**
     * Replace the scene overlay without running the framework's own
     * show/hide transition. The slide animation is already done by this hook;
     * a second framework transition at this point looks like a bounce/shrink
     * after the page has arrived. Instantly mutating the scene overlay set is
     * the same mechanism SystemUI uses for its own snap transitions.
     */
    private fun switchShadeOverlayInstantly(
        interactor: Any,
        expandMethod: String,
        toQuickSettings: Boolean,
    ) {
        val legacySceneInteractor = try {
            val base = try {
                XposedHelpers.getObjectField(interactor, "baseShadeInteractor")
            } catch (_: Throwable) {
                interactor
            }
            XposedHelpers.getObjectField(base, "sceneInteractor")
        } catch (_: Throwable) {
            null
        }
        if (legacySceneInteractor != null) {
            try {
                val overlaysClass = XposedHelpers.findClass(
                    "com.android.systemui.scene.shared.model.Overlays",
                    classLoader,
                )
                val notificationsShade = XposedHelpers.getStaticObjectField(
                    overlaysClass,
                    "NotificationsShade",
                )
                val quickSettingsShade = XposedHelpers.getStaticObjectField(
                    overlaysClass,
                    "QuickSettingsShade",
                )
                val targetOverlay = if (toQuickSettings) {
                    quickSettingsShade
                } else {
                    notificationsShade
                }
                val currentOverlays = try {
                    XposedHelpers.callMethod(
                        legacySceneInteractor,
                        "getCurrentOverlaysAsState",
                    ) as? Collection<*>
                } catch (_: Throwable) {
                    null
                }
                val newOverlays = HashSet<Any>()
                if (currentOverlays != null) {
                    for (overlay in currentOverlays) {
                        if (overlay != null) newOverlays.add(overlay)
                    }
                }
                newOverlays.remove(notificationsShade)
                newOverlays.remove(quickSettingsShade)
                newOverlays.add(targetOverlay)
                val repository = XposedHelpers.getObjectField(
                    legacySceneInteractor,
                    "repository",
                )
                val transitionState = XposedHelpers.callMethod(
                    legacySceneInteractor,
                    "getTransitionState",
                )
                val currentScene = XposedHelpers.callMethod(
                    transitionState,
                    "getCurrentScene",
                )
                XposedHelpers.callMethod(
                    repository,
                    "instantlyTransitionTo",
                    currentScene,
                    newOverlays,
                )
                return
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] instant overlay switch failed, falling back: " +
                        t.stackTraceToString(),
                )
            }
        }
        val instantKey = try {
            XposedHelpers.getStaticObjectField(
                XposedHelpers.findClass(
                    "com.android.systemui.scene.shared.model.TransitionKeys",
                    classLoader,
                ),
                "Instant",
            )
        } catch (_: Throwable) {
            null
        }
        XposedHelpers.callMethod(
            interactor,
            expandMethod,
            "DualQuickPanel shade horizontal swipe",
            instantKey,
        )
    }

    private fun setupVpnIconSettingObserver(app: Application) {
        if (vpnIconSettingObserver != null) return
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    applyVpnBlockedSlotToHosts()
                    updateRoamingIconHidden(app)
                    XposedBridge.log(
                        "[DualQuickPanel] status bar VPN icon hidden=${isVpnIconHidden(app)}",
                    )
                }
            }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(StatusBarIconSettings.KEY_ICON_HIDE_LIST),
                false,
                observer,
            )
            vpnIconSettingObserver = observer
            updateRoamingIconHidden(app)
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] VPN icon setting observer failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun isVpnIconHidden(context: Context): Boolean {
        return try {
            Settings.Secure.getString(
                context.contentResolver,
                StatusBarIconSettings.KEY_ICON_HIDE_LIST,
            ).orEmpty().split(',').any { it.trim() == "vpn" }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isRoamingIconHidden(context: Context): Boolean {
        return try {
            Settings.Secure.getString(
                context.contentResolver,
                StatusBarIconSettings.KEY_ICON_HIDE_LIST,
            ).orEmpty().split(',').any { it.trim() == "roaming" }
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateRoamingIconHidden(context: Context) {
        val hidden = isRoamingIconHidden(context)
        roamingIconHidden.value = hidden
        applyRoamingHiddenToStates()
        XposedBridge.log("[DualQuickPanel] status bar roaming icon hidden=$hidden")
    }

    /**
     * The roaming "R" is not a blacklisted slot; it is drawn from the mobile
     * icon interactor's roaming flow. Wrap that flow so the existing icon
     * pipeline keeps receiving real telephony updates while the visible value
     * is masked whenever icon_blacklist contains the roaming token.
     */
    private fun hookMobileRoamingIcon() {
        var installed = 0
        val interactorClasses = listOf(
            "com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MobileIconInteractorImpl",
            "com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MobileIconsInteractorKairosAdapter\$getMobileConnectionInteractorForSubId\$1",
        )
        for (className in interactorClasses) {
            try {
                val interactorClass = XposedHelpers.findClass(className, classLoader)
                XposedHelpers.findAndHookMethod(
                    interactorClass,
                    "isRoaming",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val original = param.result as? Flow<*> ?: return
                            @Suppress("UNCHECKED_CAST")
                            val booleanFlow = original as? Flow<Boolean> ?: return
                            param.result = booleanFlow.combine(roamingIconHidden) { roaming, hidden ->
                                roaming && !hidden
                            }
                        }
                    },
                )
                installed++
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] roaming icon flow hook unavailable for $className: ${t.message}",
                )
            }
        }
        XposedBridge.log("[DualQuickPanel] roaming icon flow hooks installed=$installed")
    }

    private fun hookMobileRoamingState() {
        val modifierClass = XposedHelpers.findClass(
            "androidx.compose.ui.Modifier",
            classLoader,
        )
        val composerClass = XposedHelpers.findClass(
            "androidx.compose.runtime.Composer",
            classLoader,
        )
        val stackedClass = XposedHelpers.findClass(
            "com.android.systemui.statusbar.pipeline.mobile.ui.viewmodel.StackedMobileIconViewModelImpl",
            classLoader,
        )
        val mobileStateClass = XposedHelpers.findClass(
            "com.android.systemui.statusbar.pipeline.mobile.ui.viewmodel.MobileIconStateImpl",
            classLoader,
        )
        val cellularIconClass = XposedHelpers.findClass(
            "com.android.systemui.statusbar.pipeline.mobile.domain.model.SignalIconModel\$CellularTypeIconModel",
            classLoader,
        )
        var stateHooks = 0
        try {
            val cls = XposedHelpers.findClass(
                "com.android.systemui.statusbar.pipeline.shared.ui.composable.StackedMobileIconKt",
                classLoader,
            )
            stateHooks += XposedBridge.hookAllMethods(cls, "StackedMobileIcon", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val viewModel = param.args.firstOrNull() ?: return
                    try {
                        val delegate = XposedHelpers.getObjectField(viewModel, "roaming\$delegate")
                        val state = XposedHelpers.getObjectField(delegate, "\$internalState")
                        trackRoamingState(state)
                    } catch (_: Throwable) {}
                }
            }).size
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] stacked roaming state hook failed: $t")
        }
        try {
            val cls = XposedHelpers.findClass(
                "com.android.systemui.statusbar.pipeline.mobile.ui.compose.MobileIconKt",
                classLoader,
            )
            stateHooks += XposedBridge.hookAllMethods(cls, "MobileIcon", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val state = param.args.firstOrNull() ?: return
                    try {
                        val delegate = XposedHelpers.getObjectField(state, "roaming\$delegate")
                        val roamingState = XposedHelpers.getObjectField(delegate, "\$internalState")
                        trackRoamingState(roamingState)
                    } catch (_: Throwable) {}
                }
            }).size
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] mobile roaming state hook failed: $t")
        }
        XposedBridge.log("[DualQuickPanel] roaming state hooks installed=$stateHooks")
    }

    private fun ensureRoamingSetterHook(state: Any) {
        val stateClass = state.javaClass
        if (roamingSetterHookClass == stateClass) return
        synchronized(roamingSetterHookLock) {
            if (roamingSetterHookClass == stateClass) return
            val setter = stateClass.methods.firstOrNull {
                it.name == "setValue" && it.parameterTypes.size == 1
            } ?: return
            XposedBridge.hookMethod(
                setter,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val newValue = param.args.firstOrNull() as? Boolean ?: return
                        val tracked = synchronized(roamingStates) {
                            roamingStates.containsKey(param.thisObject)
                        }
                        if (!tracked || roamingManualWrite.get() == true) return
                        synchronized(roamingStates) {
                            roamingStates[param.thisObject] = newValue
                        }
                        if (roamingIconHidden.value) {
                            param.args[0] = false
                        }
                    }
                },
            )
            roamingSetterHookClass = stateClass
            XposedBridge.log(
                "[DualQuickPanel] roaming state setter hooked: ${stateClass.name}",
            )
        }
    }

    private fun trackRoamingState(state: Any) {
        ensureRoamingSetterHook(state)
        val current = try {
            XposedHelpers.callMethod(state, "getValue") as? Boolean
        } catch (_: Throwable) {
            null
        } ?: return
        val actual = synchronized(roamingStates) {
            val known = roamingStates[state]
            if (known == null) {
                roamingStates[state] = current
                current
            } else {
                known
            }
        }
        val desired = if (roamingIconHidden.value) false else actual
        if (current != desired) {
            setRoamingStateValue(state, desired)
        }
    }

    private fun applyRoamingHiddenToStates() {
        val hidden = roamingIconHidden.value
        val states = synchronized(roamingStates) { roamingStates.entries.toList() }
        for ((state, actual) in states) {
            val desired = if (hidden) false else actual
            val current = try {
                XposedHelpers.callMethod(state, "getValue") as? Boolean
            } catch (_: Throwable) {
                null
            }
            if (current != null && current != desired) {
                setRoamingStateValue(state, desired)
            }
        }
    }

    private fun setRoamingStateValue(state: Any, value: Boolean) {
        try {
            roamingManualWrite.set(true)
            XposedHelpers.callMethod(state, "setValue", value)
        } catch (_: Throwable) {
        } finally {
            roamingManualWrite.set(false)
        }
    }

    private fun setupAodBrightnessObserver(app: Application) {
        if (aodBrightnessSettingObserver != null) return
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    updateAodBrightnessBoost(app)
                    updateAodWallpaperBlur(app)
                }
            }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(AodBrightnessSettings.KEY_ENABLED),
                false,
                observer,
            )
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(AodBrightnessSettings.KEY_LEVEL),
                false,
                observer,
            )
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(AodWallpaperBlurSettings.KEY_WALLPAPER_BLUR),
                false,
                observer,
            )
            aodBrightnessSettingObserver = observer
            updateAodBrightnessBoost(app)
            updateAodWallpaperBlur(app)
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] AOD brightness observer failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun updateAodBrightnessBoost(context: Context) {
        val enabled = try {
            Settings.Secure.getInt(
                context.contentResolver,
                AodBrightnessSettings.KEY_ENABLED,
                0,
            ) != 0
        } catch (_: Throwable) {
            false
        }
        val level = try {
            Settings.Secure.getInt(
                context.contentResolver,
                AodBrightnessSettings.KEY_LEVEL,
                AodBrightnessSettings.DEFAULT_LEVEL,
            ).coerceIn(0, 100)
        } catch (_: Throwable) {
            AodBrightnessSettings.DEFAULT_LEVEL
        }
        aodBrightnessBoostEnabled = enabled
        aodBrightnessBoostLevel = level
        XposedBridge.log(
            "[DualQuickPanel] AOD brightness boost enabled=$enabled level=$level",
        )
    }

    private fun updateAodWallpaperBlur(context: Context) {
        val enabled = try {
            Settings.Secure.getInt(
                context.contentResolver,
                AodWallpaperBlurSettings.KEY_WALLPAPER_BLUR,
                1,
            ) != 0
        } catch (_: Throwable) {
            true
        }
        aodWallpaperBlurEnabled = enabled
        XposedBridge.log("[DualQuickPanel] AOD wallpaper blur enabled=$enabled")
    }

    private fun setupFingerprintSettingObserver(app: Application) {
        if (fingerprintSettingObserver != null) return
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    updateFingerprintWhiteBackground(app)
                }
            }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(FingerprintSettings.KEY_WHITE_BACKGROUND),
                false,
                observer,
            )
            fingerprintSettingObserver = observer
            updateFingerprintWhiteBackground(app)
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] fingerprint setting observer failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun updateFingerprintWhiteBackground(context: Context) {
        val enabled = try {
            Settings.Secure.getInt(
                context.contentResolver,
                FingerprintSettings.KEY_WHITE_BACKGROUND,
                1,
            ) != 0
        } catch (_: Throwable) {
            true
        }
        fingerprintWhiteBackgroundEnabled = enabled
        for (state in fingerprintBackgroundStateFlows) {
            try {
                XposedHelpers.callMethod(state, "setValue", enabled)
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] fingerprint background state update failed: $t",
                )
            }
        }
        XposedBridge.log(
            "[DualQuickPanel] fingerprint white background enabled=$enabled " +
                "flows=${fingerprintBackgroundStateFlows.size}",
        )
    }

    /**
     * DozeScreenBrightness asks clampToDimBrightnessForScreenOff for the final
     * value passed to DozeService.setDozeScreenBrightness. Raising its return
     * value in AOD states therefore increases the panel brightness without
     * touching normal screen brightness or notification pulses.
     */
    private fun hookAodBrightnessBoost() {
        val brightnessClass = XposedHelpers.findClass(
            "com.android.systemui.doze.DozeScreenBrightness",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            brightnessClass,
            "clampToDimBrightnessForScreenOff",
            Float::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!aodBrightnessBoostEnabled) return
                    val stateName = try {
                        XposedHelpers.getObjectField(param.thisObject, "mState")?.toString()
                    } catch (_: Throwable) {
                        null
                    }
                    val original = (param.result as? Number)?.toFloat() ?: return
                    if (!original.isFinite()) return
                    val target = aodBrightnessBoostLevel.coerceIn(0, 100) / 100f
                    val diagnostic = try {
                        "state=$stateName original=$original target=$target " +
                            "default=${XposedHelpers.getFloatField(param.thisObject, "mDefaultDozeBrightness")} " +
                            "paused=${XposedHelpers.getBooleanField(param.thisObject, "mPaused")} " +
                            "screenOff=${XposedHelpers.getBooleanField(param.thisObject, "mScreenOff")} " +
                            "registered=${XposedHelpers.getBooleanField(param.thisObject, "mRegistered")} " +
                            "sensor=${XposedHelpers.getIntField(param.thisObject, "mLastSensorValue")}"
                    } catch (_: Throwable) {
                        "state=$stateName original=$original target=$target"
                    }
                    if (diagnostic != aodLastClampDiagnostic) {
                        aodLastClampDiagnostic = diagnostic
                        XposedBridge.log("[DualQuickPanel] AOD clamp $diagnostic")
                    }
                    if (stateName?.contains("AOD") != true) return
                    if (target > original) {
                        param.result = target
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] AOD brightness boost hook installed")
    }

    /**
     * After the first few seconds the light sensor starts applying AOD dimming
     * scrims (and a wallpaper scrim) which visually cancels a brightness floor.
     * Suppress those scrims only while the boost enhancement is enabled.
     */
    private fun hookAodDimmingScrims() {
        val hostClass = XposedHelpers.findClass(
            "com.android.systemui.statusbar.phone.DozeServiceHost",
            classLoader,
        )
        var installed = 0
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (aodBrightnessBoostEnabled) {
                    param.args[0] = 0f
                }
            }
        }
        for (methodName in listOf("setAodDimmingScrim", "setAodWallpaperDimmingScrim")) {
            try {
                XposedHelpers.findAndHookMethod(
                    hostClass,
                    methodName,
                    Float::class.javaPrimitiveType,
                    hook,
                )
                installed++
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] AOD scrim hook unavailable for $methodName: $t",
                )
            }
        }
        XposedBridge.log("[DualQuickPanel] AOD dimming scrim hooks installed=$installed")
    }

    /**
     * Android's display pipeline applies a substantial lower-luminance limit
     * to the DOZE display state, even when the requested doze brightness is
     * high. Keep the AOD panel in the normal ON display state while the boost
     * is enabled so it stays at the brightness the user selected. AOD is
     * still driven by DozeService; turning the boost off restores normal DOZE.
     */
    private fun hookAodDisplayState() {
        val serviceClass = XposedHelpers.findClass(
            "com.android.systemui.doze.DozeService",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            serviceClass,
            "setDozeScreenState",
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!aodBrightnessBoostEnabled) return
                    val requested = param.args[0] as? Int ?: return
                    if (requested != 3) return
                    val machine = try {
                        XposedHelpers.getObjectField(param.thisObject, "mDozeMachine")
                    } catch (_: Throwable) {
                        null
                    }
                    val stateName = try {
                        if (machine != null) {
                            XposedHelpers.getObjectField(machine, "mState")?.toString()
                        } else {
                            null
                        }
                    } catch (_: Throwable) {
                        null
                    }
                    val diagnostic = "requested=$requested state=$stateName"
                    if (diagnostic != aodLastDisplayStateDiagnostic) {
                        aodLastDisplayStateDiagnostic = diagnostic
                        XposedBridge.log("[DualQuickPanel] AOD display state $diagnostic")
                    }
                    if (stateName?.contains("AOD") != true) return
                    param.args[0] = 2
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] AOD service display state hook installed")
    }

    /**
     * The AOD wallpaper blur has two sources in SceneTransitionBlurViewModel:
     * 1. blurRadius(Scenes.Lockscreen) returns half the max radius after the
     *    ambient AOD transition finishes.
     * 2. aodBlurRadius is animated by the AOD transition and is read as a
     *    lower bound in WindowBackgroundBlur.
     * Suppress both while the wallpaper-blur option is disabled.
     */
    private fun hookAodWallpaperBlur() {
        val viewModelClass = XposedHelpers.findClass(
            "com.android.systemui.scene.ui.viewmodel.SceneTransitionBlurViewModel",
            classLoader,
        )
        val scenesClass = XposedHelpers.findClass(
            "com.android.systemui.scene.shared.model.Scenes",
            classLoader,
        )
        val lockscreenKey = XposedHelpers.getStaticObjectField(scenesClass, "Lockscreen")
        var installed = 0
        val radiusHooks = XposedBridge.hookAllMethods(
            viewModelClass,
            "blurRadius",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (aodWallpaperBlurEnabled) return
                    if (param.args.firstOrNull() === lockscreenKey) {
                        param.result = 0f
                    }
                }
            },
        )
        installed += radiusHooks.size
        try {
            val emitClass = XposedHelpers.findClass(
                "com.android.systemui.scene.ui.viewmodel.SceneTransitionBlurViewModel\$onActivated\$3\$1\$2",
                classLoader,
            )
            val emitHooks = XposedBridge.hookAllMethods(
                emitClass,
                "emit",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        // This collector class is shared by two flows. Only the
                        // AOD-blur flow emits a Number; the communal flow emits
                        // a CommunalBackgroundType enum, which must not be
                        // replaced with a Float.
                        if (!aodWallpaperBlurEnabled && param.args.firstOrNull() is Number) {
                            param.args[0] = 0f
                        }
                    }
                },
            )
            installed += emitHooks.size
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] AOD blur radius flow hook unavailable: $t",
            )
        }
        XposedBridge.log("[DualQuickPanel] AOD wallpaper blur hooks installed=$installed")
    }

    /**
     * DeviceEntryIconViewModel.useBackgroundProtection is the state that
     * makes the white circular background behind the UDFPS fingerprint icon
     * visible. Replace that flow with our own state so it can be toggled live
     * without changing the underlying UDFPS support flag (isUdfpsSupported).
     */
    private fun hookFingerprintBackgroundProtection() {
        val viewModelClass = XposedHelpers.findClass(
            "com.android.systemui.keyguard.ui.viewmodel.DeviceEntryIconViewModel",
            classLoader,
        )
        XposedBridge.hookAllConstructors(
            viewModelClass,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val stateFlowKt = XposedHelpers.findClass(
                            "kotlinx.coroutines.flow.StateFlowKt",
                            classLoader,
                        )
                        val mutableStateFlow = XposedHelpers.callStaticMethod(
                            stateFlowKt,
                            "MutableStateFlow",
                            fingerprintWhiteBackgroundEnabled,
                        )
                        val readonlyClass = XposedHelpers.findClass(
                            "kotlinx.coroutines.flow.ReadonlyStateFlow",
                            classLoader,
                        )
                        val mutableStateFlowClass = XposedHelpers.findClass(
                            "kotlinx.coroutines.flow.MutableStateFlow",
                            classLoader,
                        )
                        val ctor = XposedHelpers.findConstructorExact(
                            readonlyClass,
                            mutableStateFlowClass,
                        )
                        val readonly = ctor.newInstance(mutableStateFlow)
                        XposedHelpers.setObjectField(
                            param.thisObject,
                            "useBackgroundProtection",
                            readonly,
                        )
                        fingerprintBackgroundStateFlows.add(mutableStateFlow)
                        XposedBridge.log(
                            "[DualQuickPanel] fingerprint white background state installed " +
                                "enabled=$fingerprintWhiteBackgroundEnabled",
                        )
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] fingerprint background state hook failed: ${t.stackTraceToString()}",
                        )
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] fingerprint background hook installed")
    }

    /**
     * Replaces the UDFPS foreground icon on the device-entry view with a
     * user-selected 250px text/emoji or transparent image drawable. The
     * original animated state-list drawable is kept per ImageView and put
     * back whenever the foreground icon is not the fingerprint or no custom
     * style is configured.
     */
    private fun hookFingerprintCustomIcon() {
        val iconViewClass = XposedHelpers.findClass(
            "com.android.systemui.keyguard.ui.view.DeviceEntryIconView",
            classLoader,
        )
        val emitClasses = listOf(
            "com.android.systemui.keyguard.ui.binder.DeviceEntryIconViewBinder\$bind\$4\$1\$1\$1",
            "com.android.systemui.keyguard.ui.binder.DeviceEntryIconViewBinder\$bind\$4\$1\$1",
            "com.android.systemui.keyguard.ui.binder.DeviceEntryIconViewBinder\$bind\$4\$1",
        ).mapNotNull { XposedHelpers.findClassIfExists(it, classLoader) }
        var hooks = 0
        for (emitClass in emitClasses) for (methodName in arrayOf("emit", "invoke")) hooks += XposedBridge.hookAllMethods(
            emitClass,
            methodName,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val iconViewModel = param.args.firstOrNull() ?: return
                    val imageView = try {
                        XposedHelpers.getObjectField(
                            param.thisObject,
                            "\$fgIconView",
                        ) as? ImageView
                    } catch (_: Throwable) {
                        null
                    } ?: return
                    try {
                        updateFingerprintCustomIcon(imageView, iconViewModel, iconViewClass)
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] custom fingerprint icon update failed: $t",
                        )
                    }
                }
            },
        ).size
        XposedBridge.log(
            "[DualQuickPanel] custom fingerprint icon hooks installed=$hooks",
        )
    }

    private fun updateFingerprintCustomIcon(
        imageView: ImageView,
        iconViewModel: Any,
        iconViewClass: Class<*>,
    ) {
        val iconType = try {
            XposedHelpers.getObjectField(iconViewModel, "type")
        } catch (_: Throwable) {
            null
        } ?: return
        val rawStyle = if (iconType.toString() == "FINGERPRINT") {
            try {
                Settings.Secure.getString(
                    imageView.context.contentResolver,
                    FingerprintStyleSettings.KEY_CUSTOM_STYLE,
                )
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        val customStyle = FingerprintStyleSettings.parse(rawStyle)
        val originalDrawable = fingerprintOriginalIconDrawables[imageView]
        if (customStyle == null) {
            if (originalDrawable != null) {
                fingerprintOriginalIconDrawables.remove(imageView)
                fingerprintOriginalIconLayoutParams.remove(imageView)?.let {
                    imageView.layoutParams = it
                }
                fingerprintOriginalIconClipStates.remove(imageView)?.forEach { (group, original) ->
                    group.clipChildren = original.first
                    group.clipToPadding = original.second
                }
                restoreFingerprintIcon(imageView, iconViewModel, iconViewClass, originalDrawable)
                // Clearing the custom style only restores the stock foreground
                // icon. Re-apply the separate white-background preference so
                // it cannot fall back to the stock default at the same time.
                try {
                    updateFingerprintWhiteBackground(imageView.context)
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] fingerprint white background reapply failed: $t",
                    )
                }
            }
            return
        }
        val tint = try {
            XposedHelpers.getIntField(iconViewModel, "tint")
        } catch (_: Throwable) {
            Color.WHITE
        }
        val requestedSize = try {
            Settings.Secure.getInt(
                imageView.context.contentResolver,
                FingerprintStyleSettings.KEY_CUSTOM_SIZE,
                FingerprintStyleRenderer.ICON_SIZE_PX,
            )
        } catch (_: Throwable) {
            FingerprintStyleRenderer.ICON_SIZE_PX
        }.coerceIn(
            FingerprintStyleRenderer.MIN_ICON_SIZE_PX,
            FingerprintStyleRenderer.MAX_ICON_SIZE_PX,
        )
        val bitmap = cachedFingerprintIconBitmap(
            rawStyle.orEmpty(),
            customStyle,
            tint,
            requestedSize,
        )
            ?: return
        bitmap.density = imageView.resources.displayMetrics.densityDpi
        if (originalDrawable == null) {
            fingerprintOriginalIconDrawables[imageView] = imageView.drawable
            imageView.layoutParams?.let {
                fingerprintOriginalIconLayoutParams[imageView] = it
            }
        }
        val layoutDiagnostic = buildString {
            var current: View? = imageView
            var depth = 0
            while (current != null && depth < 5) {
                append(current.javaClass.simpleName)
                append(':')
                append(current.width)
                append('x')
                append(current.height)
                if (current is ViewGroup) {
                    append('(')
                    append("clip=${current.clipChildren}")
                    append(')')
                }
                current = current.parent as? View
                if (current != null) append(" <- ")
                depth++
            }
        }
        if (layoutDiagnostic != fingerprintIconLayoutDiagnostic ||
            requestedSize != fingerprintIconLayoutDiagnosticSize
        ) {
            fingerprintIconLayoutDiagnostic = layoutDiagnostic
            fingerprintIconLayoutDiagnosticSize = requestedSize
            XposedBridge.log(
                "[DualQuickPanel] fingerprint icon layout size=$requestedSize $layoutDiagnostic",
            )
        }
        val currentParams = imageView.layoutParams
        if (currentParams == null ||
            currentParams.width != requestedSize ||
            currentParams.height != requestedSize
        ) {
            imageView.layoutParams = FrameLayout.LayoutParams(
                requestedSize,
                requestedSize,
                Gravity.CENTER,
            )
        }
        // The stock foreground icon is sized for about 250px. A larger custom
        // icon needs extra space without moving its center. Let the enlarged
        // ImageView overflow the small icon containers; stop once an ancestor
        // is already large enough (typically the full-screen Compose host).
        val originalClips = fingerprintOriginalIconClipStates.getOrPut(imageView) {
            WeakHashMap()
        }
        var ancestor = imageView.parent as? ViewGroup
        var ancestorDepth = 0
        while (ancestor != null && ancestorDepth < 4) {
            if (ancestor.width >= requestedSize && ancestor.height >= requestedSize) {
                break
            }
            originalClips.putIfAbsent(
                ancestor,
                Pair(ancestor.clipChildren, ancestor.clipToPadding),
            )
            if (ancestor.clipChildren) ancestor.clipChildren = false
            if (ancestor.clipToPadding) ancestor.clipToPadding = false
            ancestor = ancestor.parent as? ViewGroup
            ancestorDepth++
        }
        imageView.setImageDrawable(BitmapDrawable(imageView.resources, bitmap))
        imageView.imageTintList = null
        imageView.scaleType = ImageView.ScaleType.CENTER
        imageView.setPadding(0, 0, 0, 0)
    }

    private fun cachedFingerprintIconBitmap(
        rawStyle: String,
        customStyle: FingerprintCustomStyle,
        tint: Int,
        requestedSize: Int,
    ): Bitmap? {
        val key = "$rawStyle|$tint|$requestedSize"
        val cached = fingerprintCustomIconBitmap
        if (cached != null && key == fingerprintCustomIconKey) return cached
        val bitmap = FingerprintStyleRenderer.render(
            customStyle,
            tint,
            requestedSize,
        ) ?: return null
        fingerprintCustomIconBitmap = bitmap
        fingerprintCustomIconKey = key
        return bitmap
    }

    private fun restoreFingerprintIcon(
        imageView: ImageView,
        iconViewModel: Any,
        iconViewClass: Class<*>,
        originalDrawable: Drawable,
    ) {
        imageView.setImageDrawable(originalDrawable)
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        val padding = try {
            XposedHelpers.getIntField(iconViewModel, "padding")
        } catch (_: Throwable) {
            imageView.paddingLeft
        }
        imageView.setPadding(padding, padding, padding, padding)
        val useAodVariant = try {
            XposedHelpers.getBooleanField(iconViewModel, "useAodVariant")
        } catch (_: Throwable) {
            false
        }
        val iconType = try {
            XposedHelpers.getObjectField(iconViewModel, "type")
        } catch (_: Throwable) {
            null
        }
        if (iconType != null) {
            try {
                val state = XposedHelpers.callStaticMethod(
                    iconViewClass,
                    "getIconState",
                    iconType,
                    useAodVariant,
                ) as? IntArray
                if (state != null) imageView.setImageState(state, false)
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Android 17 app bubbles are launched by the WM Shell BubbleController.
     * Keep the live controller instance so a broadcast bridge can ask it to
     * expand any installed app's launcher intent as a bubble.
     */
    private fun hookBubbleController() {
        val capture = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val candidate = listOfNotNull(param.result, param.thisObject)
                    .firstOrNull {
                        it.javaClass.name == "com.android.wm.shell.bubbles.BubbleController"
                    }
                    ?: return
                if (bubbleControllerRef !== candidate) {
                    bubbleControllerRef = candidate
                    XposedBridge.log("[DualQuickPanel] bubble controller instance captured")
                }
            }
        }
        var hooksInstalled = 0
        try {
            val factoryClass = XposedHelpers.findClass(
                "com.android.wm.shell.dagger.BubbleModule_ProvideBubbleControllerFactory",
                classLoader,
            )
            val factoryHooks = XposedBridge.hookAllMethods(
                factoryClass,
                "provideBubbleController",
                capture,
            )
            hooksInstalled += factoryHooks.size
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble factory hook unavailable: ${t.message}",
            )
        }
        try {
            val controllerClass = XposedHelpers.findClass(
                "com.android.wm.shell.bubbles.BubbleController",
                classLoader,
            )
            for (methodName in listOf("onUserChanged", "onConfigurationChanged", "onThemeChanged")) {
                val methodHooks = XposedBridge.hookAllMethods(
                    controllerClass,
                    methodName,
                    capture,
                )
                hooksInstalled += methodHooks.size
            }
            // Android hides the bubble bar (and its + panel) when the last
            // active bubble is swiped away, even though our added apps remain
            // in the overflow list. Treat app bubbles in overflow as content
            // that keeps the bar available so the add panel stays reachable.
            val hasBubblesHooks = XposedBridge.hookAllMethods(
                controllerClass,
                "hasBubbles",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.result as? Boolean != false) return
                        try {
                            val bubbleData = XposedHelpers.getObjectField(
                                param.thisObject,
                                "mBubbleData",
                            ) ?: return
                            val overflow = XposedHelpers.callMethod(
                                bubbleData,
                                "getOverflowBubbles",
                            ) as? List<*> ?: return
                            if (overflow.any {
                                    XposedHelpers.callMethod(it, "isApp") as? Boolean == true
                                }
                            ) {
                                param.result = true
                            }
                        } catch (_: Throwable) {
                        }
                    }
                },
            )
            hooksInstalled += hasBubblesHooks.size
            try {
                val callbackClass = XposedHelpers.findClass(
                    "com.android.wm.shell.bubbles.BubbleController\$6",
                    classLoader,
                )
                val visibilityHooks = XposedBridge.hookAllMethods(
                    callbackClass,
                    "updateVisibility",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (param.args.firstOrNull() as? Boolean != false) return
                            try {
                                val controller = bubbleControllerRef ?: return
                                // Never keep the bar over the keyguard or while
                                // the shade/device is not in the entered state.
                                if (!XposedHelpers.getBooleanField(
                                        controller,
                                        "mIsEntered",
                                    )
                                ) {
                                    return
                                }
                                if (bubbleOverflowHasAppBubble(controller)) {
                                    param.args[0] = true
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    },
                )
            hooksInstalled += visibilityHooks.size
            // When the last active app bubble is swiped away, keep the app
            // add panel reachable: reopen the overflow panel that holds the
            // apps synced from the Bubbles settings page.
            val updateViewsHooks = XposedBridge.hookAllMethods(
                controllerClass,
                "updateBubbleViews",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            maybeKeepOverflowAfterLastBubble(param.thisObject)
                        } catch (_: Throwable) {
                        }
                    }
                },
            )
            hooksInstalled += updateViewsHooks.size
            try {
                val bubbleDataClass = XposedHelpers.findClass(
                    "com.android.wm.shell.bubbles.BubbleData",
                    classLoader,
                )
                val dispatchHooks = XposedBridge.hookAllMethods(
                    bubbleDataClass,
                    "dispatchPendingChanges",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                val controller = bubbleControllerRef ?: return
                                maybeKeepOverflowAfterLastBubble(controller)
                            } catch (_: Throwable) {
                            }
                        }
                    },
                )
                hooksInstalled += dispatchHooks.size
                val dataHasBubblesHooks = XposedBridge.hookAllMethods(
                    bubbleDataClass,
                    "hasBubbles",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (param.result as? Boolean != false) return
                            try {
                                val overflow = XposedHelpers.callMethod(
                                    param.thisObject,
                                    "getOverflowBubbles",
                                ) as? List<*> ?: return
                                if (overflow.any {
                                        XposedHelpers.callMethod(it, "isApp") as? Boolean == true
                                    }
                                ) {
                                    param.result = true
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    },
                )
                hooksInstalled += dataHasBubblesHooks.size
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] bubble dispatch hook unavailable: ${t.message}",
                )
            }
            try {
                XposedHelpers.findAndHookMethod(
                    controllerClass,
                    "removeFromWindowManagerMaybe",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val controller = param.thisObject
                                if (!XposedHelpers.getBooleanField(controller, "mIsEntered")) {
                                    return
                                }
                                val bubbleData = XposedHelpers.getObjectField(
                                    controller,
                                    "mBubbleData",
                                ) ?: return
                                val activeCount = (
                                    XposedHelpers.getObjectField(bubbleData, "mBubbles")
                                        as? List<*>
                                    )?.size ?: return
                                if (activeCount == 0 &&
                                    bubbleOverflowHasAppBubble(controller)
                                ) {
                                    // Keep the bubble bar window alive for the
                                    // overflow-only state; otherwise its layer
                                    // view is destroyed and the + add panel is
                                    // unreachable after swiping the last bubble.
                                    param.setResult(null)
                                    XposedBridge.log(
                                        "[DualQuickPanel] kept bubble window for overflow apps",
                                    )
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    },
                )
                hooksInstalled += 1
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] bubble window retention hook unavailable: ${t.message}",
                )
            }
        } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] bubble visibility callback hook unavailable: " +
                        "${t.message}",
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble controller capture hooks unavailable: ${t.message}",
            )
        }
        XposedBridge.log("[DualQuickPanel] bubble controller hook installed hooks=$hooksInstalled")
    }

    private fun hookSplitScreenController() {
        val capture = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val candidate = listOfNotNull(param.result, param.thisObject)
                    .firstOrNull {
                        it.javaClass.name ==
                            "com.android.wm.shell.splitscreen.SplitScreenController"
                    }
                    ?: return
                if (splitScreenControllerRef !== candidate) {
                    splitScreenControllerRef = candidate
                    XposedBridge.log("[DualQuickPanel] split screen controller instance captured")
                }
            }
        }
        var hooksInstalled = 0
        try {
            val controllerClass = XposedHelpers.findClass(
                "com.android.wm.shell.splitscreen.SplitScreenController",
                classLoader,
            )
            hooksInstalled += XposedBridge.hookAllConstructors(controllerClass, capture).size
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] split screen constructor hook unavailable: ${t.message}",
            )
        }
        try {
            val factoryClass = XposedHelpers.findClass(
                "com.android.wm.shell.dagger.WMShellModule_ProvideSplitScreenControllerFactory",
                classLoader,
            )
            hooksInstalled += XposedBridge.hookAllMethods(
                factoryClass,
                "provideSplitScreenController",
                capture,
            ).size
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] split screen factory hook unavailable: ${t.message}",
            )
        }
        XposedBridge.log(
            "[DualQuickPanel] split screen controller hook installed hooks=$hooksInstalled",
        )
    }

    /**
     * Optional edge-back gesture: holding a side-swipe-back gesture for the
     * configured number of seconds (1–15) and releasing it opens the same
     * bubble add-app panel. Quick back swipes are untouched.
     */
    private fun hookBubbleBackGesture() {
        val handlerClass = XposedHelpers.findClass(
            "com.android.systemui.navigationbar.gestural.DisplayBackGestureHandlerImpl",
            classLoader,
        )
        val hooks = XposedBridge.hookAllMethods(
            handlerClass,
            "onMotionEvent",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val event = param.args.firstOrNull() as? MotionEvent ?: return
                        val context = appContextRef ?: return
                        if (!BubbleBackGestureSettings.readEnabled(context)) {
                            bubbleBackHoldTimerToken++
                            bubbleBackHoldScheduledDownTime = -1L
                            bubbleBackHoldTriggered = false
                            bubbleBackHoldInstantForGesture = false
                            return
                        }
                        val thresholdMs = BubbleBackGestureSettings.readSeconds(context).toLong() * 1000L
                        val instant = BubbleBackGestureSettings.readInstantEnabled(context)
                        val elapsedMs = event.eventTime - event.downTime
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                                if (instant &&
                                    event.downTime != bubbleBackHoldScheduledDownTime
                                ) {
                                    val token = ++bubbleBackHoldTimerToken
                                    bubbleBackHoldScheduledDownTime = event.downTime
                                    bubbleBackHoldTriggered = false
                                    bubbleBackHoldInstantForGesture = true
                                    val remainingMs = thresholdMs - elapsedMs
                                    if (remainingMs <= 0) {
                                        bubbleBackHoldTriggered = true
                                        XposedBridge.log(
                                            "[DualQuickPanel] bubble back hold threshold reached; " +
                                                "opening without release",
                                        )
                                        Handler(Looper.getMainLooper()).post {
                                            openBubbleAddPanelFromBackGesture()
                                        }
                                    } else {
                                        Handler(Looper.getMainLooper()).postDelayed(
                                            {
                                                if (token == bubbleBackHoldTimerToken &&
                                                    !bubbleBackHoldTriggered
                                                ) {
                                                    bubbleBackHoldTriggered = true
                                                    XposedBridge.log(
                                                        "[DualQuickPanel] bubble back hold threshold " +
                                                            "reached; opening without release",
                                                    )
                                                    openBubbleAddPanelFromBackGesture()
                                                }
                                            },
                                            remainingMs,
                                        )
                                    }
                                }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                bubbleBackHoldTimerToken++
                                bubbleBackHoldScheduledDownTime = -1L
                                val wasTriggered = bubbleBackHoldTriggered
                                val wasInstant = bubbleBackHoldInstantForGesture
                                bubbleBackHoldTriggered = false
                                bubbleBackHoldInstantForGesture = false
                                if (wasInstant) {
                                    if (wasTriggered) {
                                        // Releasing the original back gesture may collapse
                                        // the just-opened panel; re-open it after release.
                                        XposedBridge.log(
                                            "[DualQuickPanel] bubble back released after early open; " +
                                                "re-opening panel",
                                        )
                                        Handler(Looper.getMainLooper()).postDelayed(
                                            { openBubbleAddPanelFromBackGesture() },
                                            250,
                                        )
                                    }
                                    return
                                }
                                if (event.actionMasked != MotionEvent.ACTION_UP) return
                                if (elapsedMs < thresholdMs) return
                                val eventTime = event.eventTime
                                if (eventTime == bubbleBackHoldLastEventTime) return
                                bubbleBackHoldLastEventTime = eventTime
                                XposedBridge.log(
                                    "[DualQuickPanel] bubble back hold detected elapsed=${elapsedMs}ms " +
                                        "threshold=${thresholdMs}ms",
                                )
                                Handler(Looper.getMainLooper()).postDelayed(
                                    { openBubbleAddPanelFromBackGesture() },
                                    200,
                                )
                            }
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] bubble back gesture handling failed: ${t.message}",
                        )
                    }
                }
            },
        )
        XposedBridge.log(
            "[DualQuickPanel] bubble back gesture hook installed methods=${hooks.size}",
        )
    }

    private fun openBubbleAddPanelFromBackGesture() {
        try {
            val controller = bubbleControllerRef
            if (controller == null) {
                XposedBridge.log("[DualQuickPanel] bubble back gesture: controller not ready")
                return
            }
            runOnBubbleMain(controller) {
                try {
                    if (!XposedHelpers.getBooleanField(controller, "mIsEntered")) return@runOnBubbleMain
                    if (XposedHelpers.getObjectField(controller, "mStackView") == null) {
                        try {
                            XposedHelpers.callMethod(
                                controller,
                                "ensureBubbleViewsAndWindowCreated",
                            )
                        } catch (t: Throwable) {
                            XposedBridge.log(
                                "[DualQuickPanel] bubble back ensure failed: ${t.message}",
                            )
                        }
                    }
                    val stackView = XposedHelpers.getObjectField(controller, "mStackView")
                    if (stackView != null) {
                        val bubbleOverflow = XposedHelpers.getObjectField(
                            stackView,
                            "mBubbleOverflow",
                        )
                        val overflowIcon = XposedHelpers.callMethod(
                            bubbleOverflow,
                            "getIconView",
                        ) as? View
                        if (overflowIcon != null) {
                            overflowIcon.performClick()
                            XposedBridge.log(
                                "[DualQuickPanel] bubble add panel opened by back hold",
                            )
                            return@runOnBubbleMain
                        }
                    }
                    XposedBridge.log(
                        "[DualQuickPanel] bubble add panel back gesture: stack/icon unavailable",
                    )
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] bubble add panel back gesture failed: " +
                            t.stackTraceToString(),
                    )
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble back gesture dispatch failed: ${t.message}",
            )
        }
    }

    private fun bubbleOverflowHasAppBubble(controller: Any): Boolean {
        return try {
            val bubbleData = XposedHelpers.getObjectField(controller, "mBubbleData")
                ?: return false
            val overflow = XposedHelpers.callMethod(
                bubbleData,
                "getOverflowBubbles",
            ) as? List<*> ?: return false
            overflow.any { XposedHelpers.callMethod(it, "isApp") as? Boolean == true }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Called after bubble-state refreshes. If the final active bubble just
     * left (so hasBubbles() would become false), immediately expand the
     * overflow panel instead of letting the bubble bar vanish.
     */
    private fun maybeKeepOverflowAfterLastBubble(controller: Any) {
        try {
            val bubbleData = XposedHelpers.getObjectField(controller, "mBubbleData")
                ?: return
            val activeCount = (
                XposedHelpers.getObjectField(bubbleData, "mBubbles") as? List<*>
                )?.size ?: return
            val previousCount = bubbleTrackedActiveCount
            bubbleTrackedActiveCount = activeCount
            if (previousCount <= 0 || activeCount != 0) return
            if (!XposedHelpers.getBooleanField(controller, "mIsEntered")) return
            if (!bubbleOverflowHasAppBubble(controller)) return
            val positioner = XposedHelpers.getObjectField(
                controller,
                "mBubblePositioner",
            ) ?: return
            var barTop = XposedHelpers.getIntField(
                positioner,
                "mBubbleBarTopToScreenBottom",
            )
            if (barTop <= 0) {
                val screenBottom = try {
                    XposedHelpers.getIntField(
                        XposedHelpers.getObjectField(positioner, "mScreenRect"),
                        "bottom",
                    )
                } catch (_: Throwable) {
                    0
                }
                val topOnScreen = XposedHelpers.getIntField(
                    positioner,
                    "mBubbleBarTopOnScreen",
                )
                if (topOnScreen > 0 && screenBottom > topOnScreen) {
                    barTop = screenBottom - topOnScreen
                }
            }
            if (barTop <= 0) {
                val context = XposedHelpers.getObjectField(controller, "mContext") as? Context
                val metrics = context?.resources?.displayMetrics
                if (metrics != null) {
                    barTop = metrics.heightPixels - (metrics.density * 100f).toInt()
                }
            }
            if (barTop <= 0) {
                XposedBridge.log(
                    "[DualQuickPanel] bubble bar top unavailable for overflow",
                )
                return
            }
            val showingBubbleBar = try {
                XposedHelpers.callMethod(controller, "isShowingAsBubbleBar") as? Boolean
            } catch (_: Throwable) {
                null
            }
            if (showingBubbleBar == false) {
                // On phones WM Shell uses BubbleStackView, not BubbleBarLayerView.
                // Its overflow icon click handler shows the same app-add panel
                // and marks Overflow as the selected expanded bubble before the
                // controller can tear the stack window down.
                try {
                    val stackView = XposedHelpers.getObjectField(controller, "mStackView")
                    if (stackView != null) {
                        val bubbleOverflow = XposedHelpers.getObjectField(
                            stackView,
                            "mBubbleOverflow",
                        )
                        val overflowIcon = XposedHelpers.callMethod(
                            bubbleOverflow,
                            "getIconView",
                        ) as? View
                        if (overflowIcon != null) {
                            overflowIcon.performClick()
                            XposedBridge.log(
                                "[DualQuickPanel] last bubble removed; opened overflow via stack view",
                            )
                            return
                        }
                    }
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] stack overflow click failed: ${t.stackTraceToString()}",
                    )
                }
            }
            XposedBridge.log(
                "[DualQuickPanel] last bubble removed; re-expanding overflow barTop=$barTop",
            )
            // The controller tears down its layer view in the same update
            // cycle. Wait for that teardown, then recreate and expand overflow.
            val looper = Looper.myLooper()
            if (looper != null) {
                Handler(looper).postDelayed(
                    { expandOverflowWhenReady(controller, barTop, 0) },
                    120,
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] keep bubble overflow failed: " + t.stackTraceToString(),
            )
        }
    }

    private fun expandOverflowWhenReady(
        controller: Any,
        barTop: Int,
        attempt: Int,
    ) {
        try {
            if (!XposedHelpers.getBooleanField(controller, "mIsEntered")) return
            if (!bubbleOverflowHasAppBubble(controller)) return
            if (XposedHelpers.getObjectField(controller, "mLayerView") == null) {
                // Launcher can drop the bubble-bar flag together with the last
                // active bubble. Force bubble-bar mode so ensure creates a
                // BubbleBarLayerView (the overflow panel lives on that view).
                try {
                    XposedHelpers.setBooleanField(
                        controller,
                        "mLauncherHasBubbleBar",
                        true,
                    )
                } catch (_: Throwable) {
                }
                try {
                    XposedHelpers.callMethod(controller, "ensureBubbleViewsAndWindowCreated")
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] overflow ensure failed: ${t.stackTraceToString()}",
                    )
                }
            }
            if (XposedHelpers.getObjectField(controller, "mLayerView") != null) {
                XposedHelpers.callMethod(
                    controller,
                    "expandStackAndSelectBubbleFromLauncher",
                    "Overflow",
                    barTop,
                )
                XposedBridge.log(
                    "[DualQuickPanel] overflow panel kept visible after last bubble " +
                        "attempt=$attempt barMode=" +
                        runCatching {
                            XposedHelpers.callMethod(controller, "isShowingAsBubbleBar")
                        }.getOrNull(),
                )
                return
            }
            if (attempt < 20) {
                val looper = Looper.myLooper() ?: return
                Handler(looper).postDelayed(
                    { expandOverflowWhenReady(controller, barTop, attempt + 1) },
                    100,
                )
            } else {
                XposedBridge.log(
                    "[DualQuickPanel] overflow panel restore timed out",
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] overflow panel restore failed: " + t.stackTraceToString(),
            )
        }
    }

    private fun setupBubbleBridge(app: Application) {
        if (bubbleBridgeReceiver != null) return
        try {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == BubbleLauncher.ACTION_SYNC_BUBBLE_APPS) {
                        val packages = intent.getStringArrayListExtra(
                            BubbleLauncher.EXTRA_PACKAGES,
                        )?.toSet().orEmpty()
                        Handler(Looper.getMainLooper()).post {
                            syncBubbleApps(app, packages)
                        }
                        return
                    }
                    if (intent?.action != BubbleLauncher.ACTION_OPEN_APP_BUBBLE) return
                    val packageName = intent.getStringExtra(BubbleLauncher.EXTRA_PACKAGE) ?: return
                    Handler(Looper.getMainLooper()).post {
                        openAppBubble(app, packageName)
                    }
                }
            }
            bubbleBridgeReceiver = receiver
            val filter = IntentFilter().apply {
                addAction(BubbleLauncher.ACTION_OPEN_APP_BUBBLE)
                addAction(BubbleLauncher.ACTION_SYNC_BUBBLE_APPS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                app.registerReceiver(receiver, filter)
            }
            XposedBridge.log("[DualQuickPanel] bubble bridge receiver installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble bridge receiver failed: ${t.stackTraceToString()}",
            )
        }
    }

    /**
     * Mirrors the launcher's IBubbles.showAppBubble path: create/reuse the
     * app's bubble and select it, letting BubbleController run its normal
     * launch-into-bubble transition (including the bubble bar on this device).
     */
    private fun openAppBubble(context: Context, packageName: String) {
        try {
            val controller = bubbleControllerRef
            if (controller == null) {
                XposedBridge.log(
                    "[DualQuickPanel] app bubble ignored: controller not ready " +
                        "package=$packageName",
                )
                return
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent == null) {
                XposedBridge.log(
                    "[DualQuickPanel] app bubble ignored: no launcher activity " +
                        "package=$packageName",
                )
                return
            }
            launchIntent.setPackage(packageName)
            launchIntent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
            runOnBubbleMain(controller) {
                performOpenAppBubble(controller, launchIntent, packageName)
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] app bubble request failed package=$packageName: " +
                    t.stackTraceToString(),
            )
        }
    }

    /**
     * WM Shell has its own main looper (wmshell.main). Mutating bubble state
     * or starting its transition from the Android main thread makes
     * BubbleStackView touch views from the wrong thread.
     */
    private fun runOnBubbleMain(controller: Any, action: Runnable) {
        val mainExecutor = XposedHelpers.getObjectField(controller, "mMainExecutor")
            ?: throw IllegalStateException("mMainExecutor is null")
        val executor = mainExecutor as? java.util.concurrent.Executor
        if (executor != null) {
            executor.execute(action)
        } else {
            XposedHelpers.callMethod(mainExecutor, "execute", action)
        }
    }

    private fun syncBubbleApps(context: Context, packages: Set<String>) {
        try {
            val controller = bubbleControllerRef
            if (controller == null) {
                XposedBridge.log(
                    "[DualQuickPanel] bubble app sync ignored: controller not ready",
                )
                return
            }
            runOnBubbleMain(controller) {
                performSyncBubbleApps(context.applicationContext, controller, packages)
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble app sync failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun isAppBubbleForPackage(candidate: Any?, packageName: String): Boolean {
        if (candidate == null) return false
        return try {
            val isApp = XposedHelpers.callMethod(candidate, "isApp") as? Boolean ?: false
            if (!isApp) return false
            val bubblePackage = XposedHelpers.callMethod(candidate, "getPackageName") as? String
            bubblePackage == packageName
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * The page's selected apps are synchronized into BubbleData's overflow
     * list, which is what the bubble bar's + panel displays. Tapping an item
     * there promotes it into the bubble bar and opens the app. Apps that
     * already have a live bubble in the bar are left alone.
     */
    private fun performSyncBubbleApps(
        context: Context,
        controller: Any,
        requested: Set<String>,
    ) {
        try {
            val bubbleData = XposedHelpers.getObjectField(controller, "mBubbleData")
                ?: throw IllegalStateException("mBubbleData is null")
            val user = android.os.Process.myUserHandle()
            val previous = bubbleQuickPackages.toSet()
            var changed = false

            val initialOverflow = bubbleOverflowList(bubbleData)
            for (packageName in previous - requested) {
                val bubble = initialOverflow.firstOrNull {
                    isAppBubbleForPackage(it, packageName)
                } ?: continue
                val key = XposedHelpers.callMethod(bubble, "getKey") as? String ?: continue
                XposedHelpers.callMethod(bubbleData, "doRemove", 5, key)
                changed = true
            }
            bubblePendingOverflow.keys.retainAll(requested)
            bubbleQuickPackages.clear()
            bubbleQuickPackages.addAll(requested)

            val activeBubbles = bubbleActiveList(bubbleData)
            val missing = ArrayList<String>()
            for (packageName in requested) {
                if (activeBubbles.any { isAppBubbleForPackage(it, packageName) }) {
                    bubblePendingOverflow.remove(packageName)
                    continue
                }
                if (bubbleOverflowList(bubbleData).any {
                        isAppBubbleForPackage(it, packageName)
                    }
                ) {
                    bubblePendingOverflow.remove(packageName)
                    continue
                }
                if (bubblePendingOverflow.containsKey(packageName)) continue
                missing += packageName
            }

            if (missing.isNotEmpty()) {
                try {
                    XposedHelpers.callMethod(controller, "ensureBubbleViewsAndWindowCreated")
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] bubble view ensure failed: ${t.message}",
                    )
                }
            }
            for (packageName in missing) {
                val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                    ?: continue
                launchIntent.setPackage(packageName)
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                )
                val bubble = XposedHelpers.callMethod(
                    bubbleData,
                    "getOrCreateBubble",
                    launchIntent,
                    user,
                ) ?: continue
                bubblePendingOverflow[packageName] = bubble
                try {
                    // Overflow rows use the bubble's rendered icon. Preload
                    // only the shared view info (skipInflation = true), the
                    // same path SystemUI uses when restoring saved overflow.
                    val inflateMethod = bubble.javaClass.methods.firstOrNull {
                        it.name == "inflate" && it.parameterCount == 9
                    } ?: throw IllegalStateException("Bubble.inflate(...) not found")
                    inflateMethod.invoke(
                        bubble,
                        null,
                        context,
                        XposedHelpers.getObjectField(controller, "mExpandedViewManager"),
                        XposedHelpers.getObjectField(controller, "mBubbleTaskViewFactory"),
                        XposedHelpers.getObjectField(controller, "mStackView"),
                        XposedHelpers.getObjectField(controller, "mLayerView"),
                        XposedHelpers.getObjectField(controller, "mBubbleIconFactory"),
                        true,
                        XposedHelpers.getObjectField(
                            controller,
                            "mBubbleViewInfoTaskFactory",
                        ),
                    )
                    awaitOverflowBubbleReady(controller, bubbleData, packageName, bubble, 0)
                } catch (t: Throwable) {
                    bubblePendingOverflow.remove(packageName)
                    XposedBridge.log(
                        "[DualQuickPanel] bubble overflow preload failed " +
                            "package=$packageName: ${t.stackTraceToString()}",
                    )
                }
            }
            if (changed) XposedHelpers.callMethod(bubbleData, "dispatchPendingChanges")
            if (bubbleOverflowHasAppBubble(controller)) {
                try {
                    XposedHelpers.callMethod(controller, "updateBubbleViews")
                } catch (_: Throwable) {
                }
            }
            XposedBridge.log(
                "[DualQuickPanel] bubble apps synced count=${requested.size} " +
                    "removed=$changed pending=${bubblePendingOverflow.size}",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] bubble app sync action failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun bubbleOverflowList(bubbleData: Any): List<*> = (
        XposedHelpers.callMethod(bubbleData, "getOverflowBubbles") as? List<*>
        ).orEmpty().toList()

    private fun bubbleActiveList(bubbleData: Any): List<*> = (
        XposedHelpers.getObjectField(bubbleData, "mBubbles") as? List<*>
        ).orEmpty().toList()

    /**
     * Bubble.inflate() preloads its shared info (notably mBubbleIcon) on a
     * background executor. Only move the bubble into overflow once that icon
     * exists, otherwise BubbleOverflowAdapter crashes when binding its row.
     */
    private fun awaitOverflowBubbleReady(
        controller: Any,
        bubbleData: Any,
        packageName: String,
        bubble: Any,
        attempt: Int,
    ) {
        try {
            if (packageName !in bubbleQuickPackages) {
                bubblePendingOverflow.remove(packageName)
                return
            }
            if (XposedHelpers.getObjectField(bubble, "mBubbleIcon") != null) {
                bubblePendingOverflow.remove(packageName)
                if (bubbleActiveList(bubbleData).any {
                        isAppBubbleForPackage(it, packageName)
                    }
                ) {
                    return
                }
                if (bubbleOverflowList(bubbleData).any {
                        isAppBubbleForPackage(it, packageName)
                    }
                ) {
                    return
                }
                // 15 = BUBBLE_OVERFLOW_RECOVER, one of the reasons accepted by
                // BubbleData.doOverflow for placing an app bubble in overflow.
                XposedHelpers.callMethod(bubbleData, "doOverflow", 15, bubble)
                XposedHelpers.callMethod(bubbleData, "dispatchPendingChanges")
                XposedBridge.log(
                    "[DualQuickPanel] bubble app added to overflow package=$packageName",
                )
                return
            }
            if (attempt >= 60) {
                bubblePendingOverflow.remove(packageName)
                XposedBridge.log(
                    "[DualQuickPanel] bubble overflow icon timeout package=$packageName",
                )
                return
            }
            val looper = Looper.myLooper()
            if (looper == null) {
                bubblePendingOverflow.remove(packageName)
                return
            }
            Handler(looper).postDelayed(
                {
                    awaitOverflowBubbleReady(
                        controller,
                        bubbleData,
                        packageName,
                        bubble,
                        attempt + 1,
                    )
                },
                50,
            )
        } catch (t: Throwable) {
            bubblePendingOverflow.remove(packageName)
            XposedBridge.log(
                "[DualQuickPanel] bubble overflow await failed " +
                    "package=$packageName: ${t.message}",
            )
        }
    }

    private fun performOpenAppBubble(
        controller: Any,
        launchIntent: Intent,
        packageName: String,
    ) {
        try {
            // Android 17 dropped BubbleData.getOrCreateBubble(Intent, UserHandle).
            // BubbleController now owns the app-bubble launch path and builds
            // the Bubble/TaskInfo binding for us.
            val hasModernIntentApi = controller.javaClass.methods.any {
                it.name == "expandStackAndSelectBubble" &&
                    it.parameterTypes.size == 4 &&
                    it.parameterTypes[0] == Intent::class.java
            }
            if (hasModernIntentApi) {
                XposedHelpers.callMethod(
                    controller,
                    "expandStackAndSelectBubble",
                    launchIntent,
                    android.os.Process.myUserHandle(),
                    null,
                    null,
                )
                XposedBridge.log(
                    "[DualQuickPanel] app bubble requested (Android 17 API) package=$packageName",
                )
                return
            }
            val bubbleData = XposedHelpers.getObjectField(controller, "mBubbleData")
                ?: throw IllegalStateException("mBubbleData is null")
            val bubble = XposedHelpers.callMethod(
                bubbleData,
                "getOrCreateBubble",
                launchIntent,
                android.os.Process.myUserHandle(),
            ) ?: throw IllegalStateException("getOrCreateBubble returned null")
            XposedHelpers.callMethod(
                controller,
                "expandStackAndSelectAppBubble",
                bubble,
                null,
                null,
            )
            XposedBridge.log(
                "[DualQuickPanel] app bubble requested package=$packageName",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] app bubble action failed package=$packageName: " +
                    t.stackTraceToString(),
            )
        }
    }

    /**
 * The legacy StatusBarSignalPolicy still owns the VPN slot and always
     * reports its live state, ignoring icon_blacklist. Hide it explicitly in
     * the posted update lambda, and re-run that lambda when the blacklist
     * changes so toggling VPN is immediate.
     */
    private fun hookLegacyVpnStatusIcon() {
        val policyClass = XposedHelpers.findClass(
            "com.android.systemui.statusbar.phone.StatusBarSignalPolicy",
            classLoader,
        )
        try {
            val runnableNames = listOf(
                "com.android.systemui.statusbar.phone.StatusBarSignalPolicy\$\$0",
                "com.android.systemui.statusbar.phone.StatusBarSignalPolicy\$\$ExternalSyntheticLambda0",
                "com.android.systemui.statusbar.phone.StatusBarSignalPolicy\$\$ExternalSyntheticLambda1",
            )
            for (runnableName in runnableNames) {
                val runnableClass = XposedHelpers.findClassIfExists(runnableName, classLoader) ?: continue
                XposedBridge.hookAllMethods(runnableClass, "run", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            var policy: Any? = null
                            for (f in param.thisObject.javaClass.declaredFields) {
                                try {
                                    f.isAccessible = true
                                    val v = f.get(param.thisObject)
                                    if (v != null && v.javaClass.name.endsWith("StatusBarSignalPolicy")) { policy = v; break }
                                } catch (_: Throwable) {}
                            }
                            policy ?: return
                            val context = XposedHelpers.getObjectField(policy, "mContext") as? Context ?: return
                            if (!isVpnIconHidden(context)) return
                            val controller = XposedHelpers.getObjectField(policy, "mIconController")
                            val slot = XposedHelpers.getObjectField(policy, "mSlotVpn") as? String ?: return
                            XposedHelpers.callMethod(controller, "setIconVisibility", slot, false)
                        } catch (_: Throwable) {}
                    }
                })
            }
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] VPN update lambda hook failed: ${t.stackTraceToString()}")
        }
        XposedHelpers.findAndHookMethod(
            policyClass,
            "onTuningChanged",
            String::class.java,
            String::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.args.firstOrNull() != StatusBarIconSettings.KEY_ICON_HIDE_LIST) return
                    try {
                        XposedHelpers.callMethod(param.thisObject, "onStateChanged")
                    } catch (t: Throwable) {
                        XposedBridge.log("[DualQuickPanel] VPN visibility refresh failed: $t")
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] legacy VPN status icon hook installed")
    }

    /**
     * The new SystemStatusIcons blocklist is an empty interactor on this
     * build. Inject the VPN slot into the backing Compose state so derived
     * icon lists update immediately when the VPN option changes.
     */
    private fun hookSystemStatusIconBlocklist() {
        val viewModelClass = try {
            XposedHelpers.findClass(
                "com.android.systemui.statusbar.systemstatusicons.ui.viewmodel.SystemStatusIconsViewModelImpl",
                classLoader,
            )
        } catch (_: Throwable) {
            return
        }
        val names = listOf("getBlockedSlots", "getHiddenSlots")
        for (methodName in names) XposedBridge.hookAllMethods(
            viewModelClass,
            methodName,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val host = param.thisObject
                    val added = synchronized(vpnBlockedSlotHosts) {
                        if (vpnBlockedSlotHosts.none { it === host }) {
                            vpnBlockedSlotHosts.add(host)
                            true
                        } else {
                            false
                        }
                    }
                    if (added) {
                        Handler(Looper.getMainLooper()).post {
                            applyVpnBlockedSlotToHosts()
                        }
                    }
                    val context = appContextRef ?: return
                    if (!isVpnIconHidden(context)) return
                    // 不同 SystemUI 版本可能返回 Set，也可能返回 StateFlow；只改 Set。
                    val original = param.result as? Set<*> ?: return
                    val updated = LinkedHashSet<Any?>()
                    updated.addAll(original)
                    updated.add("vpn")
                    param.result = updated
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] system status icon blocklist hook installed (blockedSlots/hiddenSlots)")
    }

    private fun applyVpnBlockedSlotToHosts() {
        val context = appContextRef ?: return
        val hidden = isVpnIconHidden(context)
        val hosts = synchronized(vpnBlockedSlotHosts) {
            vpnBlockedSlotHosts.toList()
        }
        for (host in hosts) {
            try {
                val delegate = XposedHelpers.getObjectField(host, "blockedSlots\$delegate")
                val state = XposedHelpers.getObjectField(delegate, "\$internalState")
                val current = (XposedHelpers.callMethod(state, "getValue") as? Set<*>)
                    ?.mapNotNull { it as? String }
                    ?.toMutableSet()
                    ?: mutableSetOf()
                val changed = if (hidden) {
                    current.add("vpn")
                } else {
                    current.remove("vpn")
                }
                if (changed) {
                    XposedHelpers.callMethod(state, "setValue", current)
                }
            } catch (t: Throwable) {
                XposedBridge.log("[DualQuickPanel] VPN blocked-slot update failed: $t")
            }
        }
    }

    private fun hookContainerConfig() {
        val factory = XposedHelpers.findClass(
            "com.android.systemui.scene.SceneContainerFrameworkModule_Companion_ContainerConfigFactory",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            factory,
            "containerConfig",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val config = param.result ?: return
                    try {
                        val overlays = XposedHelpers.findClass(
                            "com.android.systemui.scene.shared.model.Overlays",
                            classLoader,
                        )
                        val notifications = XposedHelpers.getStaticObjectField(
                            overlays,
                            "NotificationsShade",
                        )
                        val quickSettings = XposedHelpers.getStaticObjectField(
                            overlays,
                            "QuickSettingsShade",
                        )
                        val old = XposedHelpers.getObjectField(config, "overlayKeys")
                            as? List<*> ?: emptyList<Any?>()
                        val merged = ArrayList<Any?>(old.size + 2)
                        if (!old.contains(notifications)) merged.add(notifications)
                        if (!old.contains(quickSettings)) merged.add(quickSettings)
                        merged.addAll(old)
                        XposedHelpers.setObjectField(config, "overlayKeys", merged)
                        XposedBridge.log("[DualQuickPanel] Dual Shade overlays registered")
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] overlay registration failed: ${t.stackTraceToString()}",
                        )
                    }
                }
            },
        )
        configHookInstalled = true
    }

    /**
     * ShadeColors.shadePanel supplies the large rounded background card behind
     * the notification panel and the quick settings panel. Notification cards
     * and tile backgrounds use their own colors and are not touched here.
     */
    private fun hookShadePanelBackground() {
        val colorsClass = XposedHelpers.findClass(
            "com.android.systemui.shade.ui.ShadeColors",
            classLoader,
        )
        XposedHelpers.findAndHookMethod(
            colorsClass,
            "shadePanel",
            Context::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val context = param.args.firstOrNull() as? Context ?: return
                    try {
                        if (transparentShadePanel) noteShadeVisible()
                        if (transparentShadePanel) refreshShadeForeground()
                        if (transparentShadePanel) {
                            param.result = Color.TRANSPARENT
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] shade panel color hook failed: $t",
                        )
                    }
                }
            },
        )
        XposedBridge.log("[DualQuickPanel] shade panel background hook installed")
    }

    /**
     * The notification pane paints its own rounded backdrop through
     * NotificationsKt$NestedScrollingNotificationPanel$7$3$1.invoke()
     * (the animatedBackground color = AndroidColorScheme.surfaceEffect0).
     * It is the lower rounded mask visible in the merged single-shade style
     * after the outer shade backdrop has been removed. Keep notification
     * cards and QS tile backgrounds untouched; only that one lambda's color
     * is overridden to transparent while the shared setting is on.
     */
    private fun hookNotificationScrimBackground() {
        val composeColorClass = XposedHelpers.findClass(
            "androidx.compose.ui.graphics.Color",
            classLoader,
        )
        // Color is a Kotlin value class; the background lambda returns its boxed
        // wrapper object, not a raw Long. Find box-impl(long) without relying
        // on the mangled JVM name.
        val boxMethod = composeColorClass.declaredMethods.firstOrNull {
            Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                it.returnType == composeColorClass
        } ?: error("Compose Color.box-impl(long) not found")
        val transparentColor = boxMethod.invoke(null, 0L)
        val candidateClasses = listOf(
            "com.android.systemui.notifications.ui.composable.NotificationsKt\$NestedScrollingNotificationPanel\$7\$3\$1",
            "com.android.systemui.notifications.ui.composable.NotificationsKt\$NestedScrollingNotificationPanel\$7\$2\$5\$1",
            "com.android.systemui.notifications.ui.composable.NotificationsKt\$NestedScrollingNotificationPanel\$7\$2\$6\$1",
            "com.android.systemui.notifications.ui.composable.NotificationsKt\$NestedScrollingNotificationPanel\$8\$3\$1",
            "com.android.systemui.notifications.ui.composable.NotificationsKt\$NestedScrollingNotificationPanel\$8\$3\$2",
            "com.android.systemui.notifications.ui.composable.NotificationsKt\$NestedScrollingNotificationPanel\$8\$3\$3",
        ).mapNotNull { XposedHelpers.findClassIfExists(it, classLoader) }
        var scrimHooks = 0
        for (lambdaClass in candidateClasses) scrimHooks += XposedBridge.hookAllMethods(
            lambdaClass,
            "invoke",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    if ((param.method as? java.lang.reflect.Method)?.returnType != composeColorClass) return
                    if (transparentShadePanel) noteShadeVisible()
                    if (transparentShadePanel) refreshShadeForeground()
                    if (transparentShadePanel) param.result = transparentColor
                }
            },
        ).size
        if (scrimHooks == 0) error("no notification background lambda candidate found")
        XposedBridge.log("[DualQuickPanel] notification scrim background hook installed candidates=${candidateClasses.size}")
    }

    /**
     * With the panel backdrops removed, the old dark-on-light foregrounds
     * become hard to read over arbitrary blurred wallpaper/apps. Only the
     * foregrounds that are no longer backed by a surface are adjusted here:
     * the shade header, notification section headers, the build-number text,
     * the page-indicator dots and the bare QS edit/tool icons. Cards, tiles
     * and notification content keep their own colors.
     */
    private fun hookShadeContrast() {
        try {
            val darkTheme = XposedHelpers.findClass(
                "androidx.compose.foundation.DarkThemeKt",
                classLoader,
            )
            val composer = XposedHelpers.findClass(
                "androidx.compose.runtime.Composer",
                classLoader,
            )
            val stateKt = XposedHelpers.findClass(
                "androidx.compose.runtime.SnapshotStateKt",
                classLoader,
            )
            headerForegroundState = XposedHelpers.callStaticMethod(
                stateKt,
                "mutableStateOf\$default",
                false,
                null,
                2,
                null,
            )
            XposedHelpers.findAndHookMethod(
                darkTheme,
                "isSystemInDarkTheme",
                composer,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        if (!transparentShadePanel) return
                        refreshShadeForeground()
                        if (!isShadeHeaderStack()) return
                        observeHeaderForegroundState()
                        param.result = shadeForegroundLight
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] shade header contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade header contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val buildNumber = XposedHelpers.findClass(
                "com.android.systemui.development.ui.compose.BuildNumberKt",
                classLoader,
            )
            var count = 0
            buildNumber.declaredMethods
                .filter {
                    it.name.contains("BuildNumber") &&
                        it.parameterTypes.any { type -> type == Long::class.javaPrimitiveType }
                }
                .forEach { method ->
                    count++
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (!transparentShadePanel) return
                            refreshShadeForeground()
                            observeHeaderForegroundState()
                            val index = param.args.indexOfFirst { it is Long }
                            if (index >= 0) {
                                param.args[index] = if (shadeForegroundLight) {
                                    WHITE_COMPOSE
                                } else {
                                    BLACK_COMPOSE
                                }
                            }
                            // The 7-argument overload passes a default mask for the
                            // color parameter. Clearing it stops Compose from
                            // recomputing the default onSurface color and dropping
                            // the override in the dual-QS call site.
                            if (param.args.size == 7 && param.args[6] is Int) {
                                param.args[6] = 0
                            }
                        }
                    })
                }
            XposedBridge.log(
                "[DualQuickPanel] build-number contrast hook installed ($count methods)",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] build-number contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val header = XposedHelpers.findClass(
                "com.android.systemui.statusbar.notification.stack.SectionHeaderView",
                classLoader,
            )
            XposedHelpers.findAndHookMethod(
                header,
                "onFinishInflate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        rememberSectionHeader(view)
                    }
                },
            )
            try {
                XposedHelpers.findAndHookMethod(
                    "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                    classLoader,
                    "updateDecorViews",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (transparentShadePanel) reapplyContrastViews()
                        }
                    },
                )
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] updateDecorViews contrast hook unavailable: ${t.message}",
                )
            }
            XposedBridge.log("[DualQuickPanel] section-header contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] section-header contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val indicator = XposedHelpers.findClass(
                "com.android.systemui.qs.PageIndicator",
                classLoader,
            )
            val recolor = object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    synchronized(pageIndicators) {
                        pageIndicators[view] = Unit
                    }
                    applyPageIndicator(view)
                }
            }
            XposedBridge.hookAllConstructors(indicator, recolor)
            XposedBridge.hookAllMethods(indicator, "setNumPages", recolor)
            XposedBridge.log("[DualQuickPanel] page-indicator contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] page-indicator contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val carrierGroup = XposedHelpers.findClass(
                "com.android.systemui.statusbar.pipeline.mobile.ui.view." +
                    "ModernShadeCarrierGroupMobileView\$Companion",
                classLoader,
            )
            XposedBridge.hookAllMethods(
                carrierGroup,
                "constructAndBind",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        val view = param.result as? View ?: return
                        rememberContrastTree(view)
                        view.post { reapplyContrastViews() }
                        view.postDelayed({ reapplyContrastViews() }, 250L)
                        view.postDelayed({ reapplyContrastViews() }, 800L)
                        view.postDelayed({ reapplyContrastViews() }, 1800L)
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] shade carrier-group contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] shade carrier-group contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val tileDefaults = XposedHelpers.findClass(
                "com.android.systemui.qs.panels.ui.compose.infinitegrid.TileDefaults",
                classLoader,
            )
            val tileColorsClass = XposedHelpers.findClass(
                "com.android.systemui.qs.panels.ui.compose.infinitegrid.TileColors",
                classLoader,
            )
            val tileColorsCtor = tileColorsClass.getConstructor(
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
            )
            XposedBridge.hookAllMethods(
                tileDefaults,
                "getColorForState",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        if (!transparentShadePanel) return
                        refreshShadeForeground()
                        observeHeaderForegroundState()
                    }

                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        if (!transparentShadePanel) return
                        val original = param.result ?: return
                        try {
                            val tileUiState = param.args.getOrNull(0) ?: return
                            val visualState = XposedHelpers.getIntField(
                                tileUiState,
                                "visualState",
                            )
                            // getColorForState uses visualState 1 for inactive
                            // and 2 for active; the other value is unavailable.
                            if (visualState == 1 || visualState == 2) return
                            val background = XposedHelpers.getLongField(original, "background")
                            val iconBackground = XposedHelpers.getLongField(
                                original,
                                "iconBackground",
                            )
                            val primary = if (shadeForegroundLight) {
                                0xCCFFFFFF00000000uL.toLong()
                            } else {
                                0xCC00000000000000uL.toLong()
                            }
                            val secondary = if (shadeForegroundLight) {
                                0xA6FFFFFF00000000uL.toLong()
                            } else {
                                0xA600000000000000uL.toLong()
                            }
                            param.result = tileColorsCtor.newInstance(
                                background,
                                iconBackground,
                                primary,
                                secondary,
                                primary,
                            )
                        } catch (t: Throwable) {
                            if (!loggedUnavailableTileFailure) {
                                loggedUnavailableTileFailure = true
                                XposedBridge.log(
                                    "[DualQuickPanel] unavailable-tile contrast failed: $t",
                                )
                            }
                        }
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] unavailable-tile contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] unavailable-tile contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val toolbar = XposedHelpers.findClass(
                "com.android.systemui.qs.panels.ui.compose.toolbar.ToolbarKt",
                classLoader,
            )
            var count = 0
            toolbar.declaredMethods
                .filter {
                    it.name.contains("ToolbarIcon") &&
                        it.parameterTypes.any { type -> type == Long::class.javaPrimitiveType }
                }
                .forEach { method ->
                    count++
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (!transparentShadePanel) return
                            refreshShadeForeground()
                            // The merged layout's toolbar buttons have their own
                            // tonal pill; only the bare dual-QS toolbar is recolored.
                            if (!dualShadeOn) return
                            observeHeaderForegroundState()
                            val index = param.args.indexOfFirst { it is Long }
                            if (index >= 0) {
                                param.args[index] = if (shadeForegroundLight) {
                                    WHITE_COMPOSE
                                } else {
                                    BLACK_COMPOSE
                                }
                            }
                        }
                    })
                }
            XposedBridge.log(
                "[DualQuickPanel] dual-QS toolbar contrast hook installed ($count methods)",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] dual-QS toolbar contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val carrier = XposedHelpers.findClass(
                "com.android.systemui.shade.carrier.ShadeCarrier",
                classLoader,
            )
            val recolor = object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    rememberContrastTree(view)
                    view.post { reapplyContrastViews() }
                }
            }
            XposedBridge.hookAllMethods(carrier, "onFinishInflate", recolor)
            XposedBridge.hookAllMethods(carrier, "updateState", recolor)
            val group = XposedHelpers.findClass(
                "com.android.systemui.shade.carrier.ShadeCarrierGroup",
                classLoader,
            )
            XposedBridge.hookAllMethods(group, "onFinishInflate", recolor)
            XposedBridge.log("[DualQuickPanel] legacy shade-carrier contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] legacy shade-carrier contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
        try {
            val contentColor = XposedHelpers.findClass(
                "androidx.compose.material3.ContentColorKt",
                classLoader,
            )
            val localContentColor = XposedHelpers.getStaticObjectField(
                contentColor,
                "LocalContentColor",
            )
            val providable = XposedHelpers.findClass(
                "androidx.compose.runtime.ProvidableCompositionLocal",
                classLoader,
            )
            val colorClass = XposedHelpers.findClass(
                "androidx.compose.ui.graphics.Color",
                classLoader,
            )
            val colorValueField = colorClass.getDeclaredField("value").apply {
                isAccessible = true
            }
            XposedHelpers.findAndHookMethod(
                providable,
                "provides",
                Any::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        try {
                            if (param.thisObject !== localContentColor || !transparentShadePanel) return
                            if (!isContentColorTargetStack()) {
                                return
                            }
                            refreshShadeForeground()
                            observeHeaderForegroundState()
                            val provided = param.result ?: return
                            // The Color box here was created specifically for this
                            // provides() call, so updating its inline value is safe.
                            val colorBox = XposedHelpers.getObjectField(provided, "providedValue")
                            colorValueField.setLong(
                                colorBox,
                                if (shadeForegroundLight) WHITE_COMPOSE else BLACK_COMPOSE,
                            )
                        } catch (t: Throwable) {
                            if (!loggedEditButtonFailure) {
                                loggedEditButtonFailure = true
                                XposedBridge.log(
                                    "[DualQuickPanel] QS edit-button contrast failed: $t",
                                )
                            }
                        }
                    }
                },
            )
            XposedBridge.log("[DualQuickPanel] QS edit-button contrast hook installed")
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] QS edit-button contrast hook unavailable: ${t.stackTraceToString()}",
            )
        }
        try {
            val textKt = XposedHelpers.findClass(
                "androidx.compose.material3.TextKt",
                classLoader,
            )
            var count = 0
            textKt.declaredMethods
                .filter { method ->
                    val firstType = method.parameterTypes[0]
                    method.name.contains("Text") &&
                        method.parameterTypes.size >= 9 &&
                        (firstType == String::class.java ||
                            firstType.name == "androidx.compose.ui.text.AnnotatedString") &&
                        method.parameterTypes[2] == Long::class.javaPrimitiveType
                }
                .forEach { method ->
                    count++
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: XC_MethodHook.MethodHookParam) {
                            if (!transparentShadePanel) return
                            if (!isComposeStack(
                                    "com.android.systemui.qs.panels.ui.compose.toolbar.SecurityInfoKt",
                                ) &&
                                !isCarrierTextStack() &&
                                !isBuildNumberTextStack()
                            ) {
                                return
                            }
                            refreshShadeForeground()
                            observeHeaderForegroundState()
                            param.args[2] = if (shadeForegroundLight) {
                                WHITE_COMPOSE
                            } else {
                                BLACK_COMPOSE
                            }
                            // Text has a defaulted color parameter as well. Clear
                            // its default bit so Material3 does not replace our
                            // explicit color with LocalContentColor again.
                            val lastIndex = param.args.lastIndex
                            if (param.args[lastIndex] is Int) {
                                param.args[lastIndex] =
                                    (param.args[lastIndex] as Int) and 4.inv()
                            }
                            // Mark the color argument as changed, otherwise a
                            // restartable Text group may skip execution and keep
                            // the previously drawn (dark) text.
                            val changedIndex = lastIndex - 2
                            if (param.args[changedIndex] is Int) {
                                param.args[changedIndex] =
                                    (param.args[changedIndex] as Int) or 0x180
                            }
                        }
                    })
                }
            XposedBridge.log(
                "[DualQuickPanel] toolbar/carrier text contrast hook installed ($count methods)",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] toolbar/carrier text contrast hook unavailable: " +
                    t.stackTraceToString(),
            )
        }
    }

    private fun isShadeHeaderStack(): Boolean {
        return isComposeStack("com.android.systemui.shade.ui.composable.ShadeHeaderKt")
    }

    private fun isContentColorTargetStack(): Boolean {
        return isComposeStack(
            "com.android.systemui.qs.panels.ui.compose.toolbar.EditModeButtonKt",
        ) || isComposeStack(
            "com.android.systemui.qs.panels.ui.compose.toolbar.SecurityInfoKt",
        )
    }

    private fun isCarrierTextStack(): Boolean {
        return Thread.currentThread().stackTrace.any {
            it.className.startsWith(
                "com.android.systemui.shade.ui.composable.ShadeHeaderKt",
            ) && it.methodName.contains("CarrierText")
        }
    }

    private fun isBuildNumberTextStack(): Boolean {
        return isComposeStack(
            "com.android.systemui.development.ui.compose.BuildNumberKt",
        )
    }

    private fun isComposeStack(classNamePrefix: String): Boolean {
        return Thread.currentThread().stackTrace.any {
            it.className.startsWith(classNamePrefix)
        }
    }

    /**
     * Reading the snapshot state from inside a composable subscribes that
     * composable to it. Publishing a new foreground therefore invalidates the
     * shade-header color scopes even when the shade is already open.
     */
    private fun observeHeaderForegroundState() {
        try {
            headerForegroundState?.let { XposedHelpers.callMethod(it, "getValue") }
        } catch (t: Throwable) {
            if (!loggedHeaderStateFailure) {
                loggedHeaderStateFailure = true
                XposedBridge.log("[DualQuickPanel] header state read failed: $t")
            }
        }
    }

    private fun publishHeaderForegroundState(light: Boolean) {
        val state = headerForegroundState ?: return
        try {
            val current = XposedHelpers.callMethod(state, "getValue") as? Boolean
            if (current != light) {
                XposedHelpers.callMethod(state, "setValue", light)
            }
        } catch (t: Throwable) {
            if (!loggedHeaderStateFailure) {
                loggedHeaderStateFailure = true
                XposedBridge.log("[DualQuickPanel] header state write failed: $t")
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    XposedHelpers.callMethod(state, "setValue", light)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun rememberSectionHeader(view: View) {
        try {
            val label = XposedHelpers.getObjectField(view, "mLabelView") as? TextView ?: return
            val button = XposedHelpers.getObjectField(view, "mClearAllButton") as? ImageView
            synchronized(sectionLabels) {
                if (!sectionLabels.containsKey(label)) {
                    sectionLabels[label] = label.currentTextColor
                }
                if (button != null && !sectionButtons.containsKey(button)) {
                    sectionButtons[button] = button.imageTintList
                }
            }
            applySectionHeader(label, button)
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] section header capture failed: $t")
        }
    }

    private fun rememberContrastTree(view: View) {
        try {
            if (view is TextView) {
                synchronized(sectionLabels) {
                    if (!sectionLabels.containsKey(view)) {
                        sectionLabels[view] = view.currentTextColor
                    }
                }
            } else if (view is ImageView) {
                synchronized(sectionButtons) {
                    if (!sectionButtons.containsKey(view)) {
                        sectionButtons[view] = view.imageTintList
                    }
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    rememberContrastTree(view.getChildAt(index))
                }
            }
            reapplyContrastViews()
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] contrast view-tree capture failed: $t")
        }
    }

    private fun applySectionHeader(label: TextView, button: ImageView?) {
        val chosen = if (transparentShadePanel) shadeForegroundColor() else null
        synchronized(sectionLabels) {
            val original = sectionLabels[label] ?: label.currentTextColor
            label.setTextColor(chosen ?: original)
        }
        if (button != null) {
            synchronized(sectionButtons) {
                val original = sectionButtons[button]
                val tint = if (chosen != null) ColorStateList.valueOf(chosen) else original
                button.imageTintList = tint
            }
        }
    }

    private fun applyPageIndicator(view: View) {
        val base = try {
            XposedHelpers.getObjectField(view, "mTint") as? ColorStateList
        } catch (_: Throwable) {
            null
        }
        val tint = if (transparentShadePanel) {
            ColorStateList.valueOf(shadeForegroundColor())
        } else {
            base
        } ?: return
        val group = view as? ViewGroup ?: return
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index) as? ImageView ?: continue
            child.imageTintList = tint
        }
    }

    private fun reapplyContrastViews() {
        try {
            val labels = synchronized(sectionLabels) {
                sectionLabels.entries.map { it.key to it.value }
            }
            for ((label, original) in labels) {
                val chosen = if (transparentShadePanel) shadeForegroundColor() else original
                label.setTextColor(chosen)
            }
            val buttons = synchronized(sectionButtons) {
                sectionButtons.entries.map { it.key to it.value }
            }
            for ((button, original) in buttons) {
                val tint = if (transparentShadePanel) {
                    ColorStateList.valueOf(shadeForegroundColor())
                } else {
                    original
                }
                button.imageTintList = tint
            }
            val indicators = synchronized(pageIndicators) {
                pageIndicators.keys.toList()
            }
            for (indicator in indicators) applyPageIndicator(indicator)
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] reapply contrast failed: $t")
        }
    }

    private fun shadeForegroundColor(): Int =
        if (shadeForegroundLight) Color.WHITE else Color.BLACK

    private fun setupShadeContrast(app: Application) {
        appContextRef = app.applicationContext
        homePackage = try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            app.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        } catch (_: Throwable) {
            null
        }
        refreshWallpaperLight(app)
        try {
            val wallpaperManager = WallpaperManager.getInstance(app)
            val listener = object : WallpaperManager.OnColorsChangedListener {
                override fun onColorsChanged(colors: WallpaperColors?, which: Int) {
                    refreshWallpaperLight(app)
                    refreshShadeForeground(force = true)
                    reapplyContrastViews()
                }
            }
            wallpaperManager.addOnColorsChangedListener(
                listener,
                Handler(Looper.getMainLooper()),
            )
            wallpaperListener = listener
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] wallpaper contrast listener failed: $t")
        }
        if (foregroundTicker == null) {
            val handler = Handler(Looper.getMainLooper())
            foregroundHandler = handler
            val ticker = object : Runnable {
                override fun run() {
                    refreshShadeForeground()
                    handler.postDelayed(this, 500L)
                }
            }
            foregroundTicker = ticker
            handler.postDelayed(ticker, 500L)
        }
        refreshShadeForeground(force = true)
    }

    private fun refreshWallpaperLight(app: Application) {
        try {
            val manager = WallpaperManager.getInstance(app)
            val drawable = manager.drawable
            if (drawable != null) {
                val size = 32
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
                var sum = 0.0
                var count = 0
                for (y in 0 until size step 2) {
                    for (x in 0 until size step 2) {
                        val pixel = bitmap.getPixel(x, y)
                        val alpha = (pixel ushr 24) and 0xff
                        if (alpha < 24) continue
                        val red = ((pixel shr 16) and 0xff) / 255.0
                        val green = ((pixel shr 8) and 0xff) / 255.0
                        val blue = (pixel and 0xff) / 255.0
                        sum += 0.2126 * red + 0.7152 * green + 0.0722 * blue
                        count++
                    }
                }
                bitmap.recycle()
                if (count > 0) {
                    wallpaperLightBackground = (sum / count) >= 0.5
                    XposedBridge.log(
                        "[DualQuickPanel] wallpaper avg luminance=" +
                            "%.2f".format(sum / count) +
                            " light=${wallpaperLightBackground}",
                    )
                    return
                }
            }
            val colors = manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            val candidates = listOfNotNull(
                colors?.primaryColor,
                colors?.secondaryColor,
                colors?.tertiaryColor,
            )
            if (candidates.isNotEmpty()) {
                var sum = 0.0
                for (color in candidates) {
                    val red = color.red().toDouble()
                    val green = color.green().toDouble()
                    val blue = color.blue().toDouble()
                    sum += 0.2126 * red + 0.7152 * green + 0.0722 * blue
                }
                wallpaperLightBackground = (sum / candidates.size) >= 0.5
            }
        } catch (t: Throwable) {
            XposedBridge.log("[DualQuickPanel] wallpaper luminance failed: $t")
        }
    }

    private fun refreshShadeForeground(force: Boolean = false) {
        val app = appContextRef ?: return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastForegroundCheck < 300L) return
        lastForegroundCheck = now
        val previous = shadeForegroundLight
        dualShadeOn = try {
            Settings.Secure.getInt(app.contentResolver, SETTING_DUAL_SHADE, 0) == 1
        } catch (_: Throwable) {
            false
        }
        if (!transparentShadePanel) {
            shadeForegroundLight = false
            return
        }
        val night = (app.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val keyguard = try {
            (app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
                ?.isKeyguardLocked == true
        } catch (_: Throwable) {
            false
        }
        val keyguardChanged = lastKeyguardForSample != null &&
            lastKeyguardForSample != keyguard
        lastKeyguardForSample = keyguard
        if (keyguardChanged) {
            // Lock/unlock changes the backdrop under an already-open shade
            // (e.g. lock-screen wallpaper -> unlocked chat wallpaper). Start
            // a fresh sampling window instead of keeping the previous value.
            measuredBackgroundLight = null
            lastShadeSeenAt = now
            lastSampleAttemptAt = 0L
        }
        var launcher = false
        var topPackage: String? = null
        var taskNight = night
        if (!keyguard) {
            try {
                val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val task = activityManager?.getRunningTasks(1)?.firstOrNull()
                topPackage = task?.topActivity?.packageName
                launcher = topPackage != null && topPackage == homePackage
                if (task != null) {
                    try {
                        val configuration = XposedHelpers.getObjectField(task, "configuration")
                            as? Configuration
                        if (configuration != null) {
                            taskNight = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                                Configuration.UI_MODE_NIGHT_YES
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (t: Throwable) {
                if (!loggedTaskLookupFailure) {
                    loggedTaskLookupFailure = true
                    XposedBridge.log("[DualQuickPanel] top-task lookup failed: $t")
                }
            }
        }
        val heuristicLight = if (keyguard || launcher) {
            !wallpaperLightBackground
        } else {
            taskNight
        }
        val measured = measuredBackgroundLight
        shadeForegroundLight = if (measured != null) !measured else heuristicLight
        val decisionKey = "$keyguard|$launcher|$taskNight|$topPackage|" +
            "$wallpaperLightBackground|$transparentShadePanel|$dualShadeOn|$measured"
        if (previous != shadeForegroundLight || decisionKey != lastForegroundDecisionKey) {
            lastForegroundDecisionKey = decisionKey
            XposedBridge.log(
                "[DualQuickPanel] shade foreground -> " +
                    "${if (shadeForegroundLight) "light" else "dark"} " +
                    "(keyguard=$keyguard launcher=$launcher night=$night taskNight=$taskNight " +
                    "top=$topPackage " +
                    "wallpaperLight=$wallpaperLightBackground dual=$dualShadeOn " +
                    "heuristicLight=$heuristicLight measuredBackgroundLight=$measured)",
            )
        }
        publishHeaderForegroundState(shadeForegroundLight)
        if (previous != shadeForegroundLight) {
            reapplyContrastViews()
        }
        maybeSampleBackground()
    }

    private fun noteShadeVisible() {
        if (!transparentShadePanel) return
        val now = SystemClock.uptimeMillis()
        lastShadeSeenAt = now
        maybeSampleBackground()
    }

    /**
     * A large screenshot behind the shade is a better signal than the app's
     * uiMode: chat wallpapers and media apps can be dark even in a light
     * themed app. The left/right edge strips stay outside the rounded cards
     * and the header/footer chips, so their average follows the blurred
     * backdrop without being biased by our own light cards.
     */
    private fun maybeSampleBackground() {
        if (!transparentShadePanel) return
        val now = SystemClock.uptimeMillis()
        if (now - lastShadeSeenAt > 3500L) return
        if (now - lastShadeSeenAt < 800L) return
        if (now - lastSampleAttemptAt < 450L) return
        if (!samplingInProgress.compareAndSet(false, true)) return
        lastSampleAttemptAt = now
        Thread({
            try {
                val bitmap = captureDisplayForLuminance()
                if (bitmap != null) {
                    val average = averageEdgeLuminance(bitmap)
                    bitmap.recycle()
                    // WCAG relative luminance: the midpoint where black and
                    // white have equal contrast is ~0.179, not sRGB 0.5.
                    val light = average >= 0.179
                    Handler(Looper.getMainLooper()).post {
                        measuredBackgroundLight = light
                        if (!loggedSampleResult) {
                            loggedSampleResult = true
                            XposedBridge.log(
                                "[DualQuickPanel] sampled backdrop relative luminance=" +
                                    "%.3f".format(average) +
                                    " light=$light",
                            )
                        }
                        refreshShadeForeground(force = true)
                    }
                }
            } catch (t: Throwable) {
                if (!loggedSampleError) {
                    loggedSampleError = true
                    XposedBridge.log(
                        "[DualQuickPanel] backdrop luminance capture failed: " +
                            t.stackTraceToString(),
                    )
                }
            } finally {
                samplingInProgress.set(false)
            }
        }, "PPT-BackdropLuminance").apply { isDaemon = true }.start()
    }

    private fun captureDisplayForLuminance(): Bitmap? {
        var capture = imageCaptureInstance
        var method = captureDisplayMethod
        if (capture == null || method == null) {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val binder = serviceManager.getMethod("getService", String::class.java)
                .invoke(null, "window") as IBinder
            val iwmClass = Class.forName("android.view.IWindowManager")
            val iwm = Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            val dispatchersClass = Class.forName(
                "kotlinx.coroutines.Dispatchers",
                true,
                classLoader,
            )
            val dispatcher = dispatchersClass.getField("Default").get(null)
            val captureClass = Class.forName(
                "com.android.systemui.screenshot.ImageCaptureImpl",
                true,
                classLoader,
            )
            val ctor = captureClass.getConstructor(
                iwmClass,
                Class.forName(
                    "kotlinx.coroutines.CoroutineDispatcher",
                    true,
                    classLoader,
                ),
            )
            capture = ctor.newInstance(iwm, dispatcher)
            method = captureClass.getMethod(
                "captureDisplay",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Rect::class.java,
            )
            imageCaptureInstance = capture
            captureDisplayMethod = method
        }
        val raw = method.invoke(capture, 0, 0, null) as? Bitmap ?: return null
        if (raw.config == Bitmap.Config.HARDWARE) {
            val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
            raw.recycle()
            return copy
        }
        return raw
    }

    private fun averageEdgeLuminance(bitmap: Bitmap): Double {
        val width = bitmap.width
        val height = bitmap.height
        val strip = maxOf(8, (width * 0.02f).toInt())
        var sum = 0.0
        var count = 0
        for (x in 0 until strip step 2) {
            for (y in 0 until height step 4) {
                for (px in intArrayOf(x, width - 1 - x)) {
                    val pixel = bitmap.getPixel(px, y)
                    val red = linearize(((pixel shr 16) and 0xff) / 255.0)
                    val green = linearize(((pixel shr 8) and 0xff) / 255.0)
                    val blue = linearize((pixel and 0xff) / 255.0)
                    sum += 0.2126 * red + 0.7152 * green + 0.0722 * blue
                    count++
                }
            }
        }
        return if (count > 0) sum / count else 0.5
    }

    private fun linearize(channel: Double): Double {
        return if (channel <= 0.04045) {
            channel / 12.92
        } else {
            Math.pow((channel + 0.055) / 1.055, 2.4)
        }
    }

    private fun setupPanelSettingObserver(app: Application) {
        if (panelSettingObserver != null) return
        try {
            transparentShadePanel = readTransparentShadePanel(app)
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    transparentShadePanel = readTransparentShadePanel(app)
                    XposedBridge.log(
                        "[DualQuickPanel] transparent shade panel = $transparentShadePanel",
                    )
                    refreshShadeForeground(force = true)
                    reapplyContrastViews()
                }
            }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(SETTING_TRANSPARENT_SHADE_PANEL),
                false,
                observer,
            )
            panelSettingObserver = observer
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] transparent shade panel observer failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun readTransparentShadePanel(context: Context): Boolean {
        return try {
            Settings.Secure.getInt(
                context.contentResolver,
                SETTING_TRANSPARENT_SHADE_PANEL,
                1,
            ) == 1
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * LSPosed can attach after SystemUI's Application.onCreate() has already
     * run. The lifecycle hook in hookPingReceiver() then never fires, and the
     * touch input monitor used by all three/four-finger gestures was never
     * created. Bootstrap it independently and poll briefly until the process
     * Application is available.
     */
    private fun ensureGestureMonitorReady() {
        if (threeFingerInputMonitor != null) return
        val handler = Handler(Looper.getMainLooper())
        var attempts = 0
        fun attempt() {
            if (threeFingerInputMonitor != null) return
            val app = try {
                (appContextRef ?: resolveSystemUiContext()) as? Application
            } catch (_: Throwable) {
                null
            }
            if (app == null) {
                if (attempts++ < 100) {
                    handler.postDelayed({ attempt() }, 200L)
                } else {
                    XposedBridge.log(
                        "[DualQuickPanel] gesture monitor bootstrap timed out waiting for Application",
                    )
                }
                return
            }
            appContextRef = app.applicationContext
            XposedBridge.log(
                "[DualQuickPanel] gesture monitor bootstrap app=$app process=" +
                    (try {
                        Application.getProcessName()
                    } catch (_: Throwable) {
                        "unknown"
                    }),
            )
            setupThreeFingerScreenshot(app)
        }
        handler.postDelayed({ attempt() }, 300L)
    }

    private fun setupThreeFingerScreenshot(app: Application) {
        if (threeFingerInputMonitor != null) return
        val processName = try {
            android.app.Application.getProcessName()
        } catch (_: Throwable) {
            null
        }
        if (processName != null && processName != "com.android.systemui") return
        try {
            val monitorClass = XposedHelpers.findClass(
                "com.android.systemui.shared.system.InputMonitorCompat",
                classLoader,
            )
            val monitor = XposedHelpers.newInstance(
                monitorClass,
                "DualQuickPanel three-finger screenshot",
                0,
            )
            val listenerClass = XposedHelpers.findClass(
                "com.android.systemui.shared.system.InputChannelCompat\$InputEventListener",
                classLoader,
            )
            val listener = java.lang.reflect.Proxy.newProxyInstance(
                listenerClass.classLoader,
                arrayOf(listenerClass),
            ) { _, method, args ->
                if (method.name == "onInputEvent" && args != null && args.isNotEmpty()) {
                    try {
                        (args[0] as? MotionEvent)?.let {
                            handleThreeFingerScreenshotEvent(it)
                            handleFourFingerBubbleGestureEvent(it)
                            handleLockscreenDoubleTapSleepInput(it)
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] three-finger input handling failed: " +
                                t.stackTraceToString(),
                        )
                    }
                }
                null
            }
            val receiver = XposedHelpers.callMethod(
                monitor,
                "getInputReceiver",
                Looper.getMainLooper(),
                android.view.Choreographer.getInstance(),
                listener,
            )
            threeFingerInputMonitor = monitor
            threeFingerInputReceiver = receiver
            threeFingerInputListener = listener
            XposedBridge.log(
                "[DualQuickPanel] three-finger screenshot input monitor installed",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] three-finger screenshot monitor unavailable: " +
                    t.stackTraceToString(),
            )
        }
    }

    private fun isThreeFingerScreenshotEnabled(app: Context): Boolean {
        return try {
            Settings.Secure.getInt(
                app.contentResolver,
                SETTING_GESTURE_THREE_FINGER_SCREENSHOT,
                0,
            ) == 1
        } catch (_: Throwable) {
            false
        }
    }

    private fun averagePointerY(event: MotionEvent): Float {
        var sum = 0f
        for (index in 0 until event.pointerCount) {
            sum += event.getY(index)
        }
        return sum / event.pointerCount
    }

    private fun isThreeFingerSplitScreenEnabled(app: Context): Boolean {
        return try {
            Settings.Secure.getInt(
                app.contentResolver,
                SETTING_GESTURE_THREE_FINGER_SPLIT_SCREEN,
                0,
            ) == 1
        } catch (_: Throwable) {
            false
        }
    }

    private fun averagePointerX(event: MotionEvent): Float {
        var sum = 0f
        for (index in 0 until event.pointerCount) {
            sum += event.getX(index)
        }
        return sum / event.pointerCount
    }

    private fun resetThreeFingerGesture() {
        threeFingerTracking = false
        threeFingerTriggered = false
        threeFingerStartTime = 0L
        threeFingerScreenshotEnabledForGesture = false
        threeFingerSplitEnabledForGesture = false
    }

    /**
     * 三指手势的 InputMonitor 只能旁路观察，默认事件仍会送给前台 App，
     * 导致截图前页面跟着下滑。截屏触发时让 InputDispatcher 取消当前
     * 触摸流，前台页面的滚动/惯性滚动立即中断。
     */
    private fun cancelCurrentTouchForThreeFingerScreenshot(): Boolean {
        return try {
            val globalClass = XposedHelpers.findClass(
                "android.hardware.input.InputManagerGlobal",
                classLoader,
            )
            val global = XposedHelpers.callStaticMethod(globalClass, "getInstance")
            XposedHelpers.callMethod(global, "cancelCurrentTouch")
            ModuleLog.info("三指截屏", "已请求 cancelCurrentTouch()，取消前台当前触摸流")
            true
        } catch (t: Throwable) {
            ModuleLog.info(
                "三指截屏",
                "取消触摸流失败：${t.message}",
                ModuleLog.CATEGORY_DETAIL,
                "E",
            )
            XposedBridge.log(
                "[DualQuickPanel] three-finger cancel touch failed: ${t.message}",
            )
            false
        }
    }

    private fun handleThreeFingerScreenshotEvent(event: MotionEvent) {
        val action = event.actionMasked
        if (!threeFingerTracking) {
            if ((action == MotionEvent.ACTION_DOWN ||
                    action == MotionEvent.ACTION_POINTER_DOWN) &&
                event.pointerCount == 3 &&
                event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)
            ) {
                val app = appContextRef ?: return
                val screenshotEnabled = isThreeFingerScreenshotEnabled(app)
                val splitEnabled = isThreeFingerSplitScreenEnabled(app)
                if (!screenshotEnabled && !splitEnabled) return
                threeFingerTracking = true
                threeFingerTriggered = false
                threeFingerStartTime = event.eventTime
                threeFingerStartX = averagePointerX(event)
                threeFingerStartY = averagePointerY(event)
                threeFingerScreenshotEnabledForGesture = screenshotEnabled
                threeFingerSplitEnabledForGesture = splitEnabled
            }
            return
        }
        if (action == MotionEvent.ACTION_DOWN ||
            action == MotionEvent.ACTION_POINTER_DOWN ||
            action == MotionEvent.ACTION_POINTER_UP ||
            action == MotionEvent.ACTION_UP ||
            action == MotionEvent.ACTION_CANCEL ||
            event.pointerCount != 3
        ) {
            resetThreeFingerGesture()
            return
        }
        if (action != MotionEvent.ACTION_MOVE || threeFingerTriggered) return
        if (event.eventTime - threeFingerStartTime > 3000L) {
            resetThreeFingerGesture()
            return
        }
        val app = appContextRef ?: return
        val dy = averagePointerY(event) - threeFingerStartY
        val dx = averagePointerX(event) - threeFingerStartX
        val threshold = 72f * app.resources.displayMetrics.density
        // 下滑截图需要在页面开始明显滚动前就确认手势并取消触摸流，
        // 因此用较低的触发阈值；上滑分屏仍用原阈值避免误触。
        val screenshotThreshold = 24f * app.resources.displayMetrics.density
        val absDy = kotlin.math.abs(dy)
        val activeThreshold = if (dy > 0f) screenshotThreshold else threshold
        if (absDy < activeThreshold || absDy < kotlin.math.abs(dx) * 1.4f) return
        if (dy < 0f) {
            if (!threeFingerSplitEnabledForGesture) return
            threeFingerTriggered = true
            XposedBridge.log("[DualQuickPanel] three-finger swipe up -> split screen")
            enterSplitScreenForForegroundApp()
            return
        }
        if (!threeFingerScreenshotEnabledForGesture) return
        threeFingerTriggered = true
        if (!isThreeFingerScreenshotEnabled(app)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastThreeFingerScreenshotAt < 900L) return
        lastThreeFingerScreenshotAt = now
        cancelCurrentTouchForThreeFingerScreenshot()
        try {
            var helper = threeFingerScreenshotHelper
            if (helper == null) {
                val helperClass = XposedHelpers.findClass(
                    "com.android.internal.util.ScreenshotHelper",
                    classLoader,
                )
                helper = XposedHelpers.newInstance(helperClass, app)
                threeFingerScreenshotHelper = helper
            }
            XposedHelpers.callMethod(
                helper,
                "takeScreenshot",
                0,
                Handler(Looper.getMainLooper()),
                null,
            )
            XposedBridge.log("[DualQuickPanel] three-finger swipe down -> screenshot")
            ModuleLog.info(
                "三指截屏",
                "已触发下滑截图：dy=$dy 阈值=$screenshotThreshold，并取消触摸流防止页面滚动",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] three-finger screenshot failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun isFourFingerBubbleEnabled(app: Context): Boolean {
        return try {
            val resolver = app.contentResolver
            val combined = Settings.Secure.getInt(
                resolver,
                SETTING_GESTURE_FOUR_FINGER_BUBBLE,
                -1,
            )
            if (combined >= 0) {
                combined == 1
            } else {
                Settings.Secure.getInt(
                    resolver,
                    SETTING_GESTURE_FOUR_FINGER_PINCH_BUBBLE,
                    0,
                ) == 1 || Settings.Secure.getInt(
                    resolver,
                    SETTING_GESTURE_FOUR_FINGER_SPREAD_EXIT,
                    0,
                ) == 1
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun averagePointerRadius(event: MotionEvent): Float {
        val count = event.pointerCount
        if (count <= 0) return 0f
        val centerX = averagePointerX(event)
        val centerY = averagePointerY(event)
        var sum = 0.0
        for (index in 0 until count) {
            val dx = event.getX(index) - centerX
            val dy = event.getY(index) - centerY
            sum += kotlin.math.sqrt((dx * dx + dy * dy).toDouble())
        }
        return (sum / count).toFloat()
    }

    private fun resetFourFingerGesture() {
        fourFingerTracking = false
        fourFingerTriggered = false
        fourFingerStartTime = 0L
        fourFingerBubbleEnabledForGesture = false
    }

    private fun handleFourFingerBubbleGestureEvent(event: MotionEvent) {
        val action = event.actionMasked
        if (!fourFingerTracking) {
            if ((action == MotionEvent.ACTION_DOWN ||
                    action == MotionEvent.ACTION_POINTER_DOWN) &&
                event.pointerCount == 4 &&
                event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)
            ) {
                val app = appContextRef ?: return
                val bubbleEnabled = isFourFingerBubbleEnabled(app)
                if (!bubbleEnabled) return
                fourFingerTracking = true
                fourFingerTriggered = false
                fourFingerStartTime = event.eventTime
                fourFingerStartRadius = averagePointerRadius(event)
                fourFingerBubbleEnabledForGesture = true
            }
            return
        }
        if (action == MotionEvent.ACTION_DOWN ||
            action == MotionEvent.ACTION_POINTER_DOWN ||
            action == MotionEvent.ACTION_POINTER_UP ||
            action == MotionEvent.ACTION_UP ||
            action == MotionEvent.ACTION_CANCEL ||
            event.pointerCount != 4
        ) {
            resetFourFingerGesture()
            return
        }
        if (action != MotionEvent.ACTION_MOVE || fourFingerTriggered) return
        if (event.eventTime - fourFingerStartTime > 4000L) {
            resetFourFingerGesture()
            return
        }
        val app = appContextRef ?: return
        val delta = averagePointerRadius(event) - fourFingerStartRadius
        val threshold = 40f * app.resources.displayMetrics.density
        if (delta >= threshold && fourFingerBubbleEnabledForGesture) {
            fourFingerTriggered = true
            XposedBridge.log("[DualQuickPanel] four-finger spread -> exit bubble mode")
            exitBubbleModeToFullscreen()
        } else if (delta <= -threshold && fourFingerBubbleEnabledForGesture) {
            fourFingerTriggered = true
            XposedBridge.log("[DualQuickPanel] four-finger pinch -> enter bubble mode")
            enterBubbleModeForForegroundApp(app)
        }
    }

    private fun foregroundAppPackage(app: Context): String? {
        return try {
            val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            activityManager?.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName
        } catch (t: Throwable) {
            if (!loggedTaskLookupFailure) {
                loggedTaskLookupFailure = true
                XposedBridge.log("[DualQuickPanel] top-task lookup failed: $t")
            }
            null
        }
    }

    private fun enterBubbleModeForForegroundApp(app: Context) {
        try {
            val controller = bubbleControllerRef
            if (controller == null) {
                XposedBridge.log("[DualQuickPanel] four-finger pinch ignored: bubble controller not ready")
                return
            }
            val packageName = foregroundAppPackage(app) ?: return
            if (packageName == app.packageName ||
                packageName == "com.android.systemui" ||
                packageName == homePackage
            ) {
                XposedBridge.log("[DualQuickPanel] four-finger pinch ignored for $packageName")
                return
            }
            val bubbleData = XposedHelpers.getObjectField(controller, "mBubbleData") ?: return
            if (bubbleActiveList(bubbleData).any { isAppBubbleForPackage(it, packageName) }) {
                XposedBridge.log(
                    "[DualQuickPanel] four-finger pinch: already active bubble $packageName",
                )
                return
            }
            XposedBridge.log("[DualQuickPanel] four-finger pinch -> bubble $packageName")
            openAppBubble(app, packageName)
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] four-finger pinch action failed: ${t.stackTraceToString()}",
            )
        }
    }

    private fun exitBubbleModeToFullscreen() {
        val controller = bubbleControllerRef
        if (controller == null) {
            XposedBridge.log("[DualQuickPanel] four-finger spread ignored: bubble controller not ready")
            return
        }
        runOnBubbleMain(controller) {
            try {
                val stackView = XposedHelpers.getObjectField(controller, "mStackView")
                if (stackView == null ||
                    !XposedHelpers.getBooleanField(stackView, "mIsExpanded")
                ) {
                    XposedBridge.log(
                        "[DualQuickPanel] four-finger spread ignored: no expanded bubble",
                    )
                    return@runOnBubbleMain
                }
                val bubbleData = XposedHelpers.getObjectField(controller, "mBubbleData")
                    ?: return@runOnBubbleMain
                val selectedBubble = XposedHelpers.getObjectField(
                    bubbleData,
                    "mSelectedBubble",
                ) ?: return@runOnBubbleMain
                val key = XposedHelpers.callMethod(selectedBubble, "getKey") as? String
                if (key == null) {
                    return@runOnBubbleMain
                }
                val bubble = XposedHelpers.callMethod(
                    bubbleData,
                    "getBubbleInStackWithKey",
                    key,
                ) ?: return@runOnBubbleMain
                // Android 17 removed Bubble.getTaskView(); the live TaskView is
                // held by Bubble.mBubbleTaskView.taskView.
                val modernTaskView = try {
                    val bubbleTaskView = XposedHelpers.getObjectField(bubble, "mBubbleTaskView")
                    XposedHelpers.getObjectField(bubbleTaskView, "taskView")
                } catch (_: Throwable) {
                    null
                }
                val taskView = modernTaskView
                    ?: XposedHelpers.callMethod(bubble, "getTaskView")
                    ?: return@runOnBubbleMain
                XposedHelpers.callMethod(taskView, "moveToFullscreen")
                XposedBridge.log("[DualQuickPanel] four-finger spread -> bubble app fullscreen")
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[DualQuickPanel] four-finger spread action failed: " +
                        t.stackTraceToString(),
                )
            }
        }
    }

    private fun enterSplitScreenForForegroundApp() {
        try {
            val controller = splitScreenControllerRef
            if (controller == null) {
                XposedBridge.log(
                    "[DualQuickPanel] three-finger split ignored: split controller not ready",
                )
                return
            }
            val app = appContextRef ?: return
            val task = try {
                val activityManager =
                    app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                activityManager?.getRunningTasks(1)?.firstOrNull()
            } catch (t: Throwable) {
                if (!loggedTaskLookupFailure) {
                    loggedTaskLookupFailure = true
                    XposedBridge.log("[DualQuickPanel] top-task lookup failed: $t")
                }
                null
            } ?: return
            val packageName = task.topActivity?.packageName ?: return
            if (packageName == app.packageName ||
                packageName == "com.android.systemui" ||
                packageName == homePackage
            ) {
                XposedBridge.log(
                    "[DualQuickPanel] three-finger split ignored for $packageName",
                )
                return
            }
            val taskId = try {
                XposedHelpers.getIntField(task, "taskId")
            } catch (_: Throwable) {
                XposedHelpers.getIntField(task, "id")
            }
            runOnBubbleMain(controller) {
                try {
                    if (XposedHelpers.callMethod(
                            controller,
                            "isSplitScreenVisible",
                        ) as? Boolean == true
                    ) {
                        XposedBridge.log(
                            "[DualQuickPanel] three-finger split ignored: already in split",
                        )
                        return@runOnBubbleMain
                    }
                    XposedHelpers.callMethod(controller, "startTask", taskId, 0, null, null)
                    XposedBridge.log(
                        "[DualQuickPanel] three-finger swipe up -> split screen " +
                            "task=$taskId package=$packageName",
                    )
                } catch (t: Throwable) {
                    XposedBridge.log(
                        "[DualQuickPanel] three-finger split action failed: " +
                            t.stackTraceToString(),
                    )
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] three-finger split request failed: " +
                    t.stackTraceToString(),
            )
        }
    }

    private fun hookPingReceiver() {
        XposedHelpers.findAndHookMethod(
            Application::class.java,
            "onCreate",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                    val app = param.thisObject as? Application ?: return
                    setupPanelSettingObserver(app)
                    setupVpnIconSettingObserver(app)
                    setupShadeContrast(app)
                    setupAodBrightnessObserver(app)
                    setupFingerprintSettingObserver(app)
                    setupBubbleBridge(app)
                    setupThreeFingerScreenshot(app)
                    try {
                        val receiver = object : BroadcastReceiver() {
                            override fun onReceive(context: Context?, intent: Intent?) {
                                if (intent?.action != ACTION_HOOK_PING) return
                                // SystemUI 兼容性只取决于 config hook 是否成功安装；
                                // isDualNow() 在某些 PixelOS/Nothing ROM 上因 ShadeMode
                                // 仓库实现不同会返回 false，不能据此误报整个 Hook 未生效。
                                val active = configHookInstalled
                                setResultCode(if (active) Activity.RESULT_OK else Activity.RESULT_CANCELED)
                                setResultData(if (active) "active" else "inactive")
                            }
                        }
                        pingReceiver = receiver
                        val filter = IntentFilter(ACTION_HOOK_PING)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                        } else {
                            app.registerReceiver(receiver, filter)
                        }
                        try { Settings.Secure.putInt(app.contentResolver, "pixel_tuner_systemui_hooks_ready", 1) } catch (_: Throwable) {}
                        try { Settings.Global.putInt(app.contentResolver, "pixel_tuner_systemui_hooks_ready", 1) } catch (_: Throwable) {}
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] ping receiver failed: ${t.stackTraceToString()}",
                        )
                    }
                    try {
                        setupLauncherIconSync(app)
                    } catch (t: Throwable) {
                        XposedBridge.log(
                            "[DualQuickPanel] launcher icon sync failed: ${t.stackTraceToString()}",
                        )
                    }
                }
            },
        )
    }

    /**
     * Pixel Launcher caches one adaptive-icon bitmap per package and does not
     * refresh it for a night-qualified adaptive-icon resource when only the
     * system theme flips. Our manifest has fixed light/dark launcher aliases;
     * SystemUI has CHANGE_COMPONENT_ENABLED_STATE and is always alive, so it
     * switches the aliases on every UI-mode configuration change.
     */
    private fun setupLauncherIconSync(app: Application) {
        syncLauncherIcon(app, app.resources.configuration)
        app.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    syncLauncherIcon(app, newConfig)
                }

                override fun onLowMemory() = Unit

                override fun onTrimMemory(level: Int) = Unit
            },
        )
    }

    private fun syncLauncherIcon(app: Application, configuration: Configuration) {
        val night = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (lastLauncherNight == night) return

        val pkg = "com.panl.hook.pixel.plugin.tuner"
        val light = ComponentName(pkg, "$pkg.LauncherLight")
        val dark = ComponentName(pkg, "$pkg.LauncherDark")
        val enable = if (night) dark else light
        val disable = if (night) light else dark
        try {
            val pm = app.packageManager
            pm.setComponentEnabledSetting(
                disable,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                enable,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            lastLauncherNight = night
            XposedBridge.log(
                "[DualQuickPanel] launcher icon -> ${if (night) "dark" else "light"}",
            )
        } catch (t: Throwable) {
            XposedBridge.log(
                "[DualQuickPanel] launcher icon sync failed: ${t.stackTraceToString()}",
            )
        }
    }

    companion object {
        /**
         * Keeps the dynamically registered receiver strongly reachable.
         */
        @Volatile
        private var pingReceiver: BroadcastReceiver? = null

        @Volatile
        private var lastLauncherNight: Boolean? = null

        @Volatile
        private var transparentShadePanel: Boolean = true

        @Volatile
        private var panelSettingObserver: ContentObserver? = null

        @Volatile
        private var vpnIconSettingObserver: ContentObserver? = null

        private val vpnBlockedSlotHosts = mutableListOf<Any>()

        private val roamingIconHidden = MutableStateFlow(false)

        private val roamingStates = WeakHashMap<Any, Boolean>()

        private val roamingManualWrite = ThreadLocal<Boolean>()

        @Volatile
        private var roamingSetterHookClass: Class<*>? = null

        private val roamingSetterHookLock = Any()

        @Volatile
        private var aodBrightnessBoostEnabled = false

        @Volatile
        private var aodBrightnessBoostLevel = AodBrightnessSettings.DEFAULT_LEVEL

        @Volatile
        private var aodBrightnessSettingObserver: ContentObserver? = null

        @Volatile
        private var aodWallpaperBlurEnabled = true

        @Volatile
        private var fingerprintSettingObserver: ContentObserver? = null

        @Volatile
        private var fingerprintWhiteBackgroundEnabled = true

        private val fingerprintBackgroundStateFlows =
            java.util.concurrent.CopyOnWriteArrayList<Any>()

        private val fingerprintOriginalIconDrawables =
            WeakHashMap<ImageView, Drawable>()

        private val fingerprintOriginalIconLayoutParams =
            WeakHashMap<ImageView, ViewGroup.LayoutParams>()

        private val fingerprintOriginalIconClipStates =
            WeakHashMap<ImageView, WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>>()

        @Volatile
        private var fingerprintCustomIconBitmap: Bitmap? = null

        @Volatile
        private var fingerprintCustomIconKey: String? = null

        @Volatile
        private var fingerprintIconLayoutDiagnostic: String? = null

        @Volatile
        private var fingerprintIconLayoutDiagnosticSize: Int = -1

        @Volatile
        private var bubbleControllerRef: Any? = null

        @Volatile
        private var bubbleBridgeReceiver: BroadcastReceiver? = null

        @Volatile
        private var bubbleTrackedActiveCount: Int = -1

        @Volatile
        private var bubbleBackHoldLastEventTime: Long = -1L

        @Volatile
        private var bubbleBackHoldScheduledDownTime: Long = -1L

        @Volatile
        private var bubbleBackHoldTriggered: Boolean = false

        @Volatile
        private var bubbleBackHoldInstantForGesture: Boolean = false

        @Volatile
        private var bubbleBackHoldTimerToken: Long = 0L

        /** Packages currently mirrored into BubbleData's overflow; wmshell.main only. */
        private val bubbleQuickPackages = LinkedHashSet<String>()

        /** App bubbles waiting for their icon info before entering overflow. */
        private val bubblePendingOverflow = HashMap<String, Any>()

        @Volatile
        private var aodLastClampDiagnostic: String? = null

        @Volatile
        private var aodLastDisplayStateDiagnostic: String? = null

        private const val WHITE_COMPOSE = -4294967296L
        private const val BLACK_COMPOSE = -72057594037927936L

        @Volatile
        private var appContextRef: Context? = null

        @Volatile
        private var homePackage: String? = null

        @Volatile
        private var wallpaperLightBackground: Boolean = true

        @Volatile
        private var shadeForegroundLight: Boolean = false

        @Volatile
        private var dualShadeOn: Boolean = false

        @Volatile
        private var lastForegroundCheck: Long = 0L

        @Volatile
        private var lastShadeSplitLogAt: Long = 0L

        @Volatile
        private var lastLauncherShadeDownTime: Long = -1L

        @Volatile
        private var shadeInteractorRef: Any? = null

        @Volatile
        private var horizontalSwipeTracking: Boolean = false

        @Volatile
        private var horizontalSwipeTriggered: Boolean = false

        @Volatile
        private var horizontalSwipePageQs: Boolean = false

        @Volatile
        private var horizontalSwipeStartX: Float = 0f

        @Volatile
        private var horizontalSwipeStartY: Float = 0f

        @Volatile
        private var shadeSlideAnimating: Boolean = false

        @Volatile
        private var horizontalSwipeConsuming: Boolean = false

        @Volatile
        private var shadeSyntheticCancel: Boolean = false

        @Volatile
        private var threeFingerInputMonitor: Any? = null

        @Volatile
        private var threeFingerInputReceiver: Any? = null

        @Volatile
        private var threeFingerInputListener: Any? = null

        @Volatile
        private var threeFingerScreenshotHelper: Any? = null

        @Volatile
        private var threeFingerTracking: Boolean = false

        @Volatile
        private var threeFingerTriggered: Boolean = false

        @Volatile
        private var threeFingerStartTime: Long = 0L

        @Volatile
        private var threeFingerStartX: Float = 0f

        @Volatile
        private var threeFingerStartY: Float = 0f

        @Volatile
        private var lastThreeFingerScreenshotAt: Long = 0L

        @Volatile
        private var threeFingerScreenshotEnabledForGesture: Boolean = false

        @Volatile
        private var threeFingerSplitEnabledForGesture: Boolean = false

        @Volatile
        private var splitScreenControllerRef: Any? = null

        @Volatile
        private var fourFingerTracking: Boolean = false

        @Volatile
        private var fourFingerTriggered: Boolean = false

        @Volatile
        private var fourFingerStartTime: Long = 0L

        @Volatile
        private var fourFingerStartRadius: Float = 0f

        @Volatile
        private var fourFingerBubbleEnabledForGesture: Boolean = false

        @Volatile
        private var loggedTaskLookupFailure: Boolean = false

        @Volatile
        private var wallpaperListener: WallpaperManager.OnColorsChangedListener? = null

        @Volatile
        private var foregroundTicker: Runnable? = null

        @Volatile
        private var foregroundHandler: Handler? = null

        @Volatile
        private var lastForegroundDecisionKey: String? = null

        @Volatile
        private var headerForegroundState: Any? = null

        @Volatile
        private var loggedHeaderStateFailure: Boolean = false

        @Volatile
        private var loggedEditButtonFailure: Boolean = false

        @Volatile
        private var loggedUnavailableTileFailure: Boolean = false

        @Volatile
        private var measuredBackgroundLight: Boolean? = null

        @Volatile
        private var lastShadeSeenAt: Long = 0L

        @Volatile
        private var lastSampleAttemptAt: Long = 0L

        @Volatile
        private var lastKeyguardForSample: Boolean? = null

        private val samplingInProgress = AtomicBoolean(false)

        @Volatile
        private var imageCaptureInstance: Any? = null

        @Volatile
        private var captureDisplayMethod: Method? = null

        @Volatile
        private var loggedSampleResult: Boolean = false

        @Volatile
        private var loggedSampleError: Boolean = false

        @Volatile
        private var lastLockscreenGestureSleepAt: Long = 0L

        private var lockscreenTapFirstUpAt: Long = 0L

        private var lockscreenTapFirstUpX: Float = 0f

        private var lockscreenTapFirstUpY: Float = 0f

        private var lockscreenTapDownX: Float = 0f

        private var lockscreenTapDownY: Float = 0f

        private var lockscreenTapMoved: Boolean = true

        private var lockscreenTapMultiTouch: Boolean = false

        private val sectionLabels = WeakHashMap<TextView, Int>()
        private val sectionButtons = WeakHashMap<ImageView, ColorStateList?>()
        private val pageIndicators = WeakHashMap<View, Unit>()
    }
}

/**
 * Reads the same Compose state that ShadeConfigRepository exposes. Reading the
 * MutableState objects (rather than only querying SettingsProvider) is important:
 * the snapshotFlow lambdas observe these reads and emit new Single/Dual modes as
 * soon as the setting or configuration changes.
 */
private class ShadeStateAccess(classLoader: ClassLoader) {
    val implClass: Class<*> = XposedHelpers.findClass(
        "com.android.systemui.shade.domain.interactor.ShadeModeInteractorImpl",
        classLoader,
    )
    private val repoClass = XposedHelpers.findClass(
        "com.android.systemui.shade.data.repository.ShadeConfigRepository",
        classLoader,
    )
    private val stateClass = XposedHelpers.findClass(
        "androidx.compose.runtime.State",
        classLoader,
    )
    private val valueMethod: Method = stateClass.getMethod("getValue").apply {
        isAccessible = true
    }

    private val repoField: Field = implClass.getDeclaredField("shadeConfigRepository").apply {
        isAccessible = true
    }
    private val fullWidthState: Field = field("isFullWidthShade\$delegate")
    private val defaultState: Field = field("isDualShadeEnabledByDefault\$delegate")
    private val settingState: Field = field("isDualShadeSettingEnabled\$delegate")
    private val useSettingState: Field = field("useDualShadeSetting\$delegate")
    private val legacySplitState: Field = field("legacyUseSplitShade\$delegate")

    private val dualClass = XposedHelpers.findClass(
        "com.android.systemui.shade.shared.model.ShadeMode\$Dual",
        classLoader,
    )
    private val singleClass = XposedHelpers.findClass(
        "com.android.systemui.shade.shared.model.ShadeMode\$Single",
        classLoader,
    )
    private val splitClass = XposedHelpers.findClass(
        "com.android.systemui.shade.shared.model.ShadeMode\$Split",
        classLoader,
    )
    private val dualInstance = XposedHelpers.getStaticObjectField(dualClass, "INSTANCE")
    private val singleInstance = XposedHelpers.getStaticObjectField(singleClass, "INSTANCE")
    private val splitInstance = XposedHelpers.getStaticObjectField(splitClass, "INSTANCE")

    private fun field(name: String): Field = repoClass.getDeclaredField(name).apply {
        isAccessible = true
    }

    private fun readState(field: Field, repo: Any): Boolean {
        val state = field.get(repo) ?: return false
        return valueMethod.invoke(state) as? Boolean ?: false
    }

    private data class RepoState(
        val dualRequested: Boolean,
        val fullWidth: Boolean,
        val legacySplit: Boolean,
    )

    private fun read(impl: Any): RepoState {
        val repo = repoField.get(impl) ?: return RepoState(false, true, false)
        val useSetting = readState(useSettingState, repo)
        val dualRequested = if (useSetting) {
            readState(settingState, repo)
        } else {
            readState(defaultState, repo)
        }
        return RepoState(
            dualRequested = dualRequested,
            fullWidth = readState(fullWidthState, repo),
            legacySplit = readState(legacySplitState, repo),
        )
    }

    fun shadeMode(impl: Any, allowDual: Boolean): Any {
        val state = read(impl)
        return when {
            allowDual && state.dualRequested -> dualInstance
            state.legacySplit -> splitInstance
            else -> singleInstance
        }
    }

    fun isFullWidth(impl: Any, allowDual: Boolean): Boolean {
        val state = read(impl)
        return if (allowDual && state.dualRequested) {
            state.fullWidth
        } else {
            !state.legacySplit
        }
    }

    fun isDualNow(): Boolean {
        return try {
            dualInstance != null
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Mode for the mutable flow that drives gesture expansion. The stock build
     * lacks a Dual branch entirely, so the setting is the only source of truth
     * for that flow; when it is off, phones use the normal single shade.
     */
    fun preferredMode(dualEnabled: Boolean): Any {
        return if (dualEnabled) dualInstance else singleInstance
    }
}
