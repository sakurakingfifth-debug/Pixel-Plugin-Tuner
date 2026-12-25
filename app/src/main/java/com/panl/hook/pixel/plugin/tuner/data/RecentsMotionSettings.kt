package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context

/**
 * Defaults for the recent-task card-only motion.
 *
 * Values live in the module's SharedPreferences file `recents_motion`; the
 * launcher hook reads them across processes with XSharedPreferences. Writing
 * the defaults from the module process also lets LSPosed create its
 * xposedsharedprefs mirror on devices where direct cross-app file access is
 * blocked by SELinux.
 */
object RecentsMotionSettings {
    const val PREFS_NAME = "recents_motion"

    fun ensureDefaults(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var changed = false
        fun putIfMissing(key: String, value: Any) {
            if (!prefs.contains(key)) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Float -> editor.putFloat(key, value)
                }
                changed = true
            }
        }
        // Independent switches, all enabled by default.
        putIfMissing("card_motion_enabled", true)
        putIfMissing("fix_focus_slide", true)
        putIfMissing("fix_others_delay", true)
        putIfMissing("fix_exit_fade", true)
        putIfMissing("fix_actions_delay", true)
        putIfMissing("card_motion_log", false)
        putIfMissing("card_enter_duration_ms", 500)
        putIfMissing("card_exit_duration_ms", 350)
        putIfMissing("focus_fade_end_fraction", 0.60f)
        putIfMissing("focus_start_fraction", 0.32f)
        putIfMissing("others_start_fraction", 0.60f)
        putIfMissing("others_end_fraction", 0.90f)
        putIfMissing("actions_start_fraction", 0.80f)
        putIfMissing("focus_slide_distance_factor", 1.0f)
        putIfMissing("focus_slide_damping_ratio", 0.85f)
        putIfMissing("focus_slide_cycles", 2.2f)
        if (changed) editor.apply()
    }
}
