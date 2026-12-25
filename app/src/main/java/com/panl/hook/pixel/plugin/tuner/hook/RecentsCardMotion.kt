package com.panl.hook.pixel.plugin.tuner.hook

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.Choreographer
import android.view.animation.LinearInterpolator
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.util.Locale
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Recent-task CARD-ONLY enter/exit motion for the non-gesture launcher ↔
 * Overview transition.
 *
 * Deliberately does NOT change StateManager duration, workspace scale/alpha,
 * wallpaper or blur. Native launcher state animation keeps running; a private
 * ValueAnimator choreographs only TaskView properties and Overview actions
 * alpha for 500ms (enter) / 350ms (exit).
 *
 * Every fix has an independent switch in the module SharedPreferences file
 * "recents_motion" (also mirrored through RecentsMotionProvider):
 *   fix_focus_slide   : focus card enters from +screenWidth with damped spring
 *   fix_others_delay  : non-focus cards fade in only from 60%, no travel
 *   fix_exit_fade     : all cards fade in place 1→0 over 350ms, frozen transforms
 *   fix_actions_delay : Overview actions fade in only during 80–100%
 *   card_motion_log   : per-frame TaskView diagnostics via XposedBridge
 */
internal object RecentsCardMotion {
    private const val TAG = "[DualQuickPanel] cardtrace"
    private const val MODULE_PACKAGE = "com.panl.hook.pixel.plugin.tuner"
    private const val PREFS_NAME = "recents_motion"
    private val PROVIDER_URI = Uri.parse("content://$MODULE_PACKAGE.recentsmotion/motion")
    private const val SETTING_CHECK_INTERVAL_MS = 400L
    /** 方案 B 已转正一次的 TaskView：紧接着的下一次上划必须放行原生 dismiss。 */
    private val redirectedCards = WeakHashMap<View, Long>()
    private val pendingPlan = ThreadLocal<TransitionPlan?>()
    private val applyingProperty = ThreadLocal<Boolean>()

    @Volatile
    private var activePlan: TransitionPlan? = null

    @Volatile
    private var lastStackedCheck = 0L

    @Volatile
    private var stackedCache = false

