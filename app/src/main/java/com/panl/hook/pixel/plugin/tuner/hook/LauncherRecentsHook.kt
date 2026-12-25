package com.panl.hook.pixel.plugin.tuner.hook

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.panl.hook.pixel.plugin.tuner.data.SETTING_RECENTS_STACKED_STYLE
import com.panl.hook.pixel.plugin.tuner.data.SETTING_GESTURE_DOUBLE_TAP_SLEEP
import com.panl.hook.pixel.plugin.tuner.data.ModuleLog
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel Launcher / RecentsView 堆叠最近任务。
 *
 * 仅由 xposed_init 中的本入口加载，只处理 com.google.android.apps.nexuslauncher。
 * 不重写 PagedView 的触摸、拖动、惯性和吸附，只接管卡片的视觉偏移：
 *   o = (卡片自然中心X - (scrollX + W/2)) / (卡片宽度 + pageSpacing)
 *
 * 注意：卡片自然中心使用 getLeft() + getWidth()/2，绝不读取 translationX，
 * 否则它会被本模块上一次写入的值影响，出现自我反馈。
 */
class LauncherRecentsHook : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        // 这个入口是独立模块入口：只处理系统桌面。
        if (lpparam.packageName != PACKAGE_LAUNCHER) return
        ModuleLog.hook("模块加载", "LauncherRecentsHook 进入 Pixel Launcher process=${lpparam.processName} pid=${android.os.Process.myPid()}")
        try {
            install(lpparam.classLoader)
            ModuleLog.hook("LauncherRecentsHook", "install() 完成：Pixel Launcher 进程已注入堆叠/手势 hooks")
        } catch (t: Throwable) {
            ModuleLog.info("LauncherRecentsHook", "install() 异常：${t.stackTraceToString().take(1500)}", ModuleLog.CATEGORY_MODULE, "E")
            XposedBridge.log("$TAG install failed: ${t.stackTraceToString()}")
        }
    }

    /**
     * 点候补卡片启动 App 时，原生 RecentsView 会用被点 TaskView 当前的真实
     * 屏幕位置/缩放做启动动画。若此时 after hook 还把它按堆叠缓存强行钉在
     * 候补位姿，启动动画就会错位/出现空白大矩形。启动开始时先释放所有堆叠
     * 缓存并停止接管，等返回概览时由 applyOffsets 按当前状态重新建立。
     */
    private fun hookTaskLaunchRelease(classLoader: ClassLoader) {
        try {
            val utilsClass = RecentsCompat.find("RecentsViewUtils", classLoader) ?: return
            XposedBridge.hookAllMethods(
                utilsClass,
                "setLaunchingTaskView",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val taskView = param.args.getOrNull(0)
                            android.util.Log.i("DualQuickPanel", "[DualQuickPanel] recents setLaunchingTaskView arg=${taskView?.let { System.identityHashCode(it) }}")
                            if (taskView != null) {
                                launchingTaskView = taskView as? View
                                // 运行中卡片点击不会进入 createTaskLaunchAnimation，只走这里；
                                // 必须同样启用启动缓存，否则 cached 系列仍返回 null。
                                launchKeepCache = true
                                taskLaunchInProgress = true
                                RecentsCardMotion.cancelForTaskLaunch()
                                val lv = taskView as? View
                                if (lv != null) scheduleLaunchState(lv)
                            } else {
                                taskLaunchInProgress = false
                                launchKeepCache = false
                                launchingTaskView = null
                                // 复位后下一次稳定 updatePageOffsets 由 applyOffsets 重新接管绝对堆叠。
                            }
                        } catch (_: Throwable) {}
                    }
                },
            )
            // 必须在 createTaskLaunchAnimation 之前释放堆叠变换：原生
            // updateScrollSynchronously/createAdjacentPageAnim 会在此处读取
            // TaskView 当前 pos/scale；等到 onAnimationStart 的
            // setLaunchingTaskView 才清缓存已经晚了几帧，会先闪白色占位卡。
            val recentsViewClass = RecentsCompat.find("RecentsView", classLoader)
            if (recentsViewClass != null) {
                XposedBridge.hookAllMethods(
                    recentsViewClass,
                    "createTaskLaunchAnimation",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val clicked = param.args.getOrNull(0) as? View
                                android.util.Log.i("DualQuickPanel", "[DualQuickPanel] recents createTaskLaunchAnimation clicked=${clicked?.let { System.identityHashCode(it) }} taskLaunch=$taskLaunchInProgress keepCache=$launchKeepCache")
                                if (clicked != null) {
                                    val rv = param.thisObject as? ViewGroup
                                    if (rv != null) {
                                        try {
                                            val tw = clicked.width.toFloat()
                                            val ps = (XposedHelpers.callMethod(rv, "getPageSpacing") as? Int)
                                                ?.toFloat() ?: 0f
                                            val step = tw + ps
                                            val rel = if (step > 0f) {
                                                ((clicked.left + tw / 2f) -
                                                    (rv.scrollX + rv.width / 2f)) / step
                                            } else 0f
                                            if (rel < -1.5f) {
                                                // 深层左侧候补卡：先把页面滚到被点卡，
                                                // 避免原生启动动画用焦点槽里的其他
                                                // TaskView 当起点而闪白卡/错内容。
                                                val count = (XposedHelpers.callMethod(rv, "getTaskViewCount") as? Int) ?: 0
                                                var idx = -1
                                                var q = 0
                                                while (q < count) {
                                                    if (XposedHelpers.callMethod(rv, "getTaskViewAt", q) === clicked) {
                                                        idx = q
                                                        break
                                                    }
                                                    q++
                                                }
                                                if (idx >= 0) {
                                                    XposedHelpers.callMethod(rv, "setCurrentPage", idx)
                                                    XposedHelpers.callMethod(rv, "updatePageOffsets")
                                                    // taskLaunchInProgress 尚未置位，此处用模块统一
                                                    // 堆叠几何重新对齐并写入缓存，再交给原生动画。
                                                    applyOffsets(rv)
                                                }
                                            }
                                        } catch (_: Throwable) {}
                                    }
                                    // 所有候补卡（含最左深层卡/右侧主 App/live tile）
                                    // 都保留堆叠缓存但挂起 after hook：让原生启动
                                    // 动画从卡片当前屏幕位姿开始，而不是清缓存后
                                    // 退回未堆叠的原生页坐标而闪白卡。
                                    RecentsCardMotion.cancelForTaskLaunch()
                                    launchKeepCache = true
                                    launchingTaskView = clicked
                                    taskLaunchInProgress = true
                                    scheduleLaunchState(clicked)
                                }
                            } catch (_: Throwable) {}
                        }
                    },
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG task launch release hook failed: ${t.message}")
        }
    }

    /**
     * 堆叠后台样式始终使用竖屏形态：设备旋转到横屏时，
     * 只锁最近任务的 orientation handler / recents rotation，
     * 不改 Launcher 桌面方向，也不改系统旋转设置。
     */
    /**
     * 双击桌面空白处锁屏。
     *
     * Pixel Launcher 原生 WorkspaceTouchListener 已内置 double-tap-to-sleep
     * 逻辑，只受系统 secure 开关 double_tap_to_sleep 控制。这里不修改系统
     * 开关，只在模块设置开启时把该 WorkspaceTouchListener 实例的
     * mSupportDoubleTapSleep 置为 true；图标/文件夹/小部件不会走到
     * Workspace 空白处触摸监听，因此只有空白区域双击才触发锁屏。
     */
    /**
     * 深层左侧候补卡（rel < -1.5）的原生启动动画按横向 Pager 相邻页计算，
     * 与堆叠视觉位置不一致，会闪白卡。这里拦截第一次点击：先用原生
     * snapToPage 把它平滑提升为焦点卡，不启动 App；成为焦点后再次点击，
     * 就走已验证正常的焦点/相邻卡启动动画。
     */
    private fun hookDeepLeftClickFocus(taskViewClass: Class<*>) {
        try {
            XposedBridge.hookAllMethods(
                taskViewClass,
                "onClick",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val tv = param.thisObject as? View ?: return
                            // 自动启动 performClick 二次进入时放行给原生，不再拦截。
                            if (tv === autoLaunchView) {
                                autoLaunchView = null
                                return
                            }
                            readSettingsIfNeeded(tv.context)
                            if (!stackedEnabled) return
                            if (tv.resources.configuration.orientation ==
                                android.content.res.Configuration.ORIENTATION_LANDSCAPE
                            ) return
                            val rv = try {
                                XposedHelpers.callMethod(tv, "getRecentsView") as? ViewGroup
                            } catch (_: Throwable) {
                                null
                            } ?: return
                            val tw = tv.width.toFloat()
                            if (tw <= 0f) return
                            val ps = try {
                                (XposedHelpers.callMethod(rv, "getPageSpacing") as? Int)?.toFloat() ?: 0f
                            } catch (_: Throwable) {
                                0f
                            }
                            val step = tw + ps
                            if (step <= 0f) return
                            val rel = ((tv.left + tw / 2f) - (rv.scrollX + rv.width / 2f)) / step
                            if (abs(rel) <= 0.5f) return
                            // 左右两侧的非焦点堆叠卡统一流程：先平滑 snapToPage 居中，
                            // 到位后自动继续启动 App，用户只需点击一次。
                            val shouldAutoLaunch = true
                            val count = try {
                                (XposedHelpers.callMethod(rv, "getTaskViewCount") as? Int) ?: 0
                            } catch (_: Throwable) {
                                0
                            }
                            var idx = -1
                            var q = 0
                            while (q < count) {
                                if (try {
                                        XposedHelpers.callMethod(rv, "getTaskViewAt", q) === tv
                                    } catch (_: Throwable) {
                                        false
                                    }
                                ) {
                                    idx = q
                                    break
                                }
                                q++
                            }
                            if (idx < 0) return
                            param.result = null
                            try {
                                XposedHelpers.callMethod(rv, "snapToPage", idx)
                            } catch (_: Throwable) {
                                try {
                                    XposedHelpers.callMethod(rv, "snapToPage", idx, 0)
                                } catch (_: Throwable) {
                                    XposedHelpers.callMethod(rv, "setCurrentPage", idx)
                                }
                            }
                            if (shouldAutoLaunch) {
                                val deadline = SystemClock.uptimeMillis() + 600L
                                fun pollAndLaunch() {
                                    try {
                                        if (!rv.isAttachedToWindow || !tv.isAttachedToWindow) return
                                        val curRel = ((tv.left + tv.width / 2f) - (rv.scrollX + rv.width / 2f)) / step
                                        val scrollerDone = try {
                                            val scroller = XposedHelpers.getObjectField(rv, "mScroller")
                                            XposedHelpers.callMethod(scroller, "isFinished") == true
                                        } catch (_: Throwable) {
                                            true
                                        }
                                        if ((scrollerDone && abs(curRel) < 0.08f) || SystemClock.uptimeMillis() >= deadline) {
                                            autoLaunchView = tv
                                            XposedBridge.log("$TAG recents side-card auto-launch curRel=${"%.4f".format(curRel)} inTime=${SystemClock.uptimeMillis() < deadline} scrollX=${rv.scrollX}")
                                            tv.performClick()
                                        } else {
                                            rv.postOnAnimation { pollAndLaunch() }
                                        }
                                    } catch (_: Throwable) {}
                                }
                                rv.postOnAnimation { pollAndLaunch() }
                            }
                        } catch (_: Throwable) {}
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG deep left click focus hook failed: ${t.message}")
        }
    }

    private fun findLauncherStatusBarManager(controller: Any): Any? {
        var c: Class<*>? = controller.javaClass
        while (c != null && c.name != "java.lang.Object") {
            for (f in c.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                try {
                    f.isAccessible = true
                    val v = f.get(controller) ?: continue
                    if (v.javaClass.methods.any { it.name == "expandSettingsPanel" }) return v
                } catch (_: Throwable) {}
            }
            c = c.superclass
        }
        return null
    }

    private fun invokeExpandSettings(mgr: Any): Boolean {
        for (m in mgr.javaClass.methods) {
            if (m.name != "expandSettingsPanel") continue
            try {
                m.isAccessible = true
                if (m.parameterCount == 0) { m.invoke(mgr); return true }
                if (m.parameterCount == 1 && m.parameterTypes[0] == String::class.java) {
                    m.invoke(mgr, "DualQuickPanel desktop split pull"); return true
                }
            } catch (_: Throwable) {}
        }
        return false
    }

    /**
     * Android17 Pixel Launcher: desktop blank-area pull-down is handled by
     * StatusBarTouchController in the Launcher process (not the removed
     * SystemUI LauncherProxyService.handleShadeGestureEvent). Native always
     * expands notifications; on a right-half downward gesture override the
     * result to Quick Settings after the native pull finishes.
     */
    private fun hookLauncherHomeStatusPull(classLoader: ClassLoader) {
        try {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.launcher3.uioverrides.touchcontrollers.StatusBarTouchController",
                classLoader,
            ) ?: return
            val hooks = XposedBridge.hookAllMethods(cls, "onControllerTouchEvent", object : XC_MethodHook() {
                private var downX = 0f
                private var downY = 0f
                private var enabled = false
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val event = param.args.firstOrNull() as? android.view.MotionEvent ?: return
                        val rv = param.thisObject
                        when (event.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                downX = event.rawX; downY = event.rawY; enabled = false
                                val ctx = rv.javaClass.declaredFields.firstNotNullOfOrNull { f ->
                                    try { f.isAccessible = true; f.get(rv) as? Context } catch (_: Throwable) { null }
                                } ?: resolveLauncherContext()
                                if (ctx != null) enabled =
                                    Settings.Secure.getInt(ctx.contentResolver, "pixel_tuner_dual_shade_split_gesture", 0) == 1
                            }
                            android.view.MotionEvent.ACTION_UP -> {
                                if (!enabled) return
                                val w = android.content.res.Resources.getSystem().displayMetrics.widthPixels
                                val dx = event.rawX - downX
                                val dy = event.rawY - downY
                                if (w > 0 && downX / w >= 0.5f && dy > 90f && abs(dx) < dy * 1.6f) {
                                    val mgr = findLauncherStatusBarManager(rv)
                                    val ok = mgr?.let { invokeExpandSettings(it) } ?: false
                                    ModuleLog.info("分区下拉", "桌面空白下滑 right x=$downX width=$w dy=$dy launcherManager=$ok")
                                } else {
                                    ModuleLog.info("分区下拉", "桌面空白下滑 x=$downX width=$w dy=$dy")
                                }
                                enabled = false
                            }
                            android.view.MotionEvent.ACTION_CANCEL -> enabled = false
                        }
                    } catch (_: Throwable) {}
                }
            }).size
            ModuleLog.hook("分区下拉", "Launcher StatusBarTouchController hook methods=$hooks")
        } catch (t: Throwable) {
            ModuleLog.info("分区下拉", "Launcher StatusBarTouchController hook failed: ${t.message}")
        }
    }

    private fun resolveLauncherContext(): Context? {
        return try {
            val at = XposedHelpers.findClass("android.app.ActivityThread", null)
            (XposedHelpers.callStaticMethod(at, "currentApplication") as? android.app.Application)?.applicationContext
        } catch (_: Throwable) { null }
    }

    private fun isGoogleFeedDisabledInLauncher(): Boolean {
        return try {
            val ctx = resolveLauncherContext() ?: return false
            Settings.Secure.getInt(ctx.contentResolver, "pixel_tuner_google_feed_disabled", 0) == 1
        } catch (_: Throwable) { false }
    }

    /** 系统桌面“关闭 Google Feed”：同时抑制 Launcher 的 minus-one 偏好读取和启用标志。 */
    private fun hookDisableGoogleFeed(classLoader: ClassLoader) {
        try {
            val spClass = XposedHelpers.findClassIfExists("android.app.SharedPreferencesImpl", classLoader)
            var prefHooks = 0
            if (spClass != null) {
                prefHooks = XposedBridge.hookAllMethods(spClass, "getBoolean", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val key = param.args.firstOrNull() as? String ?: return
                            if (!key.contains("minus_one", ignoreCase = true)) return
                            if (!isGoogleFeedDisabledInLauncher()) return
                            param.result = false
                        } catch (_: Throwable) {}
                    }
                }).size
            }
            var flagHooks = 0
            val flagClass = XposedHelpers.findClassIfExists("q9.a", classLoader)
            if (flagClass != null) {
                flagHooks = XposedBridge.hookAllMethods(flagClass, "getENABLE_MINUS_ONE", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isGoogleFeedDisabledInLauncher()) param.result = false
                    }
                }).size
            }
            ModuleLog.hook("Google Feed", "关闭 Google Feed hooks: prefs=$prefHooks flag=$flagHooks")
        } catch (t: Throwable) { ModuleLog.info("Google Feed", "hook failed: ${t.message}") }
    }

    private fun hookLauncherDesktopTouchTrace(classLoader: ClassLoader) {
        try {
            val cls = XposedHelpers.findClassIfExists(
                // dispatchTouchEvent 由基类 Launcher 覆写；NexusLauncherActivity 本身
                // 不声明该方法，hook 子类会得到 methods=0。
                "com.android.launcher3.Launcher",
                classLoader,
            ) ?: return
            val hooks = XposedBridge.hookAllMethods(cls, "dispatchTouchEvent", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val ev = param.args.firstOrNull() as? android.view.MotionEvent ?: return
                        val a = ev.actionMasked
                        if (a != android.view.MotionEvent.ACTION_DOWN && a != android.view.MotionEvent.ACTION_UP) return
                        val ctx = resolveLauncherContext() ?: return
                        if (Settings.Secure.getInt(ctx.contentResolver, "pixel_tuner_dual_shade_split_gesture", 0) != 1) return
                        ModuleLog.info("分区下拉", "桌面触摸分发 action=${if (a == 0) "DOWN" else "UP"} rawX=${ev.rawX} rawY=${ev.rawY} width=${android.content.res.Resources.getSystem().displayMetrics.widthPixels}")
                    } catch (_: Throwable) {}
                }
            }).size
            ModuleLog.hook("分区下拉", "Launcher Launcher.dispatchTouchEvent trace methods=$hooks")
        } catch (t: Throwable) { ModuleLog.info("分区下拉", "Launcher touch trace failed: ${t.message}") }
    }

    private fun hookSystemUiProxyStatusTouch(classLoader: ClassLoader) {
        try {
            val cls = XposedHelpers.findClassIfExists("com.android.quickstep.SystemUiProxy", classLoader) ?: return
            val hooks = XposedBridge.hookAllMethods(cls, "onStatusBarTouchEvent", object : XC_MethodHook() {
                private var downX = Float.NaN
                private var shift = 0f
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val event = param.args.firstOrNull() as? android.view.MotionEvent ?: return
                        val ctx = resolveLauncherContext() ?: return
                        if (Settings.Secure.getInt(ctx.contentResolver, "pixel_tuner_dual_shade_split_gesture", 0) != 1) return
                        val w = android.content.res.Resources.getSystem().displayMetrics.widthPixels
                        if (w <= 0) return
                        when (event.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                downX = event.x
                                shift = if (downX / w >= 0.5f) w * 0.88f - downX else 0f
                            }
                            android.view.MotionEvent.ACTION_CANCEL, android.view.MotionEvent.ACTION_UP -> {
                                if (!downX.isNaN()) event.offsetLocation(shift, 0f)
                                ModuleLog.info("分区下拉", "桌面 SystemUiProxy touch x=$downX width=$w shift=$shift action=${event.actionMasked}")
                                downX = Float.NaN; shift = 0f
                                return
                            }
                        }
                        if (!downX.isNaN() && abs(shift) > 0.5f) event.offsetLocation(shift, 0f)
                    } catch (_: Throwable) {}
                }
            }).size
            ModuleLog.hook("分区下拉", "Launcher SystemUiProxy.onStatusBarTouchEvent hook methods=$hooks")
        } catch (t: Throwable) { ModuleLog.info("分区下拉", "SystemUiProxy status touch hook failed: ${t.message}") }
    }

    private fun hookDoubleTapSleep(classLoader: ClassLoader) {
        try {
            val cls = XposedHelpers.findClassIfExists(
                "com.android.launcher3.touch.WorkspaceTouchListener",
                classLoader,
            ) ?: return
            XposedBridge.hookAllMethods(
                cls,
                "onTouch",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val ctx = XposedHelpers.getObjectField(
                                param.thisObject,
                                "mLauncher",
                            ) as? Context ?: return
                            val moduleOn = Settings.Secure.getInt(
                                ctx.contentResolver,
                                SETTING_GESTURE_DOUBLE_TAP_SLEEP,
                                0,
                            ) == 1
                            val nativeOn = try {
                                Settings.Secure.getInt(
                                    ctx.contentResolver,
                                    "double_tap_to_sleep",
                                    0,
                                ) == 1
                            } catch (_: Throwable) {
                                false
                            }
                            // 模块开启时由自己的空白区双击检测接管，关闭原生内部
                            // 双击逻辑避免重复触发；模块关闭则恢复原生行为。
                            XposedHelpers.setBooleanField(
                                param.thisObject,
                                "mSupportDoubleTapSleep",
                                if (moduleOn) false else nativeOn,
                            )
                            if (!moduleOn) {
                                clearDoubleTapSleepState()
                                return
                            }
                            val ev = param.args[1] as? android.view.MotionEvent ?: return
                            handleDoubleTapSleepTouch(ctx, ev)
                        } catch (_: Throwable) {}
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG double tap sleep hook failed: ${t.message}")
        }
    }

    private fun clearDoubleTapSleepState() {
        doubleTapFirstUpTime = 0L
        doubleTapGestureMoved = true
    }

    /**
     * 只有 Workspace 空白区域会走到 WorkspaceTouchListener.onTouch；
     * 跟踪单指、未移动的两次抬手，间隔不超过 420ms 且落点接近时锁屏。
     */
    private fun handleDoubleTapSleepTouch(ctx: Context, ev: android.view.MotionEvent) {
        val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                doubleTapDownX = ev.rawX
                doubleTapDownY = ev.rawY
                doubleTapGestureMoved = false
                doubleTapGestureMulti = false
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                doubleTapGestureMoved = true
                doubleTapGestureMulti = true
                doubleTapFirstUpTime = 0L
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!doubleTapGestureMoved) {
                    val dx = ev.rawX - doubleTapDownX
                    val dy = ev.rawY - doubleTapDownY
                    if (dx * dx + dy * dy > slop * slop) doubleTapGestureMoved = true
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (!doubleTapGestureMoved && !doubleTapGestureMulti && ev.pointerCount == 1) {
                    val now = SystemClock.uptimeMillis()
                    val upX = ev.rawX
                    val upY = ev.rawY
                    val withinTime = doubleTapFirstUpTime != 0L &&
                        now - doubleTapFirstUpTime <= 420L
                    val dx = upX - doubleTapFirstUpX
                    val dy = upY - doubleTapFirstUpY
                    val withinSlop = dx * dx + dy * dy <= slop * slop
                    if (withinTime && withinSlop) {
                        doubleTapFirstUpTime = 0L
                        try {
                            val intent = android.content.Intent(ACTION_LOCK_SCREEN)
                                .setPackage("com.android.systemui")
                            ctx.sendBroadcast(intent)
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG double tap sleep failed: ${t.message}")
                        }
                    } else {
                        doubleTapFirstUpTime = now
                        doubleTapFirstUpX = upX
                        doubleTapFirstUpY = upY
                    }
                } else {
                    doubleTapFirstUpTime = 0L
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> doubleTapFirstUpTime = 0L
        }
    }

    private fun hookPortraitStackLock(classLoader: ClassLoader) {
        try {
            val stateClass = XposedHelpers.findClassIfExists(
                "com.android.quickstep.util.RecentsOrientedState",
                classLoader,
            ) ?: return
            val handlerClass = XposedHelpers.findClassIfExists(
                "com.android.quickstep.orientation.RecentsPagedOrientationHandler",
                classLoader,
            )
            fun stackedEnabled(ctx: Context?): Boolean {
                if (ctx == null) return false
                return try {
                    Settings.Secure.getInt(
                        ctx.contentResolver,
                        SETTING_RECENTS_STACKED_STYLE,
                        0,
                    ) == 1
                } catch (_: Throwable) {
                    false
                }
            }
            XposedBridge.hookAllMethods(
                stateClass,
                "setRecentsRotation",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val ctx = XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                            if (stackedEnabled(ctx)) {
                                // 不再伪造 RecentsOrientedState 的方向值；只请求 Launcher Activity 竖屏，
                                // 让真实 Display 旋转完成后的 OrientationHandler 与矩阵自然一致。
                                try {
                                    (ctx as? android.app.Activity)?.requestedOrientation =
                                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                } catch (_: Throwable) {}
                            }
                        } catch (_: Throwable) {}
                    }
                },
            )
            // 不强行伪造 displayRotation，避免旋转矩阵不一致。
            // 原生 RotationHelper 会用 Handler 重设 Activity.requestedOrientation，
            // 直接调用会被它覆盖；在回调入口把请求固定为 PORTRAIT。
            val rotationCallback = XposedHelpers.findClassIfExists(
                "com.android.launcher3.states.RotationHelper\$\$0",
                classLoader,
            )
            if (rotationCallback != null) {
                XposedBridge.hookAllMethods(
                    rotationCallback,
                    "handleMessage",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val msg = param.args[0] as? android.os.Message ?: return
                                val helper = try {
                                    XposedHelpers.getObjectField(param.thisObject, "f4362c")
                                } catch (_: Throwable) {
                                    XposedHelpers.getObjectField(param.thisObject, "c")
                                }
                                val act = XposedHelpers.getObjectField(helper, "mActivity") as? Context
                                if (stackedEnabled(act)) msg.what = 1
                            } catch (_: Throwable) {}
                        }
                    },
                )
            }
            val rotationHelperClass = XposedHelpers.findClassIfExists(
                "com.android.launcher3.states.RotationHelper",
                classLoader,
            )
            if (rotationHelperClass != null) {
                XposedBridge.hookAllMethods(
                    rotationHelperClass,
                    "notifyChange",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                val ctx = XposedHelpers.getObjectField(param.thisObject, "mActivity") as? Context
                                if (!stackedEnabled(ctx)) return
                                val handler = XposedHelpers.getObjectField(
                                    param.thisObject,
                                    "mRequestOrientationHandler",
                                ) as? android.os.Handler ?: return
                                handler.sendEmptyMessage(1)
                            } catch (_: Throwable) {}
                        }
                    },
                )
            }
            // 最终兜底：Launcher 进程内所有对 NexusLauncherActivity 的方向请求
            // 在堆叠样式开启时统一归一为竖屏，避免 RotationHelper 后续覆盖。
            try {
                val activityClass = android.app.Activity::class.java
                val setOrientation = activityClass.getDeclaredMethod(
                    "setRequestedOrientation",
                    java.lang.Integer.TYPE,
                )
                XposedBridge.hookMethod(
                    setOrientation,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val act = param.thisObject as? Context ?: return
                                if (!act.javaClass.name.startsWith("com.google.android.apps.nexuslauncher")) return
                                if (stackedEnabled(act)) {
                                    param.args[0] = 1
                                }
                            } catch (_: Throwable) {}
                        }
                    },
                )
            } catch (t: Throwable) {
                XposedBridge.log("$TAG activity orientation override failed: ${t.message}")
            }
            // 横屏手势进入后台：在 Recents 手势动画刚开始时就请求 Launcher
            // 转竖屏，而不是等转场结束；否则 Shell 已按横屏算好 live tile 矩阵。
            try {
                fun findLauncherActivity(ctx: Context?): android.app.Activity? {
                    var c: Context? = ctx
                    while (c is android.content.ContextWrapper) {
                        if (c is android.app.Activity) return c
                        c = c.baseContext
                    }
                    return c as? android.app.Activity
                }
                fun forcePortrait(act: android.app.Activity?) {
                    if (act == null || !stackedEnabled(act)) return
                    if (act.requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) return
                    try {
                        val helper = XposedHelpers.getObjectField(act, "mRotationHelper")
                        val handler = XposedHelpers.getObjectField(
                            helper,
                            "mRequestOrientationHandler",
                        ) as? android.os.Handler
                        if (handler != null) {
                            handler.sendEmptyMessage(1)
                        }
                    } catch (_: Throwable) {}
                    try {
                        act.requestedOrientation =
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } catch (_: Throwable) {}
                }
                val recentsViewClassForGesture = RecentsCompat.require("RecentsView", classLoader)
                XposedBridge.hookAllMethods(
                    recentsViewClassForGesture,
                    "onGestureAnimationStart",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                val v = param.thisObject as? View ?: return
                                val act = findLauncherActivity(v.context)
                                forcePortrait(act)
                            } catch (_: Throwable) {}
                        }
                    },
                )
                XposedBridge.hookAllMethods(
                    recentsViewClassForGesture,
                    "onGestureAnimationEnd",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                val v = param.thisObject as? View ?: return
                                forcePortrait(findLauncherActivity(v.context))
                            } catch (_: Throwable) {}
                        }
                    },
                )
                val otherConsumerClass = XposedHelpers.findClassIfExists(
                    "com.android.quickstep.inputconsumers.OtherActivityInputConsumer",
                    classLoader,
                )
                if (otherConsumerClass != null) {
                    XposedBridge.hookAllMethods(
                        otherConsumerClass,
                        "onMotionEvent",
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                try {
                                    val ev = param.args[0] as? android.view.MotionEvent ?: return
                                    if (ev.actionMasked != android.view.MotionEvent.ACTION_DOWN) return
                                    val cw = param.thisObject as? android.content.ContextWrapper ?: return
                                    forcePortrait(findLauncherActivity(cw.baseContext))
                                } catch (_: Throwable) {}
                            }
                        },
                    )
                }
                // Recents 按钮 / 三次导航键不会经过手势 start；RecentsView 真正显示时
                // 强制 Launcher 请求竖屏，避免从横屏 App 直接进入横屏平铺概览。
                for (visibilityMethod in arrayOf("setVisibility", "onWindowVisibilityChanged", "onVisibilityAggregated")) {
                    XposedBridge.hookAllMethods(
                        recentsViewClassForGesture,
                        visibilityMethod,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                try {
                                    val v = param.thisObject as? View ?: return
                                    val visible = when (visibilityMethod) {
                                        "onVisibilityAggregated" -> param.args.firstOrNull() as? Boolean == true
                                        "onWindowVisibilityChanged" -> v.windowVisibility == View.VISIBLE && v.isShown
                                        else -> v.visibility == View.VISIBLE && v.isShown
                                    }
                                    if (!visible) return
                                    val act = findLauncherActivity(v.context)
                                    forcePortrait(act)
                                    } catch (_: Throwable) {}
                            }
                        },
                    )
                }
            } catch (_: Throwable) {}
        } catch (t: Throwable) {
            XposedBridge.log("$TAG portrait stack lock hook failed: ${t.message}")
        }
    }

    /** 堆叠样式开启时，Launcher 恢复前台始终请求竖屏（横屏设备进入后台也保持竖屏形态）。 */
    private fun refreshRecentsPortrait(recentsView: View) {
        try { XposedHelpers.callMethod(recentsView, "updateOrientationHandler", true) } catch (_: Throwable) {}
        try { applyOffsets(recentsView as? ViewGroup ?: return) } catch (_: Throwable) {}
    }

    private fun hookLauncherPortrait(classLoader: ClassLoader) {
        try {
            val launcherClass = XposedHelpers.findClassIfExists(
                "com.google.android.apps.nexuslauncher.NexusLauncherActivity",
                classLoader,
            ) ?: android.app.Activity::class.java
            val hook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val activity = param.thisObject as? android.app.Activity ?: return
                        if (!activity.javaClass.name.startsWith("com.google.android.apps.nexuslauncher")) return
                        val stacked = Settings.Secure.getInt(
                            activity.contentResolver,
                            SETTING_RECENTS_STACKED_STYLE,
                            0,
                        ) == 1
                        val target = if (stacked) {
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        } else {
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                        if (activity.requestedOrientation != target) {
                            activity.requestedOrientation = target
                        }
                    } catch (_: Throwable) {}
                }
            }
            // onResume 可能由子类/父类覆写，逐级 hook 类层次中声明的方法。
            var c: Class<*>? = launcherClass
            while (c != null && c != android.app.Activity::class.java) {
                XposedBridge.hookAllMethods(c, "onResume", hook)
                XposedBridge.hookAllMethods(c, "onCreate", hook)
                XposedBridge.hookAllMethods(c, "onStart", hook)
                XposedBridge.hookAllMethods(c, "onConfigurationChanged", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val act = param.thisObject as? android.app.Activity ?: return
                            if (!act.javaClass.name.startsWith("com.google.android.apps.nexuslauncher")) return
                            if (Settings.Secure.getInt(act.contentResolver, SETTING_RECENTS_STACKED_STYLE, 0) != 1) return
                            // 配置变化时取消可能误判成 HOME 退出的卡片淡出 plan，并恢复所有 TaskView alpha。
                            RecentsCardMotion.cancelForTaskLaunch()
                            var cc: Class<*>? = act.javaClass
                            var rv: android.view.ViewGroup? = null
                            while (cc != null && rv == null) {
                                for (f in cc.declaredFields) {
                                    try {
                                        f.isAccessible = true
                                        val v = f.get(act)
                                        if (v is android.view.ViewGroup && v.javaClass.name.contains("RecentsView")) { rv = v; break }
                                    } catch (_: Throwable) {}
                                }
                                cc = cc.superclass
                            }
                            val group = rv ?: return
                            group.alpha = 1f
                            for (i in 0 until group.childCount) {
                                val child = group.getChildAt(i)
                                if (child.javaClass.name.contains("TaskView")) child.alpha = 1f
                            }
                            android.util.Log.i("DualQuickPanel", "[DualQuickPanel] recents config-change restored TaskView alpha children=${group.childCount}")
                        } catch (_: Throwable) {}
                    }
                })
                c = c.superclass
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG launcher portrait lock failed: ${t.message}")
        }
    }

    private fun install(classLoader: ClassLoader) {
        val recentsClass = RecentsCompat.require("RecentsView", classLoader)
        val taskViewClass = RecentsCompat.require("TaskView", classLoader)
        try {
            TaskTransform.init(taskViewClass)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG TaskTransform.init failed: ${t.message}")
        }

        hookRecentsAfter(recentsClass, "updatePageOffsets")
        hookRecentsAfter(recentsClass, "updateCurveProperties")
        hookRecentsAfter(recentsClass, "onScrollChanged")
        hookHideClearAll(recentsClass, classLoader)
        hookIconAppChipDraw(classLoader)
        hookRecentsContentAlphaReset(recentsClass)
        hookTaskSize(classLoader)
        hookTaskSimulatorCapture(classLoader)
        hookTaskViewZGuard(taskViewClass)
        try {
            RecentsCardMotion.install(classLoader)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG overview motion install failed: ${t.stackTraceToString()}")
        }
        hookDisableGoogleFeed(classLoader)
        hookLauncherDesktopTouchTrace(classLoader)
        hookSystemUiProxyStatusTouch(classLoader)
        hookLauncherHomeStatusPull(classLoader)
        hookDoubleTapSleep(classLoader)
        // 堆叠后台锁定竖屏：这两个锁向实现此前已存在但没有在 install 中挂载。
        try { RecentsRotationLock.installLauncher(classLoader) } catch (t: Throwable) { XposedBridge.log("$TAG rotation lock: $t") }
        hookPortraitStackLock(classLoader)
        hookLauncherPortrait(classLoader)
        hookTaskLaunchRelease(classLoader)
        hookDeepLeftClickFocus(taskViewClass)
        // 横屏兜底方案：不再锁方向；横屏时由 applyOffsets 直接交还原生布局。

        // 原曲线缩放实现由本模块接管；只按方法名匹配，不写死被混淆的参数类型。
        try {
            val effectsClass = RecentsCompat.find("RecentsViewScrollEffects", classLoader)
            if (effectsClass != null) {
                XposedBridge.hookAllMethods(
                    effectsClass,
                    "applyCurveScaleToTaskViewsInternal",
                    object : XC_MethodReplacement() {
                        override fun replaceHookedMethod(param: MethodHookParam): Any? {
                            // 置空原缩放，由 applyOffsets 的 offset 公式接管。
                            return null
                        }
                    },
                )
                // PAGE_ZOOM_FACTOR 的 setter 会立即调用上面的缩放函数；
                // 一并置空，避免任何版本里它绕过 applyCurveScale 直接写 curveScale。
                XposedBridge.hookAllMethods(
                    effectsClass,
                    "setPageZoomFactor",
                    object : XC_MethodReplacement() {
                        override fun replaceHookedMethod(param: MethodHookParam): Any? = null
                    },
                )
                XposedBridge.log("$TAG curve effects replaced")
            } else {
                XposedBridge.log("$TAG RecentsViewScrollEffects not found; curve effects left untouched")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG curve effects hook failed: ${t.stackTraceToString()}")
        }

        // RecentsViewUtils.updateCurvedPropertiesForHandheld 在部分版本里负责
        // 手持模式曲线缩放；即使当前 APK 是空实现也显式置空，彻底切断原生缩放。
        try {
            val utilsClass = RecentsCompat.find("RecentsViewUtils", classLoader)
            if (utilsClass != null) {
                val n = XposedBridge.hookAllMethods(
                    utilsClass,
                    "updateCurvedPropertiesForHandheld",
                    object : XC_MethodReplacement() {
                        override fun replaceHookedMethod(param: MethodHookParam): Any? = null
                    },
                ).size
                XposedBridge.log("$TAG updateCurvedPropertiesForHandheld no-op x$n")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG RecentsViewUtils hook failed: ${t.stackTraceToString()}")
        }

        // TaskView.applyScale / applyTranslationX 每次都会重算原值。
        // 在它们执行完以后，用最近一次缓存的 offset 结果覆盖回来。
        try {
            XposedBridge.hookAllMethods(
                taskViewClass,
                "applyScale",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val view = param.thisObject as? View ?: return
                            // 目标卡启动期间由原生动画驱动 translation/scale，不能再用旧缓存钉死。
                            if (taskLaunchInProgress && launchKeepCache && view === launchingTaskView) return
                            if (DEBUG_RAW_TASK_LOG) {
                                XposedBridge.log(
                                    "$TAG rawScale id=${System.identityHashCode(view)} " +
                                        "native=${view.scaleX} stacked=$stackedEnabled",
                                )
                            }
                            val cache = cachedFor(view) ?: return
                            if (!isEligible(view)) return
                            val nativeScale = view.scaleX
                            // Card-only motion may freeze the final stacked
                            // scale during enter/exit; otherwise keep composing
                            // native transition scale with our relative scale.
                            val combinedScale = RecentsCardMotion.absoluteScaleFor(view)
                                ?: layoutScaleFor(view)
                                ?: when {
                                    // 启动过渡期间相邻卡片不能钉死在绝对缓存位置；
                                    // 保留其堆叠基准缩放，同时叠加原生退场缩放动画。
                                    taskLaunchInProgress && launchKeepCache ->
                                        nativeScale * cache[INDEX_SCALE]
                                    stableAbsoluteHost === view.parent -> cache[INDEX_SCALE]
                                    dismissingHost === view.parent && !isBeingDismissed(view) ->
                                        cache[INDEX_SCALE]
                                    else -> nativeScale * cache[INDEX_SCALE]
                                }
                            view.scaleX = combinedScale
                            view.scaleY = combinedScale
                            if (DEBUG_SCALE_LOG && SystemClock.uptimeMillis() - lastApplyScaleLog > 400L) {
                                lastApplyScaleLog = SystemClock.uptimeMillis()
                                XposedBridge.log(
                                    "$TAG applyScale native=${nativeScale} final=${view.scaleX} expected=${cache[INDEX_SCALE]}",
                                )
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG applyScale after hook failed: ${t.message}")
                        }
                    }
                },
            )
            XposedBridge.hookAllMethods(
                taskViewClass,
                "applyTranslationX",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val view = param.thisObject as? View ?: return
                            // 与 applyScale 一致：被点击目标卡交还原生启动动画。
                            if (taskLaunchInProgress && launchKeepCache && view === launchingTaskView) return
                            if (DEBUG_RAW_TASK_LOG) {
                                XposedBridge.log(
                                    "$TAG rawTx id=${System.identityHashCode(view)} " +
                                        "native=${view.translationX} stacked=$stackedEnabled",
                                )
                            }
                            val cache = cachedFor(view) ?: return
                            if (!isEligible(view)) return
                            // Card-only motion may substitute an absolute
                            // translation (focus spring / frozen exit); when no
                            // choreography owns this view, keep native + stack.
                            val motionAbs = RecentsCardMotion.absoluteTranslationFor(view)
                            view.translationX = motionAbs ?: layoutTranslationFor(view)
                                ?: when {
                                    // 启动时原生会推动相邻卡退场；用相对堆叠基准叠加，
                                    // 不再用绝对 cache 把 Telegram 等相邻卡钉在原地。
                                    taskLaunchInProgress && launchKeepCache ->
                                        view.translationX + cache[INDEX_TRANSLATION_X]
                                    stableAbsoluteHost === view.parent -> cache[INDEX_TRANSLATION_X]
                                    dismissingHost === view.parent && !isBeingDismissed(view) ->
                                        cache[INDEX_TRANSLATION_X] +
                                            ((dismissingHost?.scrollX ?: 0) - dismissScrollBaseline)
                                    else -> view.translationX + cache[INDEX_TRANSLATION_X]
                                }
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG applyTranslationX after hook failed: ${t.message}")
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG TaskView transform hooks failed: ${t.stackTraceToString()}")
        }
        XposedBridge.log("$TAG installed")
    }

    /**
     * 标题胶囊由原生 IconAppChipView 绘制；堆叠模式下把 draw 置空，
     * 但 View 仍在布局中，点击/长按菜单等逻辑保持不变。
     * 关闭堆叠时调用原始 draw，让原生胶囊恢复。
     */
    private fun hookIconAppChipDraw(classLoader: ClassLoader) {
        try {
            val chipClass = RecentsCompat.find("IconAppChipView", classLoader)
            if (chipClass == null) {
                XposedBridge.log("$TAG IconAppChipView not found")
                return
            }
            val originalDraw = chipClass.getDeclaredMethod("draw", Canvas::class.java)
            val count = XposedBridge.hookAllMethods(
                chipClass,
                "draw",
                object : XC_MethodReplacement() {
                    override fun replaceHookedMethod(param: MethodHookParam): Any? {
                        return try {
                            if (stackedEnabled) {
                                null
                            } else {
                                XposedBridge.invokeOriginalMethod(
                                    originalDraw,
                                    param.thisObject,
                                    param.args,
                                )
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG chip draw hook failed: ${t.message}")
                            null
                        }
                    }
                },
            ).size
            XposedBridge.log("$TAG IconAppChipView.draw replaced x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG IconAppChipView hook failed: ${t.stackTraceToString()}")
        }
    }

    /** 退出淡出归零后重置文字状态，下一次进入时焦点应用名可以重新淡入。 */
    private fun hookRecentsContentAlphaReset(recentsClass: Class<*>) {
        try {
            val count = XposedBridge.hookAllMethods(
                recentsClass,
                "setContentAlpha",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val alpha = (param.args.getOrNull(0) as? Number)?.toFloat()
                                ?: return
                            if (alpha <= 0.01f) resetAllOverlayLabels()
                        } catch (_: Throwable) {}
                    }
                },
            ).size
            XposedBridge.log("$TAG contentAlpha label reset hooked x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG contentAlpha label reset hook failed: ${t.message}")
        }
    }

    /**
     * 删除独立的“全部清除”按钮，但保留 ClearAllButton 这个子页面，
     * 避免移除 View 破坏 RecentsView/PagedView 的页数和滚动范围。
     */
    private fun hookHideClearAll(recentsClass: Class<*>, classLoader: ClassLoader) {
        try {
            val clearClass = RecentsCompat.find("ClearAllButton", classLoader)
            if (clearClass != null) {
                XposedBridge.hookAllMethods(
                    clearClass,
                    "draw",
                    object : XC_MethodReplacement() {
                        override fun replaceHookedMethod(param: MethodHookParam): Any? = null
                    },
                )
                val alphaNames = arrayOf(
                    "setContentAlpha",
                    "setVisibilityAlpha",
                    "setScrollAlpha",
                    "setDismissAlpha",
                )
                var nameIndex = 0
                while (nameIndex < alphaNames.size) {
                    val methodName = alphaNames[nameIndex]
                    try {
                        XposedBridge.hookAllMethods(
                            clearClass,
                            methodName,
                            object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    try {
                                        if (param.args.isNotEmpty()) param.args[0] = 0f
                                    } catch (t: Throwable) {
                                        XposedBridge.log("$TAG ClearAllButton.$methodName failed: ${t.message}")
                                    }
                                }
                            },
                        )
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG ClearAllButton.$methodName hook failed: ${t.message}")
                    }
                    nameIndex++
                }
                XposedBridge.hookAllMethods(
                    clearClass,
                    "onLayout",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                val view = param.thisObject as? View ?: return
                                view.isClickable = false
                                view.isFocusable = false
                                view.importantForAccessibility =
                                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            } catch (t: Throwable) {
                                XposedBridge.log("$TAG ClearAllButton.onLayout failed: ${t.message}")
                            }
                        }
                    },
                )
                XposedBridge.log("$TAG ClearAllButton hidden")
            } else {
                XposedBridge.log("$TAG ClearAllButton not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG ClearAllButton hook failed: ${t.stackTraceToString()}")
        }

        // 不再滚到 ClearAllButton 页；applyLoadPlan 与每次 onLayout 后重新确保。
        try {
            val disallowHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val recentsView = param.thisObject as? ViewGroup ?: return
                        XposedHelpers.callMethod(recentsView, "setDisallowScrollToClearAll", true)
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG setDisallowScrollToClearAll failed: ${t.message}")
                    }
                }
            }
            XposedBridge.hookAllMethods(recentsClass, "applyLoadPlan", disallowHook)
            XposedBridge.hookAllMethods(recentsClass, "onLayout", disallowHook)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG disallow clear-all page hook failed: ${t.stackTraceToString()}")
        }
    }

    /**
     * A. 在任务尺寸源头缩小焦点卡片并下移：
     * RecentsView 的卡片布局与 TaskViewSimulator 目标矩形都来自
     * BaseContainerInterface.calculateTaskSize，因此在这里改 outRect，
     * 上滑窗口动画和静止卡片会使用同一个新目标。
     */
    private fun hookTaskSize(classLoader: ClassLoader) {
        try {
            val containerClass = XposedHelpers.findClassIfExists(
                "com.android.quickstep.BaseContainerInterface",
                classLoader,
            )
            if (containerClass == null) {
                XposedBridge.log("$TAG BaseContainerInterface not found")
                return
            }
            val count = XposedBridge.hookAllMethods(
                containerClass,
                "calculateTaskSize",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            applyTaskSizeReduction(param)
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG calculateTaskSize after hook failed: ${t.message}")
                        }
                    }
                },
            ).size
            XposedBridge.log("$TAG calculateTaskSize hooked x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG calculateTaskSize hook failed: ${t.stackTraceToString()}")
        }
    }

    private fun applyTaskSizeReduction(param: MethodHookParam) {
        if (param.args.size < 4) return
        val dp = param.args[1] ?: return
        val outRect = param.args[2] as? Rect ?: return
        val deviceProperties = try {
            XposedHelpers.getObjectField(dp, "deviceProperties")
        } catch (_: Throwable) {
            null
        }
        val heightPx = intField(dp, "heightPx") ?: intField(deviceProperties, "heightPx")
        if (heightPx == null) {
            XposedBridge.log("$TAG DeviceProfile heightPx not found; task size unchanged")
            return
        }
        val height = heightPx
        // 字段名按不同版本回退；读不到时按手机处理，但大屏/平板属性可用时跳过。
        val isTablet = boolField(dp, "isTablet") == true ||
            boolField(deviceProperties, "isTablet") == true ||
            boolField(deviceProperties, "isLargeScreen") == true
        if (isTablet) {
            if (DEBUG_TASK_SIZE_LOG) {
                XposedBridge.log("$TAG calculateTaskSize skipped on tablet/large screen")
            }
            return
        }
        val w = outRect.width()
        val h = outRect.height()
        if (w <= 0 || h <= 0) return
        val cx = outRect.exactCenterX()
        val cy = outRect.exactCenterY()
        val newW = w * TASK_SIZE_SCALE
        val newH = h * TASK_SIZE_SCALE
        val cyNew = cy + height * TASK_CENTER_SHIFT_FACTOR
        outRect.set(
            (cx - newW / 2f).roundToInt(),
            (cyNew - newH / 2f).roundToInt(),
            (cx + newW / 2f).roundToInt(),
            (cyNew + newH / 2f).roundToInt(),
        )

        if (DEBUG_TASK_SIZE_LOG) {
            XposedBridge.log(
                "$TAG calculateTaskSize outRect=$outRect class=${param.thisObject.javaClass.simpleName}",
            )
            // 读取上滑目的地长度，确认缩放后的任务矩形仍能给出合理距离。
            // getSwipeUpDestinationAndLength 内部会再次调用 calculateTaskSize，
            // 用 inSwipeUpProbe 防递归，并传入 Rect 副本。
            if (!inSwipeUpProbe &&
                param.thisObject.javaClass.simpleName.contains("LauncherActivityInterface")
            ) {
                inSwipeUpProbe = true
                try {
                    val probeRect = Rect(outRect)
                    val destination = XposedHelpers.callMethod(
                        param.thisObject,
                        "getSwipeUpDestinationAndLength",
                        dp,
                        param.args[0],
                        probeRect,
                        param.args[3],
                    ) as? Int
                    XposedBridge.log(
                        "$TAG swipeUpDestination=$destination probeRect=$probeRect",
                    )
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG swipeUpDestination failed: ${t.message}")
                } finally {
                    inSwipeUpProbe = false
                }
            }
        }
    }

    private fun intField(target: Any?, name: String): Int? {
        if (target == null) return null
        return try {
            XposedHelpers.getIntField(target, name)
        } catch (_: Throwable) {
            null
        }
    }

    private fun boolField(target: Any?, name: String): Boolean? {
        if (target == null) return null
        return try {
            XposedHelpers.getBooleanField(target, name)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 仅用于 E 的转场诊断：TaskViewSimulator 通常挂在 AbsSwipeUpHandler
     * 而不是 RecentsView 上，因此通过它每帧的 apply(TransformParams)
     * 捕获一个弱引用，再读取 getCurrentRect()。不参与任何计算。
     */
    private fun hookTaskSimulatorCapture(classLoader: ClassLoader) {
        if (!DEBUG_TRANSITION_LOG) return
        try {
            val simulatorClass = XposedHelpers.findClassIfExists(
                "com.android.quickstep.util.TaskViewSimulator",
                classLoader,
            )
            if (simulatorClass == null) {
                XposedBridge.log("$TAG TaskViewSimulator not found for logging")
                return
            }
            val count = XposedBridge.hookAllMethods(
                simulatorClass,
                "apply",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val simulator = param.thisObject as? Any ?: return
                            lastSimulator = WeakReference(simulator)
                        } catch (_: Throwable) {}
                    }
                },
            ).size
            XposedBridge.log("$TAG TaskViewSimulator capture x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG TaskViewSimulator capture failed: ${t.message}")
        }
    }

    /**
     * 优化“最近任务 → 桌面”的退出动画。
     *
     * 原生 RecentsAtomicAnimationFactory.applyOverviewToHomeAnimConfig 在
     * 有任务卡片时把 RECENTS_SCALE_PROPERTY(index 6) 和 CONTENT_ALPHA
     * (index 9) 的插值器设为 FINAL_FRAME：卡片在转场期间完全静止，
     * 最后一帧才突然消失，导致硬切。这里只替换这两个插值器为 Material
     * FAST_OUT_SLOW_IN，让卡片在原生转场时长内平滑淡出（若目标状态带
     * 缩放变化，也会随同一曲线平滑过渡），不改动原生动画的起止值、时长
     * 或状态流转。
     */
    private fun hookSmoothOverviewExit(classLoader: ClassLoader) {
        try {
            val factoryClass = XposedHelpers.findClassIfExists(
                "com.android.quickstep.util.RecentsAtomicAnimationFactory",
                classLoader,
            )
            if (factoryClass == null) {
                XposedBridge.log("$TAG RecentsAtomicAnimationFactory not found")
                return
            }
            val smooth = PathInterpolator(0.4f, 0.0f, 0.2f, 1.0f)
            val count = XposedBridge.hookAllMethods(
                factoryClass,
                "applyOverviewToHomeAnimConfig",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            if (param.args.size < 4) return
                            val config = param.args[1] ?: return
                            val interpolators = XposedHelpers.getObjectField(
                                config,
                                "mInterpolators",
                            ) ?: return
                            // 6 = RECENTS_SCALE_PROPERTY，9 = CONTENT_ALPHA。
                            java.lang.reflect.Array.set(interpolators, 6, smooth)
                            java.lang.reflect.Array.set(interpolators, 9, smooth)
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG smooth exit patch failed: ${t.message}")
                        }
                    }
                },
            ).size
            XposedBridge.log("$TAG overview exit smoothing hooked x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG overview exit smoothing hook failed: ${t.stackTraceToString()}")
        }
    }

    /**
     * 滑动时原生 TaskView.updateTaskViewState -> TaskContainer.refreshOverlay
     * -> TaskOverlay.reset 会把已启用堆叠的 TaskView translationZ 重置为 0。
     * 在它下一次 applyOffsets 之前，Z 相同的旧卡片会按子 View 顺序绘制，
     * 导致左侧旧卡片某一帧盖住当前卡片。
     *
     * 这里守住 View.setTranslationZ：只对缓存中仍有堆叠 Z 的 TaskView，
     * 把被原生清零的值立即恢复；自身写入、失活/重置时缓存已被移除，
     * 不会触发恢复。
     */
    private fun hookTaskViewZGuard(taskViewClass: Class<*>) {
        try {
            val count = XposedBridge.hookAllMethods(
                View::class.java,
                "setTranslationZ",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            // 启动过渡由原生动画控制层级；不能再把 translationZ 强制写回旧堆叠缓存。
                            if (taskLaunchInProgress) return
                            val view = param.thisObject as? View ?: return
                            if (!taskViewClass.isInstance(view)) return
                            val cache = lastResults[view] ?: return
                            val expected = cache[INDEX_Z]
                            if (abs(view.translationZ - expected) <= 0.01f) return
                            if (!isEligible(view)) return
                            view.translationZ = expected
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG Z guard failed: ${t.message}")
                        }
                    }
                },
            ).size
            XposedBridge.log("$TAG TaskView Z guard hooked x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG TaskView Z guard hook failed: ${t.message}")
        }
    }

    private fun hookRecentsAfter(recentsClass: Class<*>, methodName: String) {
        try {
            val count = XposedBridge.hookAllMethods(
                recentsClass,
                methodName,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val recentsView = param.thisObject as? ViewGroup ?: return
                            applyOffsets(recentsView)
                            // applyOffsets 写完本帧堆叠 tx 后立刻同步 running live tile，同一帧同一来源。
                            syncRunningLiveTile(recentsView)
                            logDragCheck(recentsView)
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG $methodName after hook failed: ${t.message}")
                        }
                    }
                },
            ).size
            XposedBridge.log("$TAG hooked $methodName x$count")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG hook $methodName failed: ${t.stackTraceToString()}")
        }
    }

    /**
     * 计算并写入所有卡片的堆叠状态。
     * 只在该方法的 hook 回调里执行（主线程），不创建任何线程。
     */
    /** 横向拖动、惯性滚动、snap 动画进行中时交还原生布局。 */
    private fun isRecentsScrollActive(recentsView: ViewGroup): Boolean {
        try {
            if (XposedHelpers.callMethod(recentsView, "isHandlingTouch") == true) return true
        } catch (_: Throwable) {}
        try {
            if (XposedHelpers.callMethod(recentsView, "isPageInTransition") == true) return true
        } catch (_: Throwable) {}
        try {
            val scroller = XposedHelpers.getObjectField(recentsView, "mScroller")
            if (XposedHelpers.callMethod(scroller, "isFinished") == false) return true
        } catch (_: Throwable) {}
        return false
    }

    private fun applyOffsets(recentsView: ViewGroup) {
        if (PassDedup.skip(recentsView)) return
        readSettingsIfNeeded(recentsView.context)
        val landscape = try {
            recentsView.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        } catch (_: Throwable) {
            false
        }
        if (taskLaunchInProgress) return
        if (!stackedEnabled || isSplitSelecting(recentsView)) {
            scrollInteractionSuspended = false
            deactivateAll()
            return
        }
        if (landscape) {
            // 系统正在从横屏 App 旋转回竖屏给 NexusLauncherActivity 的过渡帧：
            // 跳过本次堆叠绘制（避免 90° 撕裂），但不要清空已有状态，
            // 等 onConfigurationChanged 回到 ORIENTATION_PORTRAIT 后立即重绘。
            return
        }
        // 拖动/惯性滚动期间继续由模块驱动堆叠几何，保持堆叠外观。
        scrollInteractionSuspended = false
        // 横向切卡期间隐藏独立的运行中 App live surface：它的位置由
        // TaskViewSimulator 维护，与模块绝对堆叠 transform 不同步时会
        // 在卡片移动时露出与卡片分离的 App 内容。隐藏后使用卡片内快照，
        // 滚动停止后恢复原生 live tile。
        val width = recentsView.width.toFloat()
        val height = recentsView.height.toFloat()
        val count = try {
            (XposedHelpers.callMethod(recentsView, "getTaskViewCount") as? Int) ?: 0
        } catch (_: Throwable) {
            0
        }
        if (width <= 0f || height <= 0f || count <= 0) {
            deactivateAll()
            return
        }
        val pageSpacing = try {
            (XposedHelpers.callMethod(recentsView, "getPageSpacing") as? Int)?.toFloat() ?: 0f
        } catch (_: Throwable) {
            0f
        }
        val scrollCenter = recentsView.scrollX + width / 2f
        val quickSwitchGesture = isQuickSwitchGesture(recentsView)
        // 横向拖动/惯性滚动期间原生状态机可能处于 transition，但模块必须
        // 继续用绝对堆叠几何驱动卡片，不能退回原生平铺分量。
        val stable = !isTransitioning(recentsView) || isRecentsScrollActive(recentsView)
        // 转场期间不强制竖屏 handler，让首张 App 卡片按原生横屏手势动画显示；
        // 堆叠后台稳定后再启用竖屏锁定。
        portraitLockEngaged = stable && stackedEnabled
        if (portraitLockEngaged) {
            try {
                (recentsView.context as? android.app.Activity)?.requestedOrientation =
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } catch (_: Throwable) {}
        }
        // 横屏真实手势进入时，RecentsView 在锁定前可能已按原生横屏方向用
        // 纵向主轴排好页（scrollY != 0 / TaskView.top 递增）。只要检测到
        // 仍处于纵向页布局，就让原生按 PORTRAIT 重排一次。
        if (stable && stackedEnabled &&
            (recentsView.scrollY != 0 || (recentsView.scrollX == 0 && count > 1))
        ) {
            if (!portraitRealignScheduled) {
                portraitRealignScheduled = true
                recentsView.postDelayed({
                    portraitRealignScheduled = false
                    if (portraitLockEngaged && recentsView.isAttachedToWindow) {
                        try {
                            // updateOrientationHandler 是父类 RecentsView 的
                            // private 方法，XposedHelpers.callMethod 按运行时
                            // 类 LauncherRecentsView 找不到，需沿父类反射调用。
                            var cc: Class<*>? = recentsView.javaClass
                            while (cc != null) {
                                try {
                                    val m = cc.getDeclaredMethod(
                                        "updateOrientationHandler",
                                        java.lang.Boolean.TYPE,
                                    )
                                    m.isAccessible = true
                                    m.invoke(recentsView, true)
                                    break
                                } catch (_: NoSuchMethodException) {
                                    cc = cc.superclass
                                }
                            }
                        } catch (_: Throwable) {}
                        applyOffsets(recentsView)
                    }
                }, 450L)
            }
        }
        var anyDismissing = false
        var currentDismissZone = Int.MIN_VALUE
        var d = 0
        while (d < count) {
            val tv = try {
                XposedHelpers.callMethod(recentsView, "getTaskViewAt", d) as? View
            } catch (_: Throwable) {
                null
            }
            if (tv != null && isBeingDismissed(tv)) {
                anyDismissing = true
                val tw = tv.width.toFloat()
                if (tw > 0f && pageSpacing >= 0f) {
                    val tStep = tw + pageSpacing
                    if (tStep > 0f) {
                        val to = ((tv.left + tw / 2f) - scrollCenter) / tStep
                        currentDismissZone = when {
                            to > 0.5f -> 1
                            to < -0.5f -> -1
                            else -> 0
                        }
                    }
                }
                break
            }
            d++
        }
        if (anyDismissing) {
            if (dismissingHost !== recentsView) {
                dismissScrollBaseline = recentsView.scrollX
                dismissedZone = currentDismissZone
                // 快速连续 dismiss 时，不能把上一张移除后仍在进行的邻居补位
                // 动画一并清空；只释放本次正在被划走的卡片自身 motion，
                // 让原生 dismiss 动画接管它，其余卡片继续平滑补位。
                val motionIt = layoutMotions.entries.iterator()
                while (motionIt.hasNext()) {
                    val e = motionIt.next()
                    if (isBeingDismissed(e.key)) motionIt.remove()
                }
            }
            dismissingHost = recentsView
        } else if (dismissingHost === recentsView) {
            dismissingHost = null
            dismissLiveBase.clear()
        }
        if (stable && !anyDismissing) {
            stableAbsoluteHost = recentsView
        } else if (stableAbsoluteHost === recentsView) {
            stableAbsoluteHost = null
        }
        val previousScrollX = lastScrollX[recentsView]
        val previousCount = lastCounts[recentsView]
        val scrollDeltaForReflow = if (previousScrollX != null) {
            (recentsView.scrollX - previousScrollX).toFloat()
        } else {
            0f
        }
        val countDecreasedForReflow = !anyDismissing && previousCount != null &&
            count < previousCount && stable
        val reflowZone = dismissedZone
        if (countDecreasedForReflow) dismissedZone = Int.MIN_VALUE
        if (!anyDismissing) {
            lastScrollX[recentsView] = recentsView.scrollX
            lastCounts[recentsView] = count
        }
        // 标题覆盖层会伸出卡片顶部；关闭裁剪，确保它完整显示。
        recentsView.clipChildren = false
        recentsView.clipToPadding = false
        val logThisFrame = DEBUG_SCALE_LOG &&
            SystemClock.uptimeMillis() - lastScaleLog > 200L
        if (logThisFrame) lastScaleLog = SystemClock.uptimeMillis()
        var i = 0
        while (i < count) {
            val taskView = try {
                XposedHelpers.callMethod(recentsView, "getTaskViewAt", i) as? View
            } catch (_: Throwable) {
                null
            }
            if (taskView != null) {
                if (!isEligible(taskView)) {
                    deactivateTask(taskView)
                } else {
                    // Dismiss 中的卡片保持进入拖动前的堆叠缓存，原地叠加
                    // 原生 dismiss 动画；不再逐帧按滚动位置重算并覆盖。
                    if (anyDismissing && lastResults.containsKey(taskView)) {
                        // 正在被划走的卡片交给原生 dismiss 动画，不能被之前的
                        // 补位 motion 覆盖；其他邻居的 motion 保留并继续推进。
                        if (isBeingDismissed(taskView)) layoutMotions.remove(taskView)
                        i++
                        continue
                    }
                    val cardWidth = taskView.width.toFloat()
                    val step = cardWidth + pageSpacing
                    if (cardWidth > 0f && step > 0f) {
                        val oldNaturalLeft = lastLefts[taskView]
                        lastLefts[taskView] = taskView.left
                        // 卡片自然中心：只读 left/width，不读 translationX。
                        val naturalCenterX = taskView.left + cardWidth / 2f
                        val o = (naturalCenterX - scrollCenter) / step
                        val absO = abs(o)

                        // 运行中的任务在焦点附近保持原生窗口的最终位置与缩放；
                        // 侧滑快速切换手势期间也只处理其他卡片。
                        val running = isRunningTask(taskView)
                        if (running && (absO < RUNNING_FOCUS_EPSILON || quickSwitchGesture)) {
                            val oldCache = lastResults.remove(taskView)
                            if (oldCache != null) {
                                if (oldCache[INDEX_HIDDEN] == 1f) {
                                    taskView.visibility = View.VISIBLE
                                }
                                taskView.translationZ = 0f
                                // 缓存已移除，after hook 不再覆盖；让原生重新写入。
                                XposedHelpers.callMethod(taskView, "applyScale")
                                XposedHelpers.callMethod(taskView, "applyTranslationX")
                            }
                            updateTitleOverlay(recentsView, taskView, width, height, absO)
                            i++
                            continue
                        }

                        // C. 只保留“相对于焦点卡片”的堆叠效果。
                        // 焦点卡片本身的 0.935 缩放与 +0.027H 已经由
                        // BaseContainerInterface.calculateTaskSize（A）提供。
                        val out = if (o >= 0f) {
                            StackGeometry.right(o, width, pageSpacing)
                        } else {
                            StackGeometry.left(o, cardWidth, width, pageSpacing)
                        }
                        val scale = out.scale
                        val translationX = out.tx
                        val z = out.z

                        // 复用同一个 FloatArray，避免滚动时每帧分配对象。
                        val cache = lastResults[taskView]
                            ?: FloatArray(4).also { lastResults[taskView] = it }
                        val previousScale = taskView.scaleX

                        (taskView as? ViewGroup)?.let {
                            it.clipChildren = false
                            it.clipToPadding = false
                        }
                        taskView.pivotX = cardWidth / 2f
                        taskView.pivotY = taskView.height / 2f
                        if (stable) {
                            // 统一写入路径：只写缓存并调用原生 apply*，由
                            // after hook 合成“原生分量 + 堆叠分量”，不再用
                            // 绝对值覆盖原生 dismiss/补位动画。
                            val oldCache = lastResults[taskView]?.copyOf()
                            TaskTransform.commit(taskView, cache, translationX, scale, z)
                            var motion = layoutMotions[taskView]
                            val wasLeftStacked = oldCache != null &&
                                oldCache[INDEX_SCALE] < 0.999f &&
                                oldCache[INDEX_TRANSLATION_X] > 1f
                            val shouldReflowThisCard = when (reflowZone) {
                                // 划掉右侧较新卡：只让右侧候补卡滑入，焦点与左侧完全不动
                                1 -> o > 0.5f
                                // 划掉左侧非当前卡：只让其左侧候补叠层补位
                                -1 -> o < -0.5f
                                // 划掉焦点卡：新焦点从左侧叠放位升起，其余左卡上移
                                0 -> o < -0.5f || wasLeftStacked
                                else -> false
                            }
                            if (motion == null && countDecreasedForReflow && oldCache != null &&
                                shouldReflowThisCard
                            ) {
                                val isRightCandidate = o > 0.5f
                                val startTx = if (isRightCandidate) {
                                    translationX + step
                                } else {
                                    oldCache[INDEX_TRANSLATION_X] +
                                        (oldNaturalLeft?.let { it - taskView.left } ?: 0) +
                                        scrollDeltaForReflow
                                }
                                val startScale = if (isRightCandidate) 1f else oldCache[INDEX_SCALE]
                                val startZ = oldCache[INDEX_Z]
                                if (abs(startTx - translationX) > 0.5f ||
                                    abs(startScale - scale) > 0.002f
                                ) {
                                    motion = LayoutMotion(
                                        fromTx = startTx,
                                        fromScale = startScale,
                                        fromZ = startZ,
                                        toTx = translationX,
                                        toScale = scale,
                                        toZ = z,
                                        start = SystemClock.uptimeMillis(),
                                    ).also { layoutMotions[taskView] = it }
                                }
                            }
                            if (motion != null) {
                                val now = SystemClock.uptimeMillis()
                                motion.toTx = translationX
                                motion.toScale = scale
                                motion.toZ = z
                                val p = ((now - motion.start).toFloat() / motion.duration)
                                    .coerceIn(0f, 1f)
                                val e = p * p * (3f - 2f * p)
                                taskView.translationX =
                                    motion.fromTx + (motion.toTx - motion.fromTx) * e
                                val s = motion.fromScale + (motion.toScale - motion.fromScale) * e
                                taskView.scaleX = s
                                taskView.scaleY = s
                                taskView.translationZ =
                                    motion.fromZ + (motion.toZ - motion.fromZ) * e
                                if (p >= 1f) {
                                    layoutMotions.remove(taskView)
                                    taskView.translationX = translationX
                                    taskView.scaleX = scale
                                    taskView.scaleY = scale
                                    taskView.translationZ = z
                                } else {
                                    recentsView.postOnAnimation { applyOffsets(recentsView) }
                                }
                            }
                        } else {
                            // 过渡期间只更新缓存，由 RecentsCardMotion 的
                            // desired* 决定每帧显示值。
                            cache[INDEX_TRANSLATION_X] = translationX
                            cache[INDEX_SCALE] = scale
                            cache[INDEX_Z] = z
                        }

                        // 4) 可见性只在稳定状态应用；转场期间保持 VISIBLE。
                        val shouldHide = stable && out.hide
                            && layoutMotions[taskView] == null
                        if (shouldHide) {
                            taskView.visibility = View.INVISIBLE
                            cache[INDEX_HIDDEN] = 1f
                        } else {
                            if (cache[INDEX_HIDDEN] == 1f || taskView.visibility == View.INVISIBLE) {
                                taskView.visibility = View.VISIBLE
                            }
                            cache[INDEX_HIDDEN] = 0f
                        }

                        // 5) 原生 chip 的 draw 已替换为空实现；这里维护自建覆盖层。
                        updateTitleOverlay(
                            recentsView,
                            taskView,
                            width,
                            height,
                            absO,
                        )
                        if (logThisFrame) {
                            XposedBridge.log(
                                "$TAG scale o=${"%.3f".format(o)} before=$previousScale " +
                                    "expected=$scale final=${taskView.scaleX} " +
                                "tx=$translationX z=$z ty=${taskView.translationY}",
                            )
                        }
                    }
                }
            }
            i++
        }
        logTransitionFrame(recentsView)
    }

    private data class OverlayHolder(
        val container: LinearLayout,
        val iconView: ImageView,
        val textView: TextView,
        var width: Int = 0,
        var height: Int = 0,
        var sourceDrawable: Drawable? = null,
        var sourceState: Drawable.ConstantState? = null,
        var textShown: Boolean = false,
    )

    /**
     * 每个 TaskView 只创建一次 LinearLayout(ImageView + TextView)，作为
     * TaskView 的子 View；它随 TaskView 一起缩放、平移，不单独算屏幕位置。
     */
    private fun updateTitleOverlay(
        recentsView: ViewGroup,
        taskView: View,
        width: Float,
        height: Float,
        absO: Float,
    ) {
        try {
            val containers = XposedHelpers.callMethod(taskView, "getTaskContainers") as? List<*>
            var firstChip: View? = null
            if (containers != null) {
                var idx = 0
                while (idx < containers.size) {
                    val container = containers[idx]
                    idx++
                    if (container == null) continue
                    val chip = XposedHelpers.callMethod(container, "getIconView") as? View
                    if (chip != null) {
                        // 原生胶囊的 draw 已被置空；invalidate 让它已有的显示列表
                        // 立即失效，避免缓存里残留上一次绘制的白色胶囊。
                        chip.invalidate()
                        // draw 置空后 RenderNode 仍可能按 elevation 绘制胶囊轮廓阴影；
                        // 暂时把 elevation 归零，关闭堆叠时恢复。
                        if (!originalChipElevations.containsKey(chip)) {
                            originalChipElevations[chip] = chip.elevation
                        }
                        if (chip.elevation != 0f) chip.elevation = 0f
                        if (firstChip == null) firstChip = chip
                    }
                }
            }
            if (firstChip == null) return
            val holder = overlays[taskView] ?: createOverlay(taskView, firstChip, width, height)
                ?.also { overlays[taskView] = it }
                ?: return
            syncOverlay(holder, taskView, firstChip, width, height)
            holder.container.visibility = View.VISIBLE
            // 邻居只保留图标；应用名只在最接近视口中心的当前卡片上显示，
            // 焦点切换时通过淡入淡出 + 轻微上移出现/消失。
            holder.iconView.alpha = 1f - ICON_ALPHA_DROP * min(absO, 1f)
            // 标题层必须与卡片同一个 applyOffsets 帧：不能启动下一帧才推进的
            // ViewPropertyAnimator，否则快滑焦点交接时文字/图标会晚一拍。
            // 按本帧刚算出的 absO 连续插值 alpha 与滑入/滑出位移。
            val past = (absO - FOCUS_TEXT_THRESHOLD).coerceAtLeast(0f)
            val labelProgress = (1f - past / OVERLAY_LABEL_FADE_RANGE).coerceIn(0f, 1f)
            val offset = height * TEXT_SLIDE_FACTOR
            val label = holder.textView
            label.animate().cancel()
            label.alpha = labelProgress
            label.translationY = if (absO < FOCUS_TEXT_THRESHOLD) {
                (1f - labelProgress) * offset
            } else {
                -(1f - labelProgress) * offset
            }
            holder.textShown = absO < FOCUS_TEXT_THRESHOLD
        } catch (t: Throwable) {
            XposedBridge.log("$TAG overlay failed: ${t.message}")
        }
    }

    private fun animateLabelVisibility(
        holder: OverlayHolder,
        show: Boolean,
        height: Float,
    ) {
        try {
            val label = holder.textView
            label.animate().cancel()
            val offset = height * TEXT_SLIDE_FACTOR
            if (show) {
                if (label.alpha <= 0.01f) label.translationY = offset
                label.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(TEXT_SHOW_DURATION_MS)
                    .setInterpolator(PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f))
                    .start()
            } else {
                label.animate()
                    .alpha(0f)
                    .translationY(-offset)
                    .setDuration(TEXT_HIDE_DURATION_MS)
                    .setInterpolator(PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f))
                    .start()
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG label animation failed: ${t.message}")
        }
    }

    private fun resetOverlayLabel(holder: OverlayHolder) {
        try {
            holder.textView.animate().cancel()
            holder.textView.alpha = 0f
            holder.textView.translationY = 0f
            holder.textShown = false
        } catch (_: Throwable) {}
    }

    private fun resetAllOverlayLabels() {
        try {
            val iterator = overlays.values.iterator()
            while (iterator.hasNext()) resetOverlayLabel(iterator.next())
        } catch (_: Throwable) {}
    }

    private fun createOverlay(
        taskView: View,
        chip: View,
        width: Float,
        height: Float,
    ): OverlayHolder? {
        return try {
            val context = taskView.context
            val iconSize = (width * OVERLAY_ICON_FACTOR).toInt().coerceAtLeast(1)
            val textSize = width * OVERLAY_TEXT_FACTOR
            val gap = (width * OVERLAY_TEXT_GAP_FACTOR).toInt()
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.TRANSPARENT)
                clipChildren = false
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val iconView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.TRANSPARENT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val textView = TextView(context).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize)
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                includeFontPadding = false
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPaddingRelative(gap, 0, 0, 0)
                setShadowLayer(6f, 0f, 2f, 0x66000000)
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            container.addView(
                iconView,
                LinearLayout.LayoutParams(iconSize, iconSize),
            )
            container.addView(
                textView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    iconSize,
                ),
            )
            val parent = taskView as? ViewGroup ?: return null
            parent.addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    iconSize,
                ),
            )
            val holder = OverlayHolder(container, iconView, textView, width.toInt(), height.toInt())
            syncOverlay(holder, taskView, chip, width, height)
            holder
        } catch (t: Throwable) {
            XposedBridge.log("$TAG create overlay failed: ${t.message}")
            null
        }
    }

    private fun syncOverlay(
        holder: OverlayHolder,
        taskView: View,
        chip: View,
        width: Float,
        height: Float,
    ) {
        val iconSize = (width * OVERLAY_ICON_FACTOR).toInt().coerceAtLeast(1)
        if (holder.width != width.toInt() || holder.height != height.toInt() ||
            holder.container.height != iconSize
        ) {
            holder.width = width.toInt()
            holder.height = height.toInt()
            holder.iconView.layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            val lp = holder.container.layoutParams
            if (lp != null) {
                lp.height = iconSize
                holder.container.layoutParams = lp
            }
            holder.textView.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                iconSize,
            )
            holder.textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, width * OVERLAY_TEXT_FACTOR)
            holder.textView.setPaddingRelative(
                (width * OVERLAY_TEXT_GAP_FACTOR).toInt(),
                0,
                0,
                0,
            )
        }
        val sourceDrawable = try {
            XposedHelpers.callMethod(chip, "getDrawable") as? Drawable
        } catch (_: Throwable) {
            null
        }
        // getDrawable() 返回的是原生 IconView 正在使用的同一个 Drawable 实例。
        // 转场时原生 IconView 会修改它的缩放/边界；若直接塞进覆盖层 ImageView，
        // 两个 ImageView 会争用同一个 Drawable 的 bounds，导致图标瞬间变小。
        // 因此给覆盖层创建独立副本，只跟随原 Drawable 的身份或 ConstantState 更新。
        val sourceState = sourceDrawable?.constantState
        if (holder.sourceDrawable !== sourceDrawable || holder.sourceState !== sourceState) {
            holder.sourceDrawable = sourceDrawable
            holder.sourceState = sourceState
            val overlayDrawable = try {
                sourceState?.newDrawable()?.mutate() ?: sourceDrawable
            } catch (_: Throwable) {
                sourceDrawable
            }
            holder.iconView.setImageDrawable(overlayDrawable)
        }
        val title = findChipText(chip)
        if (!android.text.TextUtils.equals(holder.textView.text, title)) {
            holder.textView.text = title
        }
        // 相对 TaskView 的局部坐标：左边 = 0.03 × 卡片宽，底边 = 卡片顶边 − 0.012H。
        holder.container.x = taskView.width * OVERLAY_LEFT_INSET_FACTOR
        holder.container.y = -height * OVERLAY_BOTTOM_GAP_FACTOR - iconSize
    }

    private fun findChipText(view: View): CharSequence {
        if (view is TextView) return view.text ?: ""
        if (view is ViewGroup) {
            var i = 0
            while (i < view.childCount) {
                val text = findChipText(view.getChildAt(i))
                if (text.isNotEmpty()) return text
                i++
            }
        }
        return ""
    }

    private fun cachedFor(view: View): FloatArray? {
        readSettingsIfNeeded(view.context)
        if (!stackedEnabled) return null
        if (taskLaunchInProgress && !launchKeepCache) return null
        if (scrollInteractionSuspended) return null
        try {
            if (view.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            ) return null
        } catch (_: Throwable) {}
        return lastResults[view]
    }

    /**
     * 排除不参与堆叠的卡片：
     * - 网格模式 isGridTask()
     * - 正在被拖动关闭 / dismiss：isBeingDismissed()
     * - DesktopTaskView
     */
    private fun isEligible(taskView: View): Boolean {
        return try {
            if (taskView.javaClass.simpleName.contains("Desktop")) return false
            val grid = XposedHelpers.callMethod(taskView, "isGridTask") as? Boolean ?: false
            if (grid) return false
            // 正在 dismiss 的卡片仍保留堆叠缓存：FIX1 的 after hook 会把
            // dismiss 的原生位移/缩放与堆叠分量合成，不能在这里把缓存删掉，
            // 否则非当前卡（左侧叠放卡）一开始拖动就会跳回原生位置。
            true
        } catch (_: Throwable) {
            true
        }
    }

    private fun isBeingDismissed(taskView: View): Boolean {
        return try {
            XposedHelpers.callMethod(taskView, "isBeingDismissed") as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isRunningTask(taskView: View): Boolean {
        return try {
            (XposedHelpers.callMethod(taskView, "isRunningTask") as? Boolean) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    /** 侧滑快速切换应用：当前手势终点带有 isForQuickSwitch。 */
    private fun isQuickSwitchGesture(recentsView: ViewGroup): Boolean {
        return try {
            val target = XposedHelpers.getObjectField(recentsView, "mCurrentGestureEndTarget")
                ?: return false
            XposedHelpers.getBooleanField(target, "isForQuickSwitch")
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 运行中的任务在概览中由 live tile 单独绘制，其位置来自
     * TaskViewSimulator.taskPrimaryTranslation；原生 updatePageOffsets 只会
     * 写入基于页面滚动的基准值，不包含本模块对 TaskView 叠加的水平位移。
     * 因此在 updatePageOffsets 后把运行卡片的 translationX 加到模拟器
     * primary translation 上，让 live surface 与 TaskView 完全重合，
     * 右侧较新卡片就能安全压住焦点卡片而不出现背景缝。
     */
    private fun scheduleLaunchState(taskView: View) {
        try {
            val rv = XposedHelpers.callMethod(taskView, "getRecentsView") as? ViewGroup ?: return
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            for (d in longArrayOf(0L, 50L, 120L, 200L)) {
                handler.postDelayed({
                    try {
                        XposedBridge.log(
                            "$TAG recents launch-state t=${d}ms planActive=${RecentsCardMotion.isPlanActive()} " +
                                "launchKeepCache=$launchKeepCache taskLaunchInProgress=$taskLaunchInProgress " +
                                "launching=${launchingTaskView?.let { System.identityHashCode(it) }} " +
                                "rvScale=${rv.scaleX} rvTx=${rv.translationX} rvScrollX=${rv.scrollX} " +
                                "rvPivotX=${rv.pivotX} targetLeft=${taskView.left} " +
                                "targetTx=${taskView.translationX} targetScale=${taskView.scaleX} targetAlpha=${taskView.alpha}",
                        )
                    } catch (_: Throwable) {}
                }, d)
            }
        } catch (_: Throwable) {}
    }

    private fun logDragCheck(recentsView: ViewGroup) {
        try {
            if (!stackedEnabled) return
            val now = SystemClock.uptimeMillis()
            if (now - lastDragCheckLog < 100L) return
            if (!isRecentsScrollActive(recentsView)) return
            val running = XposedHelpers.callMethod(recentsView, "getRunningTaskView") as? View ?: return
            val cache = lastResults[running] ?: return
            val tw = running.width.toFloat()
            val ps = (try { XposedHelpers.callMethod(recentsView, "getPageSpacing") as? Int } catch (_: Throwable) { 0 })?.toFloat() ?: 0f
            val step = tw + ps
            val rel = if (step > 0f) ((running.left + tw / 2f) - (recentsView.scrollX + recentsView.width / 2f)) / step else 0f
            val livePrimary = try {
                val handles = XposedHelpers.callMethod(recentsView, "getRemoteTargetHandles") as? Array<*>
                val sim = handles?.firstOrNull { it != null }?.let { XposedHelpers.callMethod(it, "getTaskViewSimulator") }
                val primary = sim?.let { XposedHelpers.getObjectField(it, "taskPrimaryTranslation") }
                primary?.let { XposedHelpers.getFloatField(it, "value") }
            } catch (_: Throwable) { null }
            val skippedReason = when {
                taskLaunchInProgress -> "launch"
                !stackedEnabled -> "disabled"
                else -> "none"
            }
            lastDragCheckLog = now
            XposedBridge.log("$TAG recents drag-check rel=${"%.4f".format(rel)} tx=${"%.3f".format(cache[INDEX_TRANSLATION_X])} livePrimary=$livePrimary skippedReason=$skippedReason")
        } catch (_: Throwable) {}
    }

    private fun syncRunningLiveTile(recentsView: ViewGroup) {
        try {
            // 候补/运行任务从右侧卡片点入 App 时，原生启动动画会驱动
            // TaskViewSimulator；期间绝不能再写 primaryTranslation。
            if (taskLaunchInProgress) return
            val handles = XposedHelpers.callMethod(
                recentsView,
                "getRemoteTargetHandles",
            ) as? Array<*> ?: return
            val runningTask = XposedHelpers.callMethod(
                recentsView,
                "getRunningTaskView",
            ) as? View
            // 只添加本模块的相对偏移。转场期间 runningTask.translationX
            // 还包含原生逐帧位移，而模拟器的 primaryTranslation 本身已有
            // 原生动画，重复相加会让 live tile 偏移两倍。
            val customTx = if (stackedEnabled && runningTask != null &&
                isEligible(runningTask)
            ) {
                lastResults[runningTask]?.get(INDEX_TRANSLATION_X) ?: 0f
            } else {
                0f
            }
            var i = 0
            while (i < handles.size) {
                val handle = handles[i]
                if (handle != null) {
                    val simulator = try {
                        XposedHelpers.callMethod(handle, "getTaskViewSimulator")
                    } catch (_: Throwable) {
                        null
                    }
                    if (simulator != null) {
                        val primary = XposedHelpers.getObjectField(
                            simulator,
                            "taskPrimaryTranslation",
                        )
                        val base = XposedHelpers.getFloatField(primary, "value")
                        val host = dismissingHost
                        val freezeLive = host != null && runningTask != null &&
                            !isBeingDismissed(runningTask) && stackedEnabled
                        if (freezeLive && host != null) {
                            var stored = dismissLiveBase[primary]
                            if (stored == null) {
                                stored = base
                                dismissLiveBase[primary] = stored
                            }
                            XposedHelpers.setFloatField(
                                primary,
                                "value",
                                stored + (host.scrollX - dismissScrollBaseline),
                            )
                        } else {
                            val liveTranslation = if (stackedEnabled && runningTask != null &&
                                isEligible(runningTask)
                            ) {
                                RecentsCardMotion.liveTileTranslationFor(recentsView, runningTask)
                            } else {
                                null
                            }
                            // 正常堆叠滚动时 TaskView after hook 写入的是绝对堆叠
                            // translationX；Live Tile 必须使用同一个绝对缓存 tx，
                            // 不能再叠加原生 base，否则两者会随 scroll 分离。
                            val sameFrameAbsolute = if (stackedEnabled && runningTask != null &&
                                isEligible(runningTask) && stableAbsoluteHost === recentsView
                            ) {
                                lastResults[runningTask]?.get(INDEX_TRANSLATION_X)
                            } else null
                            XposedHelpers.setFloatField(
                                primary,
                                "value",
                                liveTranslation ?: sameFrameAbsolute ?: (base + customTx),
                            )
                        }
                    }
                }
                i++
            }
        } catch (_: Throwable) {}
    }

    /**
     * E. 转场（手势仍进行或 RecentsView 尚未完全显示）期间，按帧记录
     * 运行中 TaskView 的屏幕位置/缩放，以及 TaskViewSimulator.getCurrentRect()。
     * 8ms 节流近似 60fps；只记录日志，不参与任何动画计算。
     */
    private fun logTransitionFrame(recentsView: ViewGroup) {
        if (!DEBUG_TRANSITION_LOG) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTransitionLog < 8L) return
        lastTransitionLog = now
        try {
            val ongoing = try {
                (XposedHelpers.callMethod(recentsView, "isGestureAnimationOngoing") as? Boolean) ?: false
            } catch (_: Throwable) {
                false
            }
            if (!ongoing && recentsView.alpha >= 0.99f) return
            val running = try {
                XposedHelpers.callMethod(recentsView, "getRunningTaskView") as? View
            } catch (_: Throwable) {
                null
            } ?: return
            val location = IntArray(2)
            running.getLocationOnScreen(location)
            val left = location[0].toFloat()
            val top = location[1].toFloat()
            // getLocationOnScreen 已包含父容器变换；视觉宽高还要乘上父容器的
            // 累计缩放，才能与 TaskViewSimulator.getCurrentRect() 的屏幕矩形比较。
            var globalScaleX = 1f
            var globalScaleY = 1f
            var node: View? = running
            while (node != null) {
                globalScaleX *= node.scaleX
                globalScaleY *= node.scaleY
                node = node.parent as? View
            }
            val right = left + running.width * globalScaleX
            val bottom = top + running.height * globalScaleY

            var simulatorRect: RectF? = null
            val handles = try {
                XposedHelpers.callMethod(recentsView, "getRemoteTargetHandles") as? Array<*>
            } catch (_: Throwable) {
                null
            }
            if (handles != null) {
                var j = 0
                while (j < handles.size) {
                    val handle = handles[j]
                    if (handle != null) {
                        val simulator = try {
                            XposedHelpers.callMethod(handle, "getTaskViewSimulator")
                        } catch (_: Throwable) {
                            null
                        }
                        val rect = try {
                            simulator?.let { XposedHelpers.callMethod(it, "getCurrentRect") as? RectF }
                        } catch (_: Throwable) {
                            null
                        }
                        if (rect != null) {
                            simulatorRect = rect
                            break
                        }
                    }
                    j++
                }
            }
            if (simulatorRect == null) {
                val simulator = lastSimulator?.get()
                if (simulator != null) {
                    simulatorRect = try {
                        XposedHelpers.callMethod(simulator, "getCurrentRect") as? RectF
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
            val error = simulatorRect?.let {
                "dLeft=${abs(left - it.left)} dTop=${abs(top - it.top)} " +
                    "dRight=${abs(right - it.right)} dBottom=${abs(bottom - it.bottom)}"
            } ?: "simulatorRect=null"
            XposedBridge.log(
                "$TAG transition ongoing=$ongoing alpha=${recentsView.alpha} " +
                    "runningBounds=[$left,$top,$right,$bottom] scale=${running.scaleX} " +
                    "globalScale=$globalScaleX " +
                    "simulatorRect=$simulatorRect $error",
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG transition log failed: ${t.message}")
        }
    }

    private fun isSplitSelecting(recentsView: ViewGroup): Boolean {
        return try {
            (XposedHelpers.callMethod(recentsView, "isSplitSelectionActive") as? Boolean) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 进入/退出最近任务转场期间不复用我们的缩放；否则会打断启动/退出动画。
     * isGestureAnimationOngoing() 覆盖上滑/下滑手势阶段；alpha 用来识别淡入淡出。
     */
    private fun isTransitioning(recentsView: ViewGroup): Boolean {
        if (!recentsView.isAttachedToWindow || recentsView.alpha < 0.99f) return true
        // 桌面→概览的 LauncherState 转场（不经过手势 handler）动画的是
        // RecentsView.CONTENT_ALPHA，而不是 View.alpha。它从 0 过渡到 1，
        // 期间同样必须保留原生 TaskView 转场。
        val contentAlpha = try {
            (XposedHelpers.callMethod(recentsView, "getContentAlpha") as? Number)
                ?.toFloat() ?: 1f
        } catch (_: Throwable) {
            1f
        }
        if (contentAlpha < 0.995f) return true
        return try {
            (XposedHelpers.callMethod(recentsView, "isGestureAnimationOngoing") as? Boolean) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun readSettingsIfNeeded(context: Context) {
        val now = SystemClock.uptimeMillis()
        if (now - lastSettingCheck < SETTING_CHECK_INTERVAL_MS) return
        lastSettingCheck = now
        try {
            stackedEnabled = Settings.Secure.getInt(
                context.contentResolver,
                SETTING_RECENTS_STACKED_STYLE,
                0,
            ) == 1
        } catch (_: Throwable) {
            stackedEnabled = false
        }
    }

    /** 关闭开关、进入转场、分屏选择或清空全部任务时，还原原生卡片状态。 */
    private fun deactivateAll() {
        try {
            val st = Throwable().stackTrace.drop(1).take(5).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            android.util.Log.i("DualQuickPanel", "[DualQuickPanel] recents deactivateAll stack=$st")
        } catch (_: Throwable) {}
        dismissingHost = null
        stableAbsoluteHost = null
        dismissLiveBase.clear()
        layoutMotions.clear()
        if (lastResults.isEmpty()) return
        val views = lastResults.keys.toTypedArray()
        var i = 0
        while (i < views.size) {
            val view = views[i]
            val cache = lastResults.remove(view)
            resetTask(view, cache?.get(INDEX_HIDDEN) == 1f)
            i++
        }
        lastResults.clear()
    }

    private fun deactivateTask(taskView: View) {
        val cache = lastResults.remove(taskView)
        if (cache != null) resetTask(taskView, cache[INDEX_HIDDEN] == 1f)
    }

    private fun resetTask(taskView: View, hiddenByUs: Boolean) {
        try {
            if (hiddenByUs) taskView.visibility = View.VISIBLE
            taskView.translationZ = 0f
            restoreNativeTitle(taskView)
            // 缓存已移除，applyScale/applyTranslationX 的 after hook 不会再覆盖。
            XposedHelpers.callMethod(taskView, "applyScale")
            XposedHelpers.callMethod(taskView, "applyTranslationX")
        } catch (_: Throwable) {}
    }

    private fun restoreNativeTitle(taskView: View) {
        try {
            val containers = XposedHelpers.callMethod(taskView, "getTaskContainers") as? List<*>
            if (containers != null) {
                var i = 0
                while (i < containers.size) {
                    val container = containers[i]
                    if (container != null) {
                        val chip = XposedHelpers.callMethod(container, "getIconView") as? View
                        if (chip != null) {
                            originalChipElevations.remove(chip)?.let { chip.elevation = it }
                            chip.invalidate()
                        }
                    }
                    i++
                }
            }
            overlays[taskView]?.let {
                resetOverlayLabel(it)
                it.container.visibility = View.GONE
            }
        } catch (_: Throwable) {}
    }

    companion object {
        private const val TAG = "[DualQuickPanel] recents"
        private const val PACKAGE_LAUNCHER = "com.google.android.apps.nexuslauncher"

        // ===== 可调参数（全部集中在这里） =====

        /** 左侧压缩系数：xTarget = -W × PEEK_FACTOR × (1 - DECAY^|o|)。 */
        private const val PEEK_FACTOR = 0.22f

        /** 左侧旧卡片的中心偏移衰减底数：0.18^|o|。 */
        private const val DECAY = 0.18f

        /** A：焦点任务在尺寸源头缩小 0.935，并下移 0.027H。 */
        private const val TASK_SIZE_SCALE = 0.935f
        private const val TASK_CENTER_SHIFT_FACTOR = 0.027f

        /** 运行中的任务 |o| 小于该阈值时不写入相对变换，保持原生窗口一致。 */
        private const val RUNNING_FOCUS_EPSILON = 0.01f

        /** 左侧更旧卡片每远一格乘 0.94，最低不小于 0.90；参考图二更紧的旧卡压缩。 */
        private const val LEFT_SCALE_DECAY = 0.94f
        private const val LEFT_MIN_SCALE_FACTOR = 0.90f

        /** 右侧较新卡片向左压住焦点卡片的屏幕宽度比例（参考图二约 0.096W）。 */
        private const val RIGHT_OVERLAP_FACTOR = 0.096f

        /** 层级步进：translationZ = o × 10；左侧为负（在后），右侧为正（在前）。 */
        private const val Z_STEP = 10f

        /** 可见范围：o < -3 或 o > 2.5 的卡片设为 INVISIBLE，回到范围恢复。 */
        private const val LEFT_VISIBILITY_LIMIT = -3f
    private const val OVERLAY_LABEL_FADE_RANGE = 0.20f
        private const val RIGHT_VISIBILITY_LIMIT = 2.5f

        /** 标题覆盖层：图标 0.09W，文字 0.04W，左边距 0.03×卡片宽，底边距卡片顶 0.012H。 */
        private const val OVERLAY_ICON_FACTOR = 0.09f
        private const val OVERLAY_TEXT_FACTOR = 0.04f
        private const val OVERLAY_LEFT_INSET_FACTOR = 0.03f
        private const val OVERLAY_BOTTOM_GAP_FACTOR = 0.012f
        private const val OVERLAY_TEXT_GAP_FACTOR = 0.015f

        /** 邻居图标透明度：1 - 0.4×min(|o|, 1)。 */
        private const val ICON_ALPHA_DROP = 0.4f

        /** 仅当前焦点卡片显示应用名；|o| 超过一半时视为切换到下一张。 */
        private const val FOCUS_TEXT_THRESHOLD = 0.5f
        private const val TEXT_SHOW_DURATION_MS = 200L
        private const val TEXT_HIDE_DURATION_MS = 150L
        /** 名称出现时从下方滑入、消失时向上滑出，距离为 0.008H。 */
        private const val TEXT_SLIDE_FACTOR = 0.008f

        /** 临时 scale 日志开关；验证完成后设为 false，需要排查时再打开。 */
        private const val DEBUG_SCALE_LOG = false

        /** A/E 的临时诊断日志：打印任务矩形、上滑目的地以及转场帧的位置/缩放误差。 */
        private const val DEBUG_TASK_SIZE_LOG = false
        private const val DEBUG_TRANSITION_LOG = false
        private const val DEBUG_RAW_TASK_LOG = false

        /** 安全的设置缓存刷新间隔，避免每一帧读 Settings.Secure。 */
        private const val SETTING_CHECK_INTERVAL_MS = 400L

        private const val INDEX_TRANSLATION_X = 0
        private const val INDEX_SCALE = 1
        private const val INDEX_Z = 2
        private const val INDEX_HIDDEN = 3

        internal fun cachedScale(view: View): Float? {
            if (taskLaunchInProgress && !launchKeepCache) return null
            if (scrollInteractionSuspended) return null
            if (view.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            ) return null
            return lastResults[view]?.get(INDEX_SCALE)
        }

        internal fun cachedTranslationX(view: View): Float? {
            if (taskLaunchInProgress && !launchKeepCache) return null
            if (scrollInteractionSuspended) return null
            if (view.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            ) return null
            return lastResults[view]?.get(INDEX_TRANSLATION_X)
        }

        /** 正在处理 dismiss 手势的 RecentsView；结束后清空。 */
        @Volatile
        private var dismissingHost: ViewGroup? = null
        /** 稳定态（非 dismiss、非转场）使用绝对堆叠值，避免原生 scroll 分量重复叠加。 */
        @Volatile
        private var stableAbsoluteHost: ViewGroup? = null
        @Volatile
        private var portraitLockEngaged: Boolean = false
        @Volatile
        private var portraitRealignScheduled: Boolean = false
        @Volatile
        private var dismissScrollBaseline: Int = 0
        private val dismissLiveBase = WeakHashMap<Any, Float>()

        /** 方案 B：右侧较新卡刚起拖即改为聚焦，取消本次 dismiss 后清理瞬态。 */
        internal fun resetDismissState() {
            dismissingHost = null
            dismissScrollBaseline = 0
            dismissedZone = Int.MIN_VALUE
            dismissLiveBase.clear()
            layoutMotions.clear()
        }
        /** 本次被 dismiss 的卡原先所在区域：-1 左侧 / 0 焦点 / 1 右侧。 */
        private var dismissedZone: Int = Int.MIN_VALUE

        /** 卡片移除后，其余卡片从旧可见位姿平滑过渡到新堆叠位姿。 */
        private class LayoutMotion(
            val fromTx: Float,
            val fromScale: Float,
            val fromZ: Float,
            var toTx: Float,
            var toScale: Float,
            var toZ: Float,
            val start: Long,
            val duration: Long = 240L,
        )

        private val layoutMotions = WeakHashMap<View, LayoutMotion>()
        private val lastScrollX = WeakHashMap<ViewGroup, Int>()
        private val lastCounts = WeakHashMap<ViewGroup, Int>()
        private val lastLefts = WeakHashMap<View, Int>()

        /** 候补补位动画进行中：原生 apply* 的 after hook 也必须使用当前
         *  插值，否则原生每帧会把动画覆盖为最终缓存值（视觉瞬移）。 */
        internal fun layoutTranslationFor(view: View): Float? {
            val motion = layoutMotions[view] ?: return null
            if (SystemClock.uptimeMillis() - motion.start >= motion.duration) {
                // 过期 motion 必须释放，否则会永久覆盖 after hook，滚动时抽搐。
                layoutMotions.remove(view)
                return null
            }
            val p = ((SystemClock.uptimeMillis() - motion.start).toFloat() / motion.duration)
                .coerceIn(0f, 1f)
            val e = p * p * (3f - 2f * p)
            return motion.fromTx + (motion.toTx - motion.fromTx) * e
        }

        internal fun layoutScaleFor(view: View): Float? {
            val motion = layoutMotions[view] ?: return null
            if (SystemClock.uptimeMillis() - motion.start >= motion.duration) {
                layoutMotions.remove(view)
                return null
            }
            val p = ((SystemClock.uptimeMillis() - motion.start).toFloat() / motion.duration)
                .coerceIn(0f, 1f)
            val e = p * p * (3f - 2f * p)
            return motion.fromScale + (motion.toScale - motion.fromScale) * e
        }

        /** 每个 TaskView 最近一次由 offset 公式算出的 [translationX, scale, z, hidden]。 */
        private val lastResults = WeakHashMap<View, FloatArray>()

        /** TaskView -> 自建的 LinearLayout(ImageView + TextView) 覆盖层。 */
        private val overlays = WeakHashMap<View, OverlayHolder>()

        /** 临时归零前保存的原生 chip elevation；关闭堆叠时还原。 */
        private val originalChipElevations = WeakHashMap<View, Float>()

        @Volatile
        private var lastSettingCheck = 0L

        @Volatile
        private var lastScaleLog = 0L

        @Volatile
        private var lastApplyScaleLog = 0L

        @Volatile
        private var lastTransitionLog = 0L


        /** 仅用于 E 诊断的 TaskViewSimulator 弱引用。 */
        @Volatile
        private var lastSimulator: WeakReference<Any>? = null

        /** getSwipeUpDestinationAndLength 探测日志的递归保护。 */
        @Volatile
        private var inSwipeUpProbe = false

        @Volatile
        private var stackedEnabled = false
        @Volatile
        private var taskLaunchInProgress = false
        internal fun isTaskLaunchInProgress(): Boolean = taskLaunchInProgress
        private var lastDragCheckLog = 0L
        @Volatile
        private var scrollInteractionSuspended = false
        @Volatile
        private var launchKeepCache = false
        @Volatile
        private var launchingTaskView: View? = null
        @Volatile
        private var autoLaunchView: View? = null
        private var doubleTapFirstUpTime = 0L
        private var doubleTapFirstUpX = 0f
        private var doubleTapFirstUpY = 0f
        private var doubleTapDownX = 0f
        private var doubleTapDownY = 0f
        private var doubleTapGestureMoved = false
        private var doubleTapGestureMulti = false
    }
}
