package com.panl.hook.pixel.plugin.tuner

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * Pixel Launcher keeps one cached bitmap per package and does not reload
 * night-qualified adaptive-icon resources when the system theme changes.
 * The manifest declares two launcher aliases with fixed light/dark icons;
 * flipping their enabled state sends the package-changed broadcast, which
 * makes the launcher reload the right bitmap immediately.
 */
object LauncherIconSync {
    private const val PACKAGE = "com.panl.hook.pixel.plugin.tuner"
    private val light = ComponentName(PACKAGE, "$PACKAGE.LauncherLight")
    private val dark = ComponentName(PACKAGE, "$PACKAGE.LauncherDark")

    fun sync(context: Context, configuration: Configuration = context.resources.configuration) {
        val night = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        syncNight(context, night)
    }

    fun syncNight(context: Context, night: Boolean) {
        val pm = context.packageManager
        val enable = if (night) dark else light
        val disable = if (night) light else dark
        try {
            // Disable the old entry first so the launcher never sees two
            // MAIN/LAUNCHER aliases for the same package.
            if (pm.getComponentEnabledSetting(disable) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(
                    disable,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            if (pm.getComponentEnabledSetting(enable) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(
                    enable,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        } catch (_: Throwable) {
            // Keep the currently enabled alias if the package manager rejects
            // the update; the launcher icon simply remains unchanged.
        }
    }
}
