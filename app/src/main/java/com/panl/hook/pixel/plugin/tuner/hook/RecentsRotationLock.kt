package com.panl.hook.pixel.plugin.tuner.hook

import android.app.Activity
import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/** 桌面只负责上报"进入/离开后台"，由有权限的 SystemUI 冻结/恢复系统旋转。 */
object RecentsRotationLock {
    private const val ACTION = "com.panl.hook.pixel.plugin.tuner.RECENTS_ROTATION"
    private const val EXTRA_LOCK = "lock"
    private const val EXTRA_FROM = "from"
    private const val LAUNCHER = "com.google.android.apps.nexuslauncher"
    private const val TAG = "[RecentsRotationLock]"
    private const val FLAG = "pixel_tuner_recents_active"

    // ---------- Launcher 进程 ----------
    fun installLauncher(classLoader: ClassLoader) {
        val rv = RecentsCompat.require("RecentsView", classLoader)
        fun hook(cls: Class<*>, name: String, block: (XC_MethodHook.MethodHookParam) -> Unit) {
            val n = XposedBridge.hookAllMethods(cls, name, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try { block(param) } catch (t: Throwable) { XposedBridge.log("$TAG $name: $t") }
                }
            }).size
            XposedBridge.log("$TAG hook $name methods=$n")
        }
        fun send(context: Context, lock: Boolean, from: String) {
            XposedBridge.log("$TAG request lock=$lock from=$from")
            val intent = Intent(ACTION).setPackage("com.android.systemui").putExtra(EXTRA_LOCK, lock).putExtra(EXTRA_FROM, LAUNCHER)
            if (Build.VERSION.SDK_INT >= 34) {
                val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
                context.sendBroadcast(intent, null, options.toBundle())
            } else context.sendBroadcast(intent)
        }
        // 解锁延迟 400ms，期间只要又请求锁定就取消，避免转场中途被放开。
        val handler = Handler(Looper.getMainLooper())
        var pending: Runnable? = null
        fun request(context: Context, lock: Boolean, from: String) {
            pending?.let { handler.removeCallbacks(it) }
            pending = null
            if (lock) send(context, true, from)
            else {
                val app = context.applicationContext
                pending = Runnable { send(app, false, from) }.also { handler.postDelayed(it, 400L) }
            }
        }
        // 桌面自己也会按重力感应旋转后台布局（不经过系统旋转），这里把输入固定为 0。
        fun forceZero(cls: Class<*>, name: String, context: (Any) -> Context) {
            val n = XposedBridge.hookAllMethods(cls, name, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val resolver = context(param.thisObject).contentResolver
                        if (Settings.Secure.getInt(resolver, "pixel_tuner_recents_stacked_style", 0) != 1) return
                        param.args.indices.forEach { if (param.args[it] is Int) param.args[it] = 0 }
                    } catch (t: Throwable) { XposedBridge.log("$TAG $name: $t") }
                }
            }).size
            XposedBridge.log("$TAG force $name methods=$n")
        }
        forceZero(rv, "setLayoutRotation") { (it as View).context }
        // 设备转动时原生会"淡出 → 重排 → 淡入"（原地旋转动画），堆叠模式下整个跳过。
        val skipped = XposedBridge.hookAllMethods(rv, "animateRecentsRotationInPlace", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    val resolver = (param.thisObject as View).context.contentResolver
                    if (Settings.Secure.getInt(resolver, "pixel_tuner_recents_stacked_style", 0) == 1) param.result = null
                } catch (t: Throwable) { XposedBridge.log("$TAG rotate anim: $t") }
            }
        }).size
        XposedBridge.log("$TAG skip animateRecentsRotationInPlace methods=$skipped")
        XposedBridge.log("$TAG rv rotation methods=" + rv.declaredMethods
            .filter { m -> m.name.contains("Rotation", true) || m.name.contains("Orientation", true) }
            .joinToString { m -> m.name })
        val state = XposedHelpers.findClass("com.android.quickstep.util.RecentsOrientedState", classLoader)
        for (name in arrayOf("update", "setRecentsRotation")) {
            forceZero(state, name) { XposedHelpers.getObjectField(it, "mContext") as Context }
        }
        XposedBridge.log("$TAG state methods=" + state.declaredMethods.joinToString { m ->
            m.name + "(" + m.parameterTypes.joinToString { p -> p.simpleName } + ")"
        })
        hook(rv, "onGestureAnimationStart") { request((it.thisObject as View).context, true, "gesture") }
        hook(rv, "setOverviewStateEnabled") { request((it.thisObject as View).context, it.args[0] as Boolean, "overview") }
        hook(Activity::class.java, "onStop") {
            val activity = it.thisObject as Activity
            if (activity.javaClass.name.endsWith("NexusLauncherActivity")) request(activity, false, "onStop")
        }
    }

    // ---------- system_server：无视 App 的方向请求，后台期间固定 ROTATION_0 ----------
    fun installSystemServer(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClass("com.android.server.wm.DisplayRotation", classLoader)
        val n = XposedBridge.hookAllMethods(cls, "rotationForOrientation", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    if (!XposedHelpers.getBooleanField(param.thisObject, "isDefaultDisplay")) return
                    val context = XposedHelpers.getObjectField(param.thisObject, "mContext") as Context
                    if (Settings.Global.getInt(context.contentResolver, FLAG, 0) == 1) param.result = 0
                } catch (t: Throwable) { XposedBridge.log("$TAG system: $t") }
            }
        }).size
        XposedBridge.log("$TAG system_server rotationForOrientation methods=$n")
    }

    // ---------- SystemUI 进程 ----------
    private var locked = false
    private var wasAuto = true
    private var oldRotation = 0

    fun installSystemUi(classLoader: ClassLoader, contextProvider: () -> Context?) {
        // 只在 SystemUI 主进程注册；:screenshot 等子进程注册时会把锁定标记清零。
        if (android.app.Application.getProcessName() != "com.android.systemui") return
        val handler = Handler(Looper.getMainLooper())
        var attempts = 0
        fun register() {
            val context = contextProvider()
            if (context == null) {
                if (attempts++ < 100) handler.postDelayed({ register() }, 200L)
                return
            }
            Settings.Global.putInt(context.contentResolver, FLAG, 0) // SystemUI 崩溃重启后清掉残留
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) {
                        apply(c, classLoader, false)
                        return
                    }
                    if (intent.getStringExtra(EXTRA_FROM) != LAUNCHER) return
                    apply(c, classLoader, intent.getBooleanExtra(EXTRA_LOCK, false))
                }
            }
            val filter = IntentFilter(ACTION).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            XposedBridge.log("$TAG receiver registered")
        }
        handler.post { register() }
    }

    private fun apply(context: Context, classLoader: ClassLoader, lock: Boolean) {
        try {
            val resolver = context.contentResolver
            if (lock) {
                if (locked || Settings.Secure.getInt(resolver, "pixel_tuner_recents_stacked_style", 0) != 1) return
                wasAuto = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                oldRotation = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, 0)
                Settings.Global.putInt(resolver, FLAG, 1) // 必须在 freeze 之前，freeze 会触发重新计算方向
                freeze(classLoader, 0)
                locked = true
            } else {
                if (!locked) return
                Settings.Global.putInt(resolver, FLAG, 0)
                if (wasAuto) thaw(classLoader) else freeze(classLoader, oldRotation)
                locked = false
            }
            XposedBridge.log("$TAG locked=$locked")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG apply failed: ${t.stackTraceToString()}")
        }
    }

    private fun windowManager(classLoader: ClassLoader): Any = XposedHelpers.callStaticMethod(
        XposedHelpers.findClass("android.view.WindowManagerGlobal", classLoader),
        "getWindowManagerService",
    )

    // Android 15 起这两个方法多了一个 caller 字符串参数。
    private fun freeze(classLoader: ClassLoader, rotation: Int) {
        val wm = windowManager(classLoader)
        if (Build.VERSION.SDK_INT >= 35) XposedHelpers.callMethod(wm, "freezeRotation", rotation, TAG)
        else XposedHelpers.callMethod(wm, "freezeRotation", rotation)
    }

    private fun thaw(classLoader: ClassLoader) {
        val wm = windowManager(classLoader)
        if (Build.VERSION.SDK_INT >= 35) XposedHelpers.callMethod(wm, "thawRotation", TAG)
        else XposedHelpers.callMethod(wm, "thawRotation")
    }
}