    private var generation = 0
    @Volatile private var diagUntil = 0L
    private var diagRv: WeakReference<ViewGroup>? = null
    private var diagLabel = ""
    private var diagPosted = false
    private val diagCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val rv = diagRv?.get()
            if (rv != null && SystemClock.uptimeMillis() <= diagUntil) {
                traceRaw(rv, diagLabel)
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                diagPosted = false
            }
        }
    }

    internal class TransitionPlan(
        val gen: Int,
        val entering: Boolean,
        var recentsView: ViewGroup?,
        val config: CardMotionConfig,
        val startedUptime: Long,
    ) {
        var fraction: Float = 0f
        var ownAnimator: ValueAnimator? = null
        var actionsProps: List<Any> = emptyList()
        var finished: Boolean = false
        /** 被中途取消的退场留下的当前卡片状态，新进场从这里继续。 */
        val start = WeakHashMap<View, CardSnapshot>()
    }

    fun install(classLoader: ClassLoader) {
        try {
            val stateManagerClass = XposedHelpers.findClass(
                "com.android.launcher3.statemanager.StateManager",
                classLoader,
            )
            val baseStateClass = XposedHelpers.findClass(
                "com.android.launcher3.statemanager.BaseState",
                classLoader,
            )
            val controllerClass = XposedHelpers.findClass(
                "com.android.launcher3.uioverrides.RecentsViewStateController",
                classLoader,
            )
            val stateAnimationConfigClass = XposedHelpers.findClass(
                "com.android.launcher3.states.StateAnimationConfig",
                classLoader,
            )
            val pendingAnimationClass = XposedHelpers.findClass(
                "com.android.launcher3.anim.PendingAnimation",
                classLoader,
            )
            val taskViewClass = RecentsCompat.require("TaskView", classLoader)
            val recentsViewClass = RecentsCompat.require("RecentsView", classLoader)
            val multiPropertyClass = XposedHelpers.findClass(
                "com.android.launcher3.util.MultiPropertyFactory\$MultiProperty",
                classLoader,
            )
            val launcherStateClass = XposedHelpers.findClass(
                "com.android.launcher3.LauncherState",
                classLoader,
            )
            val overviewState = XposedHelpers.getStaticObjectField(launcherStateClass, "OVERVIEW")
            val normalState = XposedHelpers.getStaticObjectField(launcherStateClass, "NORMAL")

            // Plan creation only. Native duration, interpolators, workspace and
            // depth animations are left byte-for-byte untouched.
            XposedHelpers.findAndHookMethod(
                stateManagerClass,
                "createAnimationToNewWorkspaceInternal",
                baseStateClass,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            prepare(param.thisObject, param.args.getOrNull(0), null, overviewState, normalState)
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG prepare failed: ${t.message}")
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                stateManagerClass,
                "createAtomicAnimation",
                baseStateClass,
                baseStateClass,
                stateAnimationConfigClass,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            prepare(
                                param.thisObject,
                                param.args.getOrNull(1),
                                param.args.getOrNull(2),
                                overviewState,
                                normalState,
                            )
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG atomic prepare failed: ${t.message}")
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                controllerClass,
                "setStateWithAnimation",
                Any::class.java,
                stateAnimationConfigClass,
                pendingAnimationClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            attach(param)
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG attach failed: ${t.message}")
                            finishPlan(activePlan, cancelled = true)
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                controllerClass,
                "setState",
                Any::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val plan = activePlan ?: return
                        // State end can arrive just before the last frame of
                        // our 350ms fade (f≈0.97). Let the fade reach alpha=0.
                        if (plan.ownAnimator?.isRunning == true) return
                        finishPlan(plan, cancelled = true)
                    }
                },
            )
            // User swipe-up that settles to HOME from Overview is driven by
            // AbsSwipeUpHandler, not by StateManager.createAtomicAnimation.
            // Start the same private in-place exit fade once the finger has
            // been released and the end target is settled.
            try {
                val swipeHandlerClass = XposedHelpers.findClass(
                    "com.android.quickstep.AbsSwipeUpHandler",
                    classLoader,
                )
                XposedHelpers.findAndHookMethod(
                    swipeHandlerClass,
                    "onSettledOnEndTarget",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                startSwipeHomeExit(param.thisObject)
                            } catch (_: Throwable) {}
                        }
                    },
                )
            } catch (_: Throwable) {}

            // Native alpha/animation writes land here; override only while a
            // plan is active and the relevant fix is enabled.
            XposedHelpers.findAndHookMethod(
                taskViewClass,
                "setAlpha",
                java.lang.Float.TYPE,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val view = param.thisObject as? View ?: return
                            if (LauncherRecentsHook.isTaskLaunchInProgress()) return
                            if (applyingProperty.get() == true) return
                            val plan = activePlan ?: return
                            val desired = desiredAlpha(plan, view) ?: return
                            if (abs(view.alpha - desired) > 0.0005f) {
                                applyingProperty.set(true)
                                try {
                                    view.alpha = desired
                                } finally {
                                    applyingProperty.set(false)
                                }
                            }
                        } catch (_: Throwable) {}
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                recentsViewClass,
                "setContentAlpha",
                java.lang.Float.TYPE,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val view = param.thisObject as? ViewGroup ?: return
                            if (applyingProperty.get() == true) return
                            val plan = activePlan ?: return
                            if (plan.recentsView !== view || plan.finished) return
                            // Our exit fade is 350ms, native state animation may
                            // end earlier and set RecentsView invisible. Keep it
                            // drawable until our private animator finishes.
                            if (!plan.entering && plan.config.fixExitFade &&
                                plan.fraction < 0.999f && view.visibility != View.VISIBLE
                            ) {
                                view.visibility = View.VISIBLE
                            }
                        } catch (_: Throwable) {}
                    }
                },
            )
            // Gesture return animates RecentsView.scaleX (0.81→1) and
            // TaskView.translationY (-240→0). Baseline exit is an in-place
            // alpha fade, so freeze root scale/translation and card Y while a
            // private plan is active.
            val rootScaleHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (LauncherRecentsHook.isTaskLaunchInProgress()) return
                    val v = param.thisObject as? View ?: return
                    if (applyingProperty.get() == true) return
                    val plan = activePlan ?: return
                    if (plan.finished || plan.recentsView !== v) return
                    try {
                        applyingProperty.set(true)
                        if (v.scaleX != 1f) v.scaleX = 1f
                        if (v.scaleY != 1f) v.scaleY = 1f
                    } catch (_: Throwable) {
                    } finally {
                        applyingProperty.set(false)
                    }
                }
            }
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "setScaleX",
                java.lang.Float.TYPE,
                rootScaleHook,
            )
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "setScaleY",
                java.lang.Float.TYPE,
                rootScaleHook,
            )
            val translationHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (LauncherRecentsHook.isTaskLaunchInProgress()) return
                    val v = param.thisObject as? View ?: return
                    if (applyingProperty.get() == true) return
                    val plan = activePlan ?: return
                    if (plan.finished) return
                    try {
                        val isRoot = plan.recentsView === v
                        val isTask = isCard(v)
                        if (!isRoot && !isTask) return
                        if (isTask && desiredAlpha(plan, v) == null) return
                        applyingProperty.set(true)
                        if (isRoot && v.translationX != 0f) v.translationX = 0f
                        if (v.translationY != 0f) v.translationY = 0f
                    } catch (_: Throwable) {
                    } finally {
                        applyingProperty.set(false)
                    }
                }
            }
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "setTranslationX",
                java.lang.Float.TYPE,
                translationHook,
            )
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "setTranslationY",
                java.lang.Float.TYPE,
                translationHook,
            )
            // Diagnostic: animateRecentsScale input and simulator scales during
            // the recents animation path (app -> Overview command).
            XposedHelpers.findAndHookMethod(
                recentsViewClass,
                "animateRecentsScale",
                java.lang.Float.TYPE,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val rv = param.thisObject as? ViewGroup ?: return
                            if (rv.context == null || !CardMotionPrefs.load(rv.context).logging) return
                            val arg = (param.args.getOrNull(0) as? Number)?.toFloat() ?: -1f
                            XposedBridge.log(
                                "$TAG ANIMATE_SCALE input=$arg rvScale=${fmt(rv.scaleX)} " +
                                    "contentA=${fmt(getContentAlpha(rv))}",
                            )
                            startDiagnostic(rv, "animScale", 1200)
                        } catch (_: Throwable) {}
                    }
                },
            )
            try {
                val cmdClass = XposedHelpers.findClass(
                    "com.android.quickstep.OverviewCommandHelper",
                    classLoader,
                )
                XposedHelpers.findAndHookMethod(
                    cmdClass,
                    "startDisplayTransition",
                    XposedHelpers.findClass("com.android.quickstep.OverviewCommandHelper\$DisplayTransition", classLoader),
                    java.lang.Boolean.TYPE,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                val dt = param.args.getOrNull(0) ?: return
                                val rv = XposedHelpers.callMethod(dt, "getRecentsView") as? ViewGroup ?: return
                                if (!CardMotionPrefs.load(rv.context).logging) return
                                val target = XposedHelpers.callMethod(dt, "getGestureEndTarget")
                                XposedBridge.log("$TAG COMMAND_RECENTS target=$target rv=${System.identityHashCode(rv)}")
                                startDiagnostic(rv, "command", 1300)
                            } catch (_: Throwable) {}
                        }
                    },
                )
            } catch (_: Throwable) {}
            // Actions alpha is MultiProperty visibilityAlpha. Native ObjectAnimator
            // keeps writing it while its state transition runs; enforce ours.
            XposedHelpers.findAndHookMethod(
                multiPropertyClass,
                "setValue",
                java.lang.Float.TYPE,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            if (applyingProperty.get() == true) return
                            val plan = activePlan ?: return
                            if (plan.finished || !plan.entering || !plan.config.fixActionsDelay) return
                            val prop = param.thisObject
                            if (plan.actionsProps.none { it === prop }) return
                            val desired = actionsAlpha(plan.fraction, plan.config)
                            if (abs(XposedHelpers.getFloatField(prop, "mValue") - desired) > 0.0005f) {
                                applyingProperty.set(true)
                                try {
                                    XposedHelpers.callMethod(prop, "setValue", desired)
                                } finally {
                                    applyingProperty.set(false)
                                }
                            }
                        } catch (_: Throwable) {}
                    }
                },
            )
            // 右侧较新卡（含运行任务 live tile 卡）轻点后平滑 snapToPage 聚焦。
            // 只观察触摸用于识别“点击”，不消费事件、不调用 clearState$2()、
            // 不修改拖动状态；任何竖向拖动都完整交给原生 dismiss 路径。
            try {
                val dismissControllerClass = XposedHelpers.findClass(
                    "com.android.launcher3.uioverrides.touchcontrollers.TaskViewDismissTouchController",
                    classLoader,
                )
                XposedHelpers.findAndHookMethod(
                    dismissControllerClass,
                    "onControllerInterceptTouchEvent",
                    MotionEvent::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            try {
                                observeRightmostTap(
                                    param.thisObject,
                                    param.args[0] as? MotionEvent ?: return,
                                )
                            } catch (_: Throwable) {}
                        }
                    },
                )
            } catch (_: Throwable) {}
            XposedBridge.log("$TAG card motion installed")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG install failed: ${t.stackTraceToString()}")
        }
    }

    // ===== Called from LauncherRecentsHook after its native transform hooks =====

    fun absoluteTranslationFor(view: View): Float? {
        if (LauncherRecentsHook.isTaskLaunchInProgress()) return null
        if (view.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) return null
        val plan = activePlan ?: return null
        if (plan.finished) return null
        val cache = LauncherRecentsHook.cachedTranslationX(view) ?: return null
        return desiredTranslation(plan, view, cache)
    }

    fun absoluteScaleFor(view: View): Float? {
        if (LauncherRecentsHook.isTaskLaunchInProgress()) return null
        if (view.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) return null
        val plan = activePlan ?: return null
        if (plan.finished) return null
        val cache = LauncherRecentsHook.cachedScale(view) ?: return null
        return desiredScale(plan, view, cache)
    }

    fun liveTileTranslationFor(recentsView: ViewGroup, view: View): Float? {
        if (recentsView.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) return null
        val plan = activePlan ?: return null
        if (plan.finished || plan.recentsView !== recentsView) return null
        val cache = LauncherRecentsHook.cachedTranslationX(view)
        return desiredTranslation(plan, view, cache, allowMissingCache = true)
    }

    internal fun isPlanActive(): Boolean = activePlan?.finished == false

    /** 启动 App 时立即停止卡片退场/进入 plan，避免与原生启动过渡抢属性。 */
    internal fun cancelForTaskLaunch() {
        try {
            val plan = activePlan ?: return
            activePlan = null
            plan.finished = true
            plan.ownAnimator?.removeAllUpdateListeners()
            plan.ownAnimator?.cancel()
        } catch (_: Throwable) {}
    }

    /** applyOffsets 同帧去重键的一部分；没有活动 plan 时使用 0。 */
    fun currentFractionBits(): Long {
        val plan = activePlan ?: return 0L
        if (plan.finished) return 0L
        return plan.fraction.toRawBits().toLong()
    }

    // ===== Plan lifecycle =====

    private fun prepare(
        stateManager: Any,
        targetState: Any?,
        configOverride: Any?,
        overviewState: Any,
        normalState: Any,
    ) {
        val config = configOverride ?: XposedHelpers.getObjectField(stateManager, "mConfig") ?: return
        val userControlled = try {
            (XposedHelpers.callMethod(config, "isUserControlled") as? Boolean) ?: false
        } catch (_: Throwable) {
            false
        }
        val currentState = XposedHelpers.getObjectField(stateManager, "mState")
        val entering = targetState === overviewState
        val exiting = targetState === normalState && currentState === overviewState
        android.util.Log.i("DualQuickPanel", "[DualQuickPanel] recents motion-prepare entering=$entering target=${targetState?.javaClass?.name} current=${currentState?.javaClass?.name}")
        try {
            val c = XposedHelpers.getObjectField(stateManager, "mContainer") as? Context
            if (c != null && CardMotionPrefs.load(c).logging) {
                XposedBridge.log(
                    "$TAG PREP target=${targetState?.javaClass?.name} current=${currentState?.javaClass?.name} " +
                        "user=$userControlled entering=$entering exiting=$exiting",
                )
            }
        } catch (_: Throwable) {}
        if (!entering && !exiting) return
        // 堆叠模式锁竖屏期间，系统旋转/配置变化可能短暂把目标状态报成 Normal/HOME，
        // 但 RecentsView 仍停留在概览。此时 RecentsCardMotion 的 exit fade 会把所有
        // TaskView alpha 淡到 0，只剩壁纸和底部操作按钮。堆叠模式下不再接管退出淡出，
        // 交给原生状态机恢复；只保留进入概览的动画。
        if (exiting) {
            log("skip stacked exit fade", null)
            return
        }
        if (userControlled) {
            log("skip user-controlled ${if (entering) "enter" else "exit"}", null)
            return
        }
        val container = XposedHelpers.getObjectField(stateManager, "mContainer")
        val context = container as? Context ?: return
        val motion = CardMotionPrefs.load(context)
        if (!motion.enabled || !isStackedEnabled(context)) return
        try {
            if (context.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
            ) return
        } catch (_: Throwable) {}
        if (PlanGuard.shouldReuse(activePlan, entering)) {
            activePlan?.let { pendingPlan.set(it) }
            return
        }
        val recentsView = try {
            XposedHelpers.getObjectField(container, "mOverviewPanel") as? ViewGroup
        } catch (_: Throwable) {
            null
        }
        // 先走 finishPlan 收尾旧 plan：若旧的是退场，会在此保存中断快照，
        // 紧接着的新进场再从当前 alpha/偏移继续。
        val old = activePlan
        if (old != null) {
            finishPlan(old, cancelled = true)
        }
        val newGen = ++generation
        val plan = TransitionPlan(
            gen = newGen,
            entering = entering,
            recentsView = recentsView,
            config = motion,
            startedUptime = SystemClock.uptimeMillis(),
        )
        plan.actionsProps = collectActionsProps(container, recentsView)
        if (recentsView != null) {
            Continuity.restoreInto(plan, recentsView)
        }
        activePlan = plan
        pendingPlan.set(plan)
        log(
            "BEGIN dir=${if (entering) "enter" else "exit"} duration=" +
                "${if (entering) motion.enterDurationMs else motion.exitDurationMs} " +
                "switches=[focus=${motion.fixFocusSlide},others=${motion.fixOthersDelay}," +
                "exit=${motion.fixExitFade},actions=${motion.fixActionsDelay}] " +
                "actionsProps=${plan.actionsProps.size}",
            plan,
        )
    }

    private fun attach(param: MethodHookParam) {
        val plan = pendingPlan.get() ?: return
        pendingPlan.remove()
        if (plan.gen != generation || plan.finished) return
        val recentsView = try {
            XposedHelpers.getObjectField(param.thisObject, "recentsView") as? ViewGroup
        } catch (_: Throwable) {
            null
        } ?: return
        plan.recentsView = recentsView
        if (plan.actionsProps.isEmpty()) {
            plan.actionsProps = collectActionsProps(null, recentsView)
        }
        val pendingAnimation = param.args.getOrNull(2) ?: return
        val listener = object : AnimatorListenerAdapter() {
            override fun onAnimationStart(animation: Animator) {
                startOwnAnimator(plan)
            }

            override fun onAnimationCancel(animation: Animator) {
                // Native cancels/replaces its AnimatorSet mid-return
                // (OverviewToHomeAnim has two atomic phases). Keep our private
                // 350/500ms animator running so alpha never stops half-way.
                if (plan.gen == generation && plan.ownAnimator?.isRunning != true) {
                    finishPlan(plan, cancelled = true)
                }
            }
        }
        try {
            XposedHelpers.callMethod(pendingAnimation, "addListener", listener)
        } catch (t: Throwable) {
            log("addListener failed: ${t.message}", plan)
        }
    }

    private fun startOwnAnimator(plan: TransitionPlan) {
        if (plan.gen != generation || plan.finished) return
        if (plan.ownAnimator != null) return
        val cfg = plan.config
        val shouldAnimate = if (plan.entering) {
            cfg.fixFocusSlide || cfg.fixOthersDelay || cfg.fixActionsDelay
        } else {
            cfg.fixExitFade
        }
        if (!shouldAnimate) return
        val duration = if (plan.entering) cfg.enterDurationMs else cfg.exitDurationMs
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                if (plan.gen != generation || plan.finished) return@addUpdateListener
                plan.fraction = anim.animatedFraction
                applyMotionFrame(plan, terminal = false)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    finishPlan(plan, cancelled = false)
                }

                override fun onAnimationCancel(animation: Animator) {
                    finishPlan(plan, cancelled = true)
                }
            })
        }
        plan.ownAnimator = animator
        animator.start()
    }

    private fun startSwipeHomeExit(handler: Any) {
        val rv = XposedHelpers.getObjectField(handler, "mRecentsView") as? ViewGroup ?: return
        val context = rv.context ?: return
        val gestureState = XposedHelpers.getObjectField(handler, "mGestureState")
        val endTarget = XposedHelpers.callMethod(gestureState, "getEndTarget")
        val targetName = endTarget?.toString() ?: return
        if (targetName != "HOME") return
        if (activePlan != null || rv.visibility != View.VISIBLE) return
        val motion = CardMotionPrefs.load(context)
        if (!motion.enabled || !motion.fixExitFade || !isStackedEnabled(context)) return
        if (generation > 0 && activePlan != null) return
        val newGen = ++generation
        val plan = TransitionPlan(
            gen = newGen,
            entering = false,
            recentsView = rv,
            config = motion,
            startedUptime = SystemClock.uptimeMillis(),
        )
        plan.actionsProps = collectActionsProps(null, rv)
        activePlan = plan
        log(
            "BEGIN dir=exit source=swipeHome duration=${motion.exitDurationMs} " +
                "switches=[focus=${motion.fixFocusSlide},others=${motion.fixOthersDelay}," +
                "exit=${motion.fixExitFade},actions=${motion.fixActionsDelay}]",
            plan,
        )
        startOwnAnimator(plan)
    }

    private fun finishPlan(plan: TransitionPlan?, cancelled: Boolean) {
        if (plan == null || plan.gen != generation || plan.finished) return
        try { android.util.Log.i("DualQuickPanel", "[DualQuickPanel] recents motion-finish entering=${plan.entering} cancelled=$cancelled fraction=${plan.fraction} active=${activePlan === plan}") } catch (_: Throwable) {}
        val effectiveCancelled = PlanGuard.effectiveCancelled(plan, cancelled)
        plan.finished = true
        val rv = plan.recentsView
        if (effectiveCancelled && !plan.entering && rv != null) {
            // 日志里 END(cancelled) 比新的 BEGIN(enter) 早约 1ms，
            // 所以必须在 finishPlan 这里存下当前 alpha / 偏移。
            Continuity.capture(rv, ::isCard) { v -> LauncherRecentsHook.cachedTranslationX(v) }
        }
        if (!effectiveCancelled) {
            plan.fraction = 1f
            try {
                applyMotionFrame(plan, terminal = true)
            } catch (_: Throwable) {}
        }
        generation++
        if (activePlan === plan) activePlan = null
        pendingPlan.remove()
        if (!effectiveCancelled && rv != null && !plan.entering && plan.config.fixExitFade) {
            // Native contentAlpha is already 0; release the temporary hold.
            rv.visibility = View.INVISIBLE
        }
        if (cancelled) {
            // 包括「退场 f>=0.9 被取消按完成处理」的情况：停掉旧 animator，
            // 防止它继续回调；终态帧已在上面补上。
            plan.ownAnimator?.removeAllUpdateListeners()
            plan.ownAnimator?.cancel()
        }
        log(
            "END dir=${if (plan.entering) "enter" else "exit"} cancelled=$effectiveCancelled " +
                "dur=${SystemClock.uptimeMillis() - plan.startedUptime}ms f=${fmt(plan.fraction)}",
            plan,
        )
    }

    // ===== Per-frame card-only choreography =====

    private fun applyMotionFrame(plan: TransitionPlan, terminal: Boolean) {
        val rv = plan.recentsView ?: return
        val cfg = plan.config
        val t = plan.fraction.coerceIn(0f, 1f)
        if (!terminal) {
            // Refresh final stacked cache / live-tile sync from the normal
            // LauncherRecentsHook offsets. Native transforms are overridden by
            // our after-hooks while this plan is active.
            try {
                XposedHelpers.callMethod(rv, "updatePageOffsets")
            } catch (_: Throwable) {}
        }
        val focus = focusTask(rv)
        applyingProperty.set(true)
        try {
            if (rv.scaleX != 1f) rv.scaleX = 1f
            if (rv.scaleY != 1f) rv.scaleY = 1f
            if (rv.translationX != 0f) rv.translationX = 0f
            if (rv.translationY != 0f) rv.translationY = 0f
            var i = 0
            while (i < rv.childCount) {
                val child = rv.getChildAt(i)
                i++
                if (!isCard(child)) continue
                val desiredAlpha = desiredAlpha(plan, child) ?: continue
                if (desiredAlpha > 0.001f && rv.visibility != View.VISIBLE) {
                    rv.visibility = View.VISIBLE
                }
                if (abs(child.alpha - desiredAlpha) > 0.0005f) child.alpha = desiredAlpha
                val tx = desiredTranslation(
                    plan,
                    child,
                    LauncherRecentsHook.cachedTranslationX(child),
                    allowMissingCache = child === focus && plan.entering,
                )
                if (tx != null && abs(child.translationX - tx) > 0.0005f) {
                    child.translationX = tx
                }
                val sc = desiredScale(plan, child, LauncherRecentsHook.cachedScale(child))
                if (sc != null && (abs(child.scaleX - sc) > 0.0005f || abs(child.scaleY - sc) > 0.0005f)) {
                    child.scaleX = sc
                    child.scaleY = sc
                }
                if (child.translationY != 0f) child.translationY = 0f
            }
            if (plan.entering && cfg.fixActionsDelay) {
                val desired = actionsAlpha(t, cfg)
                plan.actionsProps.forEach { prop ->
                    val cur = XposedHelpers.getFloatField(prop, "mValue")
                    if (abs(cur - desired) > 0.0005f) {
                        XposedHelpers.callMethod(prop, "setValue", desired)
                    }
                }
            }
        } finally {
            applyingProperty.set(false)
        }
        if (plan.config.logging) traceFrame(plan)
    }

    private fun focusTask(recentsView: ViewGroup): View? = try {
        XposedHelpers.callMethod(recentsView, "getCurrentPageTaskView") as? View
    } catch (_: Throwable) {
        null
    }

    // 轻点聚焦候选：只记录触摸，不拦截/不吞事件。
    private var rightTapCandidate: View? = null
    private var rightTapPage: Int = -1
    private var rightTapDownX: Float = 0f
    private var rightTapDownY: Float = 0f

    private fun clearRightTap() {
        rightTapCandidate = null
        rightTapPage = -1
        rightTapDownX = 0f
        rightTapDownY = 0f
    }

    private fun observeRightmostTap(controller: Any, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearRightTap()
                val rv = XposedHelpers.getObjectField(controller, "recentsView") as? ViewGroup ?: return
                val context = rv.context ?: return
                if (!CardMotionPrefs.load(context).enabled) return
                val stacked = try {
                    Settings.Secure.getInt(
                        context.contentResolver,
                        "pixel_tuner_recents_stacked_style",
                        0,
                    ) == 1
                } catch (_: Throwable) {
                    false
                }
                if (!stacked || !rv.isShown) return
                val hit = findRightmostVisibleCard(rv, event.rawX, event.rawY) ?: return
                rightTapCandidate = hit.first
                rightTapPage = hit.second
                rightTapDownX = event.rawX
                rightTapDownY = event.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (rightTapCandidate == null) return
                val rv = XposedHelpers.getObjectField(controller, "recentsView") as? ViewGroup ?: return
                val context = rv.context ?: return
                val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
                val dx = event.rawX - rightTapDownX
                val dy = event.rawY - rightTapDownY
                if (sqrt(dx * dx + dy * dy) > slop) clearRightTap()
            }
            MotionEvent.ACTION_UP -> {
                // 右侧偏移卡的点击居中与单次自动启动统一由
                // LauncherRecentsHook.hookDeepLeftClickFocus 接管，这里不再重复 snapToPage。
                clearRightTap()
                return
                @Suppress("UNREACHABLE_CODE")
                val card = rightTapCandidate
                val page = rightTapPage
                val dragged = try {
                    XposedHelpers.getObjectField(controller, "taskBeingDragged")
                } catch (_: Throwable) {
                    null
                }
                if (card != null && page >= 0 && dragged == null) {
                    val rv = XposedHelpers.getObjectField(controller, "recentsView") as? ViewGroup
                    if (rv != null) {
                        try {
                            XposedHelpers.callMethod(rv, "snapToPage", page)
                        } catch (_: Throwable) {
                            try {
                                XposedHelpers.callMethod(rv, "snapToPage", page, 0)
                            } catch (_: Throwable) {}
                        }
                    }
                }
                clearRightTap()
            }
            MotionEvent.ACTION_CANCEL -> clearRightTap()
        }
    }

    private fun findRightmostVisibleCard(rv: ViewGroup, rawX: Float, rawY: Float): Pair<View, Int>? {
        val count = try {
            (XposedHelpers.callMethod(rv, "getTaskViewCount") as? Int) ?: 0
        } catch (_: Throwable) {
            0
        }
        if (count <= 1) return null
        val ps = try {
            (XposedHelpers.callMethod(rv, "getPageSpacing") as? Int)?.toFloat() ?: 0f
        } catch (_: Throwable) {
            0f
        }
        var target: View? = null
        var targetIndex = -1
        var i = 0
        while (i < count) {
            val tv = try {
                XposedHelpers.callMethod(rv, "getTaskViewAt", i) as? View
            } catch (_: Throwable) {
                null
            }
            if (tv != null && tv.visibility == View.VISIBLE && tv.width > 0) {
                val loc = IntArray(2)
                tv.getLocationOnScreen(loc)
                val sx = tv.scaleX.coerceAtLeast(0.1f)
                val sy = tv.scaleY.coerceAtLeast(0.1f)
                val inside = rawX >= loc[0] && rawX <= loc[0] + tv.width * sx &&
                    rawY >= loc[1] && rawY <= loc[1] + tv.height * sy
                val rel = ((tv.left + tv.width / 2f) - (rv.scrollX + rv.width / 2f)) /
                    (tv.width + ps)
                if (inside && rel > 0.5f &&
                    (target == null || tv.translationZ > target!!.translationZ)
                ) {
                    target = tv
                    targetIndex = i
                }
            }
            i++
        }
        // 运行任务 live tile 卡不一定在 getTaskViewAt 普通页列表中。
        val runningView = try {
            XposedHelpers.callMethod(rv, "getRunningTaskView") as? View
        } catch (_: Throwable) {
            null
        }
        if (runningView != null && runningView.visibility == View.VISIBLE && runningView.width > 0) {
            val loc = IntArray(2)
            runningView.getLocationOnScreen(loc)
            val sx = runningView.scaleX.coerceAtLeast(0.1f)
            val sy = runningView.scaleY.coerceAtLeast(0.1f)
            val inside = rawX >= loc[0] && rawX <= loc[0] + runningView.width * sx &&
                rawY >= loc[1] && rawY <= loc[1] + runningView.height * sy
            val rel = ((runningView.left + runningView.width / 2f) -
                (rv.scrollX + rv.width / 2f)) / (runningView.width + ps)
            if (inside && rel > 0.5f &&
                (target == null || runningView.translationZ >= target!!.translationZ)
            ) {
                val runningIndex = try {
                    (XposedHelpers.callMethod(rv, "getRunningTaskIndex") as? Int) ?: -1
                } catch (_: Throwable) {
                    -1
                }
                if (runningIndex >= 0) {
                    target = runningView
                    targetIndex = runningIndex
                }
            }
        }
        val found = target ?: return null
        if (targetIndex < 0) return null
        return found to targetIndex
    }

    private fun isCard(view: View?): Boolean {
        if (view == null) return false
        val name = view.javaClass.name
        return name.contains("TaskView") && !name.contains("Desktop")
    }

    private fun desiredAlpha(plan: TransitionPlan, view: View): Float? {
        if (!isCard(view)) return null
        val cfg = plan.config
        val t = plan.fraction.coerceIn(0f, 1f)
        if (plan.entering) {
            val startAlpha = (plan.start[view]?.alpha ?: 0f).coerceIn(0f, 1f)
            val focus = plan.recentsView?.let { focusTask(it) }
            if (view === focus) {
                if (!cfg.fixFocusSlide) return null
                val end = cfg.focusFadeEndFraction.coerceIn(0.05f, 1f)
                val start = cfg.focusStartFraction.coerceIn(0f, end - 0.01f)
                if (t <= start) return startAlpha
                val p = smooth(((t - start) / (end - start)).coerceIn(0f, 1f))
                return startAlpha + (1f - startAlpha) * p
            } else {
                if (!cfg.fixOthersDelay) return null
                val start = cfg.othersStartFraction.coerceIn(0f, 0.98f)
                val end = cfg.othersEndFraction.coerceIn(start + 0.01f, 1f)
                val p = smooth(((t - start) / (end - start)).coerceIn(0f, 1f))
                return startAlpha + (1f - startAlpha) * p
            }
        } else {
            if (!cfg.fixExitFade) return null
            return 1f - smooth(t)
        }
    }

    private fun desiredTranslation(
        plan: TransitionPlan,
        view: View,
        cacheTx: Float?,
        allowMissingCache: Boolean = false,
    ): Float? {
        if (!isCard(view)) return null
        val cfg = plan.config
        val t = plan.fraction.coerceIn(0f, 1f)
        if (plan.entering) {
            val focus = plan.recentsView?.let { focusTask(it) }
            if (view === focus) {
                if (!cfg.fixFocusSlide) return null
                val base = cacheTx ?: if (allowMissingCache) 0f else return null
                val width = plan.recentsView?.width?.toFloat()
                    ?: plan.config.screenWidthFallback
                val distance = width * cfg.focusSlideDistanceFactor
                val start = cfg.focusStartFraction.coerceIn(0f, 0.95f)
                val raw = ((t - start) / (1f - start)).coerceIn(0f, 1f)
                val spring = springEase(raw, cfg.focusSlideDampingRatio, cfg.focusSlideCycles)
                val startOffset = plan.start[view]?.offsetX ?: distance
                return base + startOffset * (1f - spring)
            } else {
                if (!cfg.fixOthersDelay) return null
                // Others stay at their final stacked translation: no travel.
                return cacheTx
            }
        } else {
            if (!cfg.fixExitFade) return null
            // Exit is purely an in-place alpha fade.
            return cacheTx
        }
    }

    private fun desiredScale(plan: TransitionPlan, view: View, cacheScale: Float?): Float? {
        if (!isCard(view)) return null
        val cfg = plan.config
        if (plan.entering) {
            if (!cfg.fixFocusSlide && !cfg.fixOthersDelay) return null
            return cacheScale
        } else {
            if (!cfg.fixExitFade) return null
            // Hold stacked scales constant; native dismiss/curve scale is ignored.
            return cacheScale
        }
    }

    private fun actionsAlpha(t: Float, cfg: CardMotionConfig): Float {
        val start = cfg.actionsStartFraction.coerceIn(0f, 0.99f)
        return smooth(((t - start) / (1f - start)).coerceIn(0f, 1f))
    }

    private fun collectActionsProps(container: Any?, recentsView: ViewGroup?): List<Any> {
        val props = ArrayList<Any>(2)
        fun addActions(actions: Any?) {
            if (actions == null) return
            try {
                val prop = XposedHelpers.callMethod(actions, "getVisibilityAlpha") ?: return
                if (props.none { it === prop }) props.add(prop)
            } catch (_: Throwable) {}
        }
        try {
            if (container != null) addActions(XposedHelpers.getObjectField(container, "mActionsView"))
        } catch (_: Throwable) {}
        try {
            if (recentsView != null) addActions(XposedHelpers.callMethod(recentsView, "getActionsView"))
        } catch (_: Throwable) {}
        return props
    }

    private fun isStackedEnabled(context: Context): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastStackedCheck < SETTING_CHECK_INTERVAL_MS) return stackedCache
        lastStackedCheck = now
        stackedCache = try {
            Settings.Secure.getInt(
                context.contentResolver,
                "pixel_tuner_recents_stacked_style",
                0,
            ) == 1
        } catch (_: Throwable) {
            false
        }
        return stackedCache
    }

    // ===== Diagnostics =====

    private fun log(message: String, plan: TransitionPlan?) {
        if (plan == null || plan.config.logging) XposedBridge.log("$TAG $message")
    }

    private fun traceFrame(plan: TransitionPlan) {
        val rv = plan.recentsView ?: return
        try {
            val contentAlpha = (XposedHelpers.callMethod(rv, "getContentAlpha") as? Number)?.toFloat() ?: -1f
            val focus = focusTask(rv)
            val actionsView = try {
                XposedHelpers.callMethod(rv, "getActionsView") as? View
            } catch (_: Throwable) {
                null
            }
            var actionsVis = -1f
            var actionsContent = -1f
            if (actionsView != null) {
                try {
                    val visProp = XposedHelpers.callMethod(actionsView, "getVisibilityAlpha")
                    actionsVis = XposedHelpers.getFloatField(visProp, "mValue")
                    val contentProp = XposedHelpers.callMethod(actionsView, "getContentAlpha")
                    actionsContent = XposedHelpers.getFloatField(contentProp, "mValue")
                } catch (_: Throwable) {}
            }
            val sb = StringBuilder(512)
            sb.append(TAG).append(" FRAME dir=")
                .append(if (plan.entering) "enter" else "exit")
                .append(" t=").append(SystemClock.uptimeMillis() - plan.startedUptime).append("ms")
                .append(" f=").append(fmt(plan.fraction))
                .append(" contentA=").append(fmt(contentAlpha))
                .append(" rvScale=").append(fmt(rv.scaleX))
                .append(" rvTx=").append(fmt(rv.translationX))
                .append(" rvA=").append(fmt(rv.alpha))
                .append(" actionsVis=").append(fmt(actionsVis))
                .append(" actionsContent=").append(fmt(actionsContent))
                .append(" tasks=[")
            var count = 0
            var i = 0
            while (i < rv.childCount && count < 8) {
                val child = rv.getChildAt(i)
                i++
                if (!isCard(child)) continue
                if (child!!.visibility == View.VISIBLE || child.alpha > 0.001f) {
                    sb.append("{i=").append(i - 1)
                        .append(" id=").append(System.identityHashCode(child))
                        .append(if (child === focus) " F" else "")
                        .append(" vis=").append(child.visibility)
                        .append(" a=").append(fmt(child.alpha))
                        .append(" tx=").append(fmt(child.translationX))
                        .append(" sx=").append(fmt(child.scaleX))
                        .append(" ty=").append(fmt(child.translationY))
                        .append("},")
                    count++
                }
            }
            sb.append("]")
            XposedBridge.log(sb.toString())
        } catch (t: Throwable) {
            XposedBridge.log("$TAG trace failed: ${t.message}")
        }
    }

    // ===== Math =====

    private fun clamp01(value: Float): Float = value.coerceIn(0f, 1f)

    private fun smooth(value: Float): Float = value * value * (3f - 2f * value)

    private fun springEase(u: Float, dampingRatio: Float, cycles: Float): Float {
        if (u <= 0f) return 0f
        if (u >= 1f) return 1f
        val zeta = dampingRatio.coerceIn(0.2f, 0.999f)
        val omegaN = (2.0 * Math.PI * cycles.coerceIn(1.0f, 4.0f)).toFloat()
        val omegaD = omegaN * sqrt(1f - zeta * zeta)
        val decay = exp(-zeta * omegaN * u)
        val angle = omegaD * u
        val ratio = zeta / sqrt(1f - zeta * zeta)
        return 1f - decay * (cos(angle) + ratio * sin(angle))
    }

    private fun fmt(value: Float): String = String.format(Locale.US, "%.3f", value)

    private fun getContentAlpha(rv: ViewGroup): Float =
        (try { XposedHelpers.callMethod(rv, "getContentAlpha") as? Number } catch (_: Throwable) { null })
            ?.toFloat() ?: -1f

    private fun startDiagnostic(rv: ViewGroup, label: String, durationMs: Long) {
        diagRv = WeakReference(rv)
        diagLabel = label
        diagUntil = SystemClock.uptimeMillis() + durationMs
        if (!diagPosted) {
            diagPosted = true
            Choreographer.getInstance().postFrameCallback(diagCallback)
        }
    }

    private fun traceRaw(rv: ViewGroup, label: String) {
        try {
            val sb = StringBuilder(420)
            val focus = focusTask(rv)
            sb.append(TAG).append(" RAW label=").append(label)
                .append(" t=").append(SystemClock.uptimeMillis())
                .append(" contentA=").append(fmt(getContentAlpha(rv)))
                .append(" rvScale=").append(fmt(rv.scaleX))
                .append(" rvA=").append(fmt(rv.alpha))
                .append(" tasks=[")
            var count = 0
            var i = 0
            while (i < rv.childCount && count < 8) {
                val child = rv.getChildAt(i); i++
                if (!isCard(child)) continue
                if (child!!.visibility == View.VISIBLE || child.alpha > 0.001f) {
                    sb.append("{i=").append(i - 1)
                        .append(if (child === focus) " F" else "")
                        .append(" a=").append(fmt(child.alpha))
                        .append(" tx=").append(fmt(child.translationX))
                        .append(" ty=").append(fmt(child.translationY))
                        .append(" sx=").append(fmt(child.scaleX))
                        .append("}")
                    count++
                }
            }
            sb.append("]")
            try {
                val handles = XposedHelpers.callMethod(rv, "getRemoteTargetHandles") as? Array<*>
                if (handles != null && handles.isNotEmpty()) {
                    val sim = XposedHelpers.callMethod(handles[0]!!, "getTaskViewSimulator")
                    val rvs = XposedHelpers.getObjectField(sim, "recentsViewScale")
                    val tpt = XposedHelpers.getObjectField(sim, "taskPrimaryTranslation")
                    val car = XposedHelpers.getObjectField(sim, "carouselScale")
                    val rect = try { XposedHelpers.callMethod(sim, "getCurrentRect") } catch (_: Throwable) { null }
                    sb.append(" sim[rvScale=").append(fmt(XposedHelpers.getFloatField(rvs, "value")))
                        .append(" carousel=").append(fmt(XposedHelpers.getFloatField(car, "value")))
                        .append(" taskTx=").append(fmt(XposedHelpers.getFloatField(tpt, "value")))
                        .append(" rect=").append(rect).append("]")
                }
            } catch (_: Throwable) {}
            XposedBridge.log(sb.toString())
        } catch (_: Throwable) {}
    }
}

