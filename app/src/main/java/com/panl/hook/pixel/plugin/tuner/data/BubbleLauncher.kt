package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import android.content.Intent

/**
 * The bubble page lives in the settings app, but Android 17's app-bubble
 * windowing mode is owned by SystemUI. The app sends a package name to our
 * SystemUI hook, which asks BubbleController to launch that app's launcher
 * activity as a bubble. Selections are stored privately in the app.
 */
object BubbleLauncher {
    const val ACTION_OPEN_APP_BUBBLE =
        "com.panl.hook.pixel.plugin.tuner.action.OPEN_APP_BUBBLE"
    const val ACTION_SYNC_BUBBLE_APPS =
        "com.panl.hook.pixel.plugin.tuner.action.SYNC_BUBBLE_APPS"
    const val EXTRA_PACKAGE = "com.panl.hook.pixel.plugin.tuner.extra.APP_PACKAGE"
    const val EXTRA_PACKAGES = "com.panl.hook.pixel.plugin.tuner.extra.APP_PACKAGES"
    const val SYSTEMUI_PACKAGE = "com.android.systemui"

    private const val PREFS_NAME = "pixel_tuner_bubble_apps"
    private const val PREF_PACKAGES = "packages"

    fun openApp(context: Context, packageName: String): Boolean = runCatching {
        context.sendBroadcast(
            Intent(ACTION_OPEN_APP_BUBBLE)
                .setPackage(SYSTEMUI_PACKAGE)
                .putExtra(EXTRA_PACKAGE, packageName),
        )
    }.isSuccess

    /**
     * Publish the page's chosen apps to SystemUI so they appear in the system
     * bubble overflow panel (opened from the + button in the bubble bar).
     */
    fun syncApps(context: Context, packages: Set<String>): Boolean = runCatching {
        context.sendBroadcast(
            Intent(ACTION_SYNC_BUBBLE_APPS)
                .setPackage(SYSTEMUI_PACKAGE)
                .putStringArrayListExtra(EXTRA_PACKAGES, ArrayList(packages)),
        )
    }.isSuccess

    fun readPackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(PREF_PACKAGES, emptySet())
            ?.toSet()
            .orEmpty()

    fun savePackages(context: Context, packages: Set<String>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(PREF_PACKAGES, packages)
            .apply()
    }
}
