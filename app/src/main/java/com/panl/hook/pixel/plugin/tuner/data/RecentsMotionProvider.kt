package com.panl.hook.pixel.plugin.tuner.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Read-only bridge for the launcher process. XSharedPreferences is not
 * available on every LSPosed/SELinux combination, so RecentsCardMotion reads the
 * same module SharedPreferences through this tiny exported provider.
 */
class RecentsMotionProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        if (method != "get") return out
        val context = context ?: return out
        val prefs = context.getSharedPreferences(
            RecentsMotionSettings.PREFS_NAME,
            android.content.Context.MODE_PRIVATE,
        )
        out.putBoolean("card_motion_enabled", prefs.getBoolean("card_motion_enabled", true))
        out.putBoolean("fix_focus_slide", prefs.getBoolean("fix_focus_slide", true))
        out.putBoolean("fix_others_delay", prefs.getBoolean("fix_others_delay", true))
        out.putBoolean("fix_exit_fade", prefs.getBoolean("fix_exit_fade", true))
        out.putBoolean("fix_actions_delay", prefs.getBoolean("fix_actions_delay", true))
        out.putBoolean("card_motion_log", prefs.getBoolean("card_motion_log", false))
        out.putInt("card_enter_duration_ms", prefs.getInt("card_enter_duration_ms", 500))
        out.putInt("card_exit_duration_ms", prefs.getInt("card_exit_duration_ms", 350))
        out.putFloat("focus_fade_end_fraction", prefs.getFloat("focus_fade_end_fraction", 0.60f))
        out.putFloat("focus_start_fraction", prefs.getFloat("focus_start_fraction", 0.32f))
        out.putFloat("others_start_fraction", prefs.getFloat("others_start_fraction", 0.60f))
        out.putFloat("others_end_fraction", prefs.getFloat("others_end_fraction", 0.90f))
        out.putFloat("actions_start_fraction", prefs.getFloat("actions_start_fraction", 0.80f))
        out.putFloat("focus_slide_distance_factor", prefs.getFloat("focus_slide_distance_factor", 1.0f))
        out.putFloat("focus_slide_damping_ratio", prefs.getFloat("focus_slide_damping_ratio", 0.85f))
        out.putFloat("focus_slide_cycles", prefs.getFloat("focus_slide_cycles", 2.2f))
        return out
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