internal data class CardMotionConfig(
    val enabled: Boolean = true,
    val fixFocusSlide: Boolean = true,
    val fixOthersDelay: Boolean = true,
    val fixExitFade: Boolean = true,
    val fixActionsDelay: Boolean = true,
    val logging: Boolean = false,
    val enterDurationMs: Int = 500,
    val exitDurationMs: Int = 350,
    val focusFadeEndFraction: Float = 0.60f,
    val focusStartFraction: Float = 0.32f,
    val othersStartFraction: Float = 0.60f,
    val othersEndFraction: Float = 0.90f,
    val actionsStartFraction: Float = 0.80f,
    val focusSlideDistanceFactor: Float = 1.0f,
    val focusSlideDampingRatio: Float = 0.85f,
    val focusSlideCycles: Float = 2.2f,
    val screenWidthFallback: Float = 1080f,
)

internal object CardMotionPrefs {
    private const val MODULE_PACKAGE = "com.panl.hook.pixel.plugin.tuner"
    private const val PREFS_NAME = "recents_motion"
    private val PROVIDER_URI = Uri.parse("content://$MODULE_PACKAGE.recentsmotion/motion")

    @Volatile
    private var lastLoad = 0L

    @Volatile
    private var cached = CardMotionConfig()

    @Volatile
    private var prefs: XSharedPreferences? = null

