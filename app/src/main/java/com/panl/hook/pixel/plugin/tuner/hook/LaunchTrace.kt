package com.panl.hook.pixel.plugin.tuner.hook

import android.graphics.Matrix
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * 500ms 启动窗口诊断：只在 TaskView.launchWithAnimation 命中后的短时间记录
 * 真实调用链与前几帧 TaskView / TaskViewSimulator 参数。默认常驻 hook 但窗口外
 * 直接 return，不写属性、不影响任何动画；定位完成后应整体移除本文件与 install 调用。
 */
internal object LaunchTrace {
    private const val TAG = "[DualQuickPanel]"
    @Volatile private var traceUntil = 0L
    @Volatile private var target: WeakReference<View>? = null
    private val seen = ConcurrentHashMap.newKeySet<String>()
    private val frames = ConcurrentHashMap<String, Int>()

    private fun active(): Boolean = SystemClock.uptimeMillis() <= traceUntil

    private fun tvState(): String {
        val v = target?.get() ?: return "target=null"
        val rv = try { XposedHelpers.callMethod(v, "getRecentsView") as? View } catch (_: Throwable) { null }
        val snap = try {
            val f = v.javaClass.getDeclaredField("mSnapshotView").also { it.isAccessible = true }
            val s = f.get(v) as? View
            s?.let { "snapAlpha=${it.alpha} snapVis=${it.visibility}" } ?: "snap=null"
        } catch (_: Throwable) { "snap=?" }
        return "tvHash=${System.identityHashCode(v)} tx=${v.translationX} ty=${v.translationY} scale=${v.scaleX} left=${v.left} alpha=${v.alpha} vis=${v.visibility} scrollX=${rv?.scrollX ?: -1} $snap"
    }

    private fun simState(sim: Any?): String {
        if (sim == null) return "sim=null"
        return try {
            val primary = XposedHelpers.getObjectField(sim, "taskPrimaryTranslation")
            val pv = XposedHelpers.getFloatField(primary, "value")
            val mat = XposedHelpers.getObjectField(sim, "mMatrix") as? Matrix
            val mv = mat?.let { FloatArray(9).also { a -> it.getValues(a) } }
            val crop = XposedHelpers.getObjectField(sim, "mTmpCropRect") as? Rect
            val cr = try { XposedHelpers.callMethod(sim, "getCurrentCornerRadius") } catch (_: Throwable) { null }
            "primary=$pv matrix=[${mv?.joinToString(",") { String.format("%.2f", it) }}] crop=$crop cornerRadius=$cr"
        } catch (t: Throwable) { "simErr=${t.message}" }
    }

    private fun hit(name: String, detail: String = "") {
        if (!active()) return
        if (!seen.add(name)) return
        val stack = Thread.currentThread().stackTrace
            .filterNot { it.className.startsWith("de.robv") || it.className.startsWith("java.lang.Thread") }
            .take(9).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        XposedBridge.log("$TAG recents trace HIT $name $detail | ${tvState()} | stack: $stack")
    }

    private fun frame(name: String, detail: String) {
        if (!active()) return
        val n = frames.merge(name, 1) { a, _ -> a + 1 } ?: 1
        if (n > 5) return
        XposedBridge.log("$TAG recents trace FRAME $name #$n $detail | ${tvState()}")
    }

