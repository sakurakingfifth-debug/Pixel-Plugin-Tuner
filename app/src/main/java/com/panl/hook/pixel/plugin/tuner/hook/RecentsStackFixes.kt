package com.panl.hook.pixel.plugin.tuner.hook

import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * 堆叠后台卡片几何。
 *
 * 左侧旧任务不再使用连续衰减公式，而是按层查表：
 *   rel = -1 / -2 / -3  ->  露出约 0.170W / 0.215W / 0.250W
 *   scale = 0.94 / 0.90 / 0.86
 * a > HIDE_AFTER 的更深卡片完全被第 4 层盖住，直接隐藏；右侧保持原公式。
 */
internal object StackGeometry {
    private val PEEK = floatArrayOf(0f, 0.170f, 0.215f, 0.250f)
    private val SCALE = floatArrayOf(1f, 0.94f, 0.90f, 0.86f)
    private const val MAX_DEPTH = 3f
    private const val HIDE_AFTER = 4f
    private const val RIGHT_HIDE = 2.5f

    class Out(
        val tx: Float,
        val scale: Float,
        val z: Float,
        val hide: Boolean,
    )

    /** rel >= 0：焦点右侧（较新的任务），沿用原公式。 */
    fun right(rel: Float, screenW: Float, pageSpacing: Float): Out =
        Out(
            tx = -rel * (0.096f * screenW + pageSpacing),
            scale = 1f,
            z = 10f * rel,
            hide = rel > RIGHT_HIDE,
        )

    /** rel < 0：焦点左侧（较旧的任务），露出距离查表，缩放 0.94/0.90/0.86。 */
    fun left(rel: Float, cardW: Float, screenW: Float, pageSpacing: Float): Out {
        val a = -rel
        val stride = cardW + pageSpacing
        val peek = interp(PEEK, a) * screenW
        val scale = if (a <= MAX_DEPTH) {
            interp(SCALE, a)
        } else {
            (SCALE.last() - 0.04f * (a - MAX_DEPTH)).coerceAtLeast(0.78f)
        }
        return Out(
            tx = a * stride - peek,
            scale = scale,
            z = 10f * rel,
            hide = a > HIDE_AFTER,
        )
    }

    private fun interp(table: FloatArray, a: Float): Float {
        val x = a.coerceIn(0f, (table.size - 1).toFloat())
        val i = x.toInt()
        if (i >= table.size - 1) return table.last()
        return table[i] + (table[i + 1] - table[i]) * (x - i)
    }
}

/**
 * 统一写入路径：applyOffsets 只更新缓存并调用原生 applyTranslationX/applyScale，
 * 由 LauncherRecentsHook 的 after hook 合成 “原生分量 + 堆叠分量”。
 * 这样关闭卡片时原生补位动画不会再被模块写入的绝对值覆盖。
 */
internal object TaskTransform {
    private var applyTx: Method? = null
    private var applyScale: Method? = null

    /** 在 LauncherRecentsHook.install() 里找到 TaskView 类后调用一次。 */
    fun init(taskViewClass: Class<*>) {
        applyTx = taskViewClass.getDeclaredMethod("applyTranslationX")
            .also { it.isAccessible = true }
        applyScale = taskViewClass.getDeclaredMethod("applyScale")
            .also { it.isAccessible = true }
    }

    fun commit(view: View, cache: FloatArray, tx: Float, scale: Float, z: Float) {
        cache[0] = tx
        cache[1] = scale
        cache[2] = z
        try {
            applyScale?.invoke(view)
            applyTx?.invoke(view)
        } catch (_: Throwable) {
            // 兜底：极少数 ROM 上方法不可用时退回直接写入，避免卡片完全不可见。
            view.translationX = tx
            view.scaleX = scale
            view.scaleY = scale
        }
        if (abs(view.translationZ - z) > 0.01f) view.translationZ = z
    }
}

/**
 * 同一帧、同一 scrollX、同一过渡进度、同一子 View 数量时，applyOffsets 只算一轮。
 * 帧时间来自 Choreographer.frameTimeNanos；所有调用都在主线程的 hook 回调中。
 */
internal object PassDedup {
    private var lastKey = 0L

    fun skip(rv: ViewGroup): Boolean {
        val frameNanos = try {
            (XposedHelpers.callMethod(Choreographer.getInstance(), "getFrameTimeNanos") as? Number)
                ?.toLong() ?: 0L
        } catch (_: Throwable) {
            0L
        }
        // 拿不到帧时间时不做去重，避免同帧键退化成“永远相同”而漏掉真实更新。
        if (frameNanos == 0L) return false
        val fractionBits = RecentsCardMotion.currentFractionBits()
        val key = frameNanos xor
            (rv.scrollX.toLong() shl 40) xor
            (fractionBits shl 8) xor
            rv.childCount.toLong()
        if (key == lastKey) return true
        lastKey = key
        return false
    }
}

/** 记录被中途取消的退场中每张卡当前的 alpha 与相对堆叠缓存的额外位移。 */
internal class CardSnapshot(val alpha: Float, val offsetX: Float)

internal object Continuity {
    private var lastRv: ViewGroup? = null
    private var lastAt = 0L
    private val lastCards = WeakHashMap<View, CardSnapshot>()

    /** 在 finishPlan() 真正中途取消（取消后仍为 cancelled）时调用。 */
    fun capture(rv: ViewGroup, isCard: (View) -> Boolean, cachedTx: (View) -> Float?) {
        lastCards.clear()
        for (i in 0 until rv.childCount) {
            val v = rv.getChildAt(i)
            if (!isCard(v) || v.visibility != View.VISIBLE) continue
            lastCards[v] = CardSnapshot(
                alpha = v.alpha,
                offsetX = v.translationX - (cachedTx(v) ?: 0f),
            )
        }
        lastRv = rv
        lastAt = SystemClock.uptimeMillis()
    }

    /** 在 prepare() 新建进场 plan 时调用；只接 120ms 内刚被取消的退场。 */
    fun restoreInto(plan: RecentsCardMotion.TransitionPlan, rv: ViewGroup) {
        if (plan.entering && lastRv === rv && SystemClock.uptimeMillis() - lastAt < 120L) {
            plan.start.putAll(lastCards)
        }
        lastCards.clear()
        lastRv = null
    }
}

internal object PlanGuard {
    /** prepare() 开头：同方向、40ms 内的重复请求复用已有 plan。 */
    fun shouldReuse(active: RecentsCardMotion.TransitionPlan?, entering: Boolean): Boolean =
        active != null && !active.finished && active.entering == entering &&
            SystemClock.uptimeMillis() - active.startedUptime < 40L

    /** 退场已经淡出到 >= 90% 时被取消：按完成收尾，避免留下半透明残膜。 */
    fun effectiveCancelled(plan: RecentsCardMotion.TransitionPlan, cancelled: Boolean): Boolean =
        cancelled && !(!plan.entering && plan.fraction >= 0.9f)
}