    fun load(context: Context): CardMotionConfig {
        val now = SystemClock.uptimeMillis()
        if (now - lastLoad < 1000L) return cached.copy(screenWidthFallback = context.resources.displayMetrics.widthPixels.toFloat())
        lastLoad = now
        val base = try {
            val p = prefs ?: XSharedPreferences(MODULE_PACKAGE, PREFS_NAME).also { prefs = it }
            if (p.hasFileChanged()) p.reload()
            if (p.file?.exists() == true) readXShared(p) else readProvider(context) ?: CardMotionConfig()
        } catch (_: Throwable) {
            try {
                readProvider(context) ?: CardMotionConfig()
            } catch (_: Throwable) {
                CardMotionConfig()
            }
        }
        cached = base
        return base.copy(screenWidthFallback = context.resources.displayMetrics.widthPixels.toFloat())
    }

    private fun readXShared(p: XSharedPreferences): CardMotionConfig = CardMotionConfig(
        enabled = p.getBoolean("card_motion_enabled", true),
        fixFocusSlide = p.getBoolean("fix_focus_slide", true),
        fixOthersDelay = p.getBoolean("fix_others_delay", true),
        fixExitFade = p.getBoolean("fix_exit_fade", true),
        fixActionsDelay = p.getBoolean("fix_actions_delay", true),
        logging = p.getBoolean("card_motion_log", false),
        enterDurationMs = p.getInt("card_enter_duration_ms", 500).coerceIn(150, 1500),
        exitDurationMs = p.getInt("card_exit_duration_ms", 350).coerceIn(120, 1500),
        focusFadeEndFraction = p.getFloat("focus_fade_end_fraction", 0.60f).coerceIn(0.05f, 1f),
        focusStartFraction = p.getFloat("focus_start_fraction", 0.32f).coerceIn(0f, 0.9f),
        othersStartFraction = p.getFloat("others_start_fraction", 0.60f).coerceIn(0f, 0.98f),
        othersEndFraction = p.getFloat("others_end_fraction", 0.90f).coerceIn(0.01f, 1f),
        actionsStartFraction = p.getFloat("actions_start_fraction", 0.80f).coerceIn(0f, 0.99f),
        focusSlideDistanceFactor = p.getFloat("focus_slide_distance_factor", 1.0f).coerceIn(0.2f, 2f),
        focusSlideDampingRatio = p.getFloat("focus_slide_damping_ratio", 0.85f).coerceIn(0.2f, 1.2f),
        focusSlideCycles = p.getFloat("focus_slide_cycles", 2.2f).coerceIn(1f, 4f),
    )