    private fun fieldDeep(o: Any, name: String): Any? {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            try { val f = c.getDeclaredField(name); f.isAccessible = true; return f.get(o) } catch (_: Throwable) {}
            c = c.superclass
        }
        return null
    }

    private fun dumpOverlay(tag: String, v: View?) {
        try {
            val ov = v?.getOverlay() ?: return
            val group = try { XposedHelpers.callMethod(ov, "getOverlayViewGroup") } catch (_: Throwable) { null } ?: fieldDeep(ov, "mOverlayViewGroup") ?: fieldDeep(ov, "mOverlayViewGroup")
            if (group == null) {
                XposedBridge.log("$TAG recents trace OVERLAY $tag ov=${ov.javaClass.name} group=null")
                return
            }
            val g = group as? android.view.ViewGroup
            val sb = StringBuilder("ov=${ov.javaClass.simpleName} group=${group.javaClass.name} children=${g?.childCount ?: -1}")
            if (g != null) for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                val l = IntArray(2); c.getLocationOnScreen(l)
                sb.append(" | o").append(i).append("=").append(c.javaClass.simpleName).append("@").append(System.identityHashCode(c))
                    .append(" xy=").append(l[0]).append(",").append(l[1]).append(" tx=").append(c.translationX).append(" sc=").append(c.scaleX)
                    .append(" a=").append(c.alpha).append(" vis=").append(c.visibility).append(" ").append(c.width).append("x").append(c.height)
            }
            val draws = fieldDeep(group, "mDrawables") as? List<*>
            sb.append(" | drawables=").append(draws?.size ?: -1)
            draws?.forEachIndexed { i, d ->
                val db = try { XposedHelpers.callMethod(d!!, "getBounds") } catch (_: Throwable) { null }
                sb.append(" d").append(i).append("=").append(d?.javaClass?.name).append(" bounds=").append(db)
            }
            XposedBridge.log("$TAG recents trace OVERLAY $tag $sb")
        } catch (t: Throwable) { XposedBridge.log("$TAG recents trace OVERLAY $tag err=${t.message}") }
    }

    private fun dumpAllChildren(rv: ViewGroup?) {
        try {
            val p = rv ?: return
            val sb = StringBuilder("all=${p.childCount}")
            for (i in 0 until p.childCount) {
                val c = p.getChildAt(i); val l = IntArray(2); c.getLocationOnScreen(l)
                sb.append(" | c").append(i).append("=").append(c.javaClass.simpleName).append("@").append(System.identityHashCode(c))
                    .append(" xy=").append(l[0]).append(",").append(l[1]).append(" tx=").append(c.translationX).append(" sc=").append(c.scaleX)
                    .append(" a=").append(c.alpha).append(" vis=").append(c.visibility).append(" ").append(c.width).append("x").append(c.height)
                    .append(" tag=").append(try { c.tag?.toString()?.take(70) } catch (_: Throwable) { "?" })
            }
            XposedBridge.log("$TAG recents trace ALLCHILDREN $sb")
        } catch (t: Throwable) { XposedBridge.log("$TAG recents trace ALLCHILDREN err=${t.message}") }
    }

    private fun dumpRemote(label: String) {
        try {
            val v = target?.get() ?: return
            val rv = XposedHelpers.callMethod(v, "getRecentsView")
            val handles = XposedHelpers.callMethod(rv, "getRemoteTargetHandles") as? Array<*> ?: return
            val sb = StringBuilder(" len=").append(handles.size)
            for ((idx, h) in handles.withIndex()) {
                if (h == null) continue
                val sim = try { XposedHelpers.callMethod(h, "getTaskViewSimulator") } catch (_: Throwable) { null }
                sb.append(" h").append(idx).append("=").append(simState(sim))
                val tp = try { XposedHelpers.callMethod(h, "getTransformParams") } catch (_: Throwable) { null }
                if (tp != null) {
                    val alpha = try { XposedHelpers.callMethod(tp, "getTargetAlpha") } catch (_: Throwable) { "?" }
                    val corner = try { XposedHelpers.callMethod(tp, "getCornerRadius") } catch (_: Throwable) { "?" }
                    val progress = try { XposedHelpers.callMethod(tp, "getProgress") } catch (_: Throwable) { "?" }
                    sb.append(" tp(alpha=").append(alpha).append(",corner=").append(corner).append(",progress=").append(progress).append(")")
                    val ts = try { XposedHelpers.callMethod(tp, "getTargetSet") } catch (_: Throwable) { null }
                    if (ts != null) try {
                        val apps = XposedHelpers.getObjectField(ts, "apps") as? Array<*>
                        sb.append(" apps=").append(apps?.joinToString(",") { a ->
                            try { val t = XposedHelpers.getObjectField(a!!, "taskInfo"); "taskId=" + XposedHelpers.getIntField(t, "taskId") + ",pkg=" + XposedHelpers.getObjectField(t,"packageName") } catch (_: Throwable) { a?.javaClass?.simpleName ?: "null" }
                        })
                    } catch (_: Throwable) {}
                }
            }
            XposedBridge.log("$TAG recents trace REMOTE $label${sb} | ${tvState()}")
            if (label == "t+64ms") {
                try {
                    val rvG = rv as? android.view.ViewGroup
                    val out = StringBuilder("rv=${rvG?.width}x${rvG?.height} childCount=${rvG?.childCount}")
                    if (rvG != null) for (ci in 0 until rvG.childCount) {
                        val c = rvG.getChildAt(ci)
                        if (c.visibility == View.VISIBLE && c.alpha > 0.01f) {
                            val l = IntArray(2); c.getLocationOnScreen(l)
                            out.append(" | c").append(ci).append("=").append(c.javaClass.simpleName)
                                .append("@").append(System.identityHashCode(c)).append(" xy=").append(l[0]).append(",").append(l[1])
                                .append(" tx=").append(c.translationX).append(" sc=").append(c.scaleX).append(" a=").append(c.alpha)
                                .append(" vis=").append(c.visibility).append(" ").append(c.width).append("x").append(c.height)
                                .append(" tag=").append(try { c.tag.toString().take(80) } catch (_: Throwable) { "?" })
                        }
                    }
                    val par = rvG?.parent as? android.view.ViewGroup
                    if (par != null) for (ci in 0 until par.childCount) {
                        val c = par.getChildAt(ci)
                        if (c.visibility == View.VISIBLE && c.alpha > 0.01f) out.append(" | parentChild").append(ci).append("=").append(c.javaClass.simpleName).append("@").append(System.identityHashCode(c)).append(" a=").append(c.alpha)
                    }
                    val tv = target?.get()
                    if (tv != null) {
                        fun walk(v: View, depth: Int) {
                            if (v is android.view.SurfaceView || v is android.view.TextureView || v.javaClass.simpleName.contains("Snapshot", true) || v.javaClass.simpleName.contains("Image", true)) {
                                out.append(" | targetChild ").append(v.javaClass.name).append("@").append(System.identityHashCode(v)).append(" a=").append(v.alpha).append(" vis=").append(v.visibility)
                            }
                            if (v is android.view.ViewGroup && depth < 5) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
                        }
                        walk(tv, 0)
                    }
                    val rvv = rv as? View; out.append(" | overlay=").append(rvv?.getOverlay()?.javaClass?.name)
                    XposedBridge.log("$TAG recents trace CHILDREN $label $out")
                    dumpAllChildren(rvG)
                    dumpOverlay("recents", rvv)
                    dumpOverlay("parent", rvG?.parent as? View)
                    dumpOverlay("decor", rvv?.rootView)
                } catch (t: Throwable) { XposedBridge.log("$TAG recents trace CHILDREN err=${t.message}") }
            }
        } catch (t: Throwable) { XposedBridge.log("$TAG recents trace REMOTE $label err=${t.message}") }
    }

    fun install(classLoader: ClassLoader) {
        try {
            val taskView = XposedHelpers.findClassIfExists("com.android.quickstep.recents.views.TaskView", classLoader)
            if (taskView != null) {
                XposedBridge.hookAllMethods(taskView, "launchWithAnimation", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val v = param.thisObject as? View
                        val running = try { XposedHelpers.callMethod(v!!, "isRunningTask") as? Boolean ?: false } catch (_: Throwable) { false }
                        if (running) {
                            traceUntil = SystemClock.uptimeMillis() + 1500L
                            target = v?.let { WeakReference(it) }
                            seen.clear(); frames.clear()
                            XposedBridge.log("$TAG recents trace START running=true 1500ms ${tvState()}")
                        }
                        hit("TaskView.launchWithAnimation", "running=$running args=${param.args?.joinToString(",")}")
                    }
                })
                XposedBridge.hookAllMethods(taskView, "launchWithoutAnimation", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) { hit("TaskView.launchWithoutAnimation", "args=${param.args?.joinToString(",")}") }
                })
            }
            val utils = XposedHelpers.findClassIfExists("com.android.quickstep.recents.views.RecentsViewUtils", classLoader)
            if (utils != null) XposedBridge.hookAllMethods(utils, "setLaunchingTaskView", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    hit("RecentsViewUtils.setLaunchingTaskView", "arg=${param.args?.firstOrNull()?.javaClass?.simpleName}")
                    if (param.args?.firstOrNull() != null) {
                        val handler = android.os.Handler(android.os.Looper.getMainLooper())
                        for (d in longArrayOf(16L, 32L, 64L, 160L)) {
                            handler.postDelayed({ dumpRemote("t+${d}ms") }, d)
                        }
                    }
                }
            })
            val rv = XposedHelpers.findClassIfExists("com.android.quickstep.recents.views.RecentsView", classLoader)
            if (rv != null) {
                val wanted = setOf("switchToScreenshot", "finishRecentsAnimation", "onTaskLaunchAnimationEnd", "snapToPage", "startLaunchTaskForTaskView")
                for (m in rv.declaredMethods) {
                    val n = m.name
                    if (n in wanted || (!n.startsWith("lambda$") && Regex("(?i).*(launch.*task|launch.*live|live.*tile|finish.*recents|snapToPage).*").matches(n))) {
                        XposedBridge.hookAllMethods(rv, n, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                hit("RecentsView.$n", "args=${param.args?.take(3)?.joinToString(",")}")
                            }
                        })
                    }
                }
            }
            val simCls = XposedHelpers.findClassIfExists("com.android.quickstep.util.TaskViewSimulator", classLoader)
            if (simCls != null) XposedBridge.hookAllMethods(simCls, "apply", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) { frame("TaskViewSimulator.apply", simState(param.thisObject)) }
            })
            val tpCls = XposedHelpers.findClassIfExists("com.android.quickstep.util.TransformParams", classLoader)
            if (tpCls != null) for (m in tpCls.declaredMethods) {
                if (m.name.startsWith("lambda$") || m.name.startsWith("access$")) continue
                XposedBridge.hookAllMethods(tpCls, m.name, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!active()) return
                        val detail = try {
                            val alpha = XposedHelpers.callMethod(param.thisObject, "getTargetAlpha")
                            val corner = XposedHelpers.callMethod(param.thisObject, "getCornerRadius")
                            val prog = XposedHelpers.callMethod(param.thisObject, "getProgress")
                            "alpha=$alpha corner=$corner progress=$prog args=${param.args?.joinToString(",")?.take(100)}"
                        } catch (_: Throwable) { "args=${param.args?.joinToString(",")?.take(120)}" }
                        frame("TransformParams.${m.name}", detail)
                    }
                })
            }
            XposedBridge.log("$TAG recents trace hooks installed")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG recents trace install failed: ${t.message}")
        }
    }
}