    private fun readProvider(context: Context): CardMotionConfig? {
        val b = context.contentResolver.call(PROVIDER_URI, "get", null, null) ?: return null
        return CardMotionConfig(
            enabled = b.getBoolean("card_motion_enabled", true),
            fixFocusSlide = b.getBoolean("fix_focus_slide", true),
            fixOthersDelay = b.getBoolean("fix_others_delay", true),
            fixExitFade = b.getBoolean("fix_exit_fade", true),
            fixActionsDelay = b.getBoolean("fix_actions_delay", true),
            logging = b.getBoolean("card_motion_log", false),
            enterDurationMs = b.getInt("card_enter_duration_ms", 500).coerceIn(150, 1500),
            exitDurationMs = b.getInt("card_exit_duration_ms", 350).coerceIn(120, 1500),
            focusFadeEndFraction = b.getFloat("focus_fade_end_fraction", 0.60f).coerceIn(0.05f, 1f),
            focusStartFraction = b.getFloat("focus_start_fraction", 0.32f).coerceIn(0f, 0.9f),
            othersStartFraction = b.getFloat("others_start_fraction", 0.60f).coerceIn(0f, 0.98f),
            othersEndFraction = b.getFloat("others_end_fraction", 0.90f).coerceIn(0.01f, 1f),
            actionsStartFraction = b.getFloat("actions_start_fraction", 0.80f).coerceIn(0f, 0.99f),
            focusSlideDistanceFactor = b.getFloat("focus_slide_distance_factor", 1.0f).coerceIn(0.2f, 2f),
            focusSlideDampingRatio = b.getFloat("focus_slide_damping_ratio", 0.85f).coerceIn(0.2f, 1.2f),
            focusSlideCycles = b.getFloat("focus_slide_cycles", 2.2f).coerceIn(1f, 4f),
        )
    }
}
