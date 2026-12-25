package com.panl.hook.pixel.plugin.tuner.hook

import de.robv.android.xposed.XposedHelpers

/**
 * Pixel Launcher 17 ships with two different Recents view package layouts:
 * newer AOSP builds use com.android.quickstep.recents.views.*, while the
 * PixelOS/Nothing build uses com.android.quickstep.views.*. Resolve both so a
 * missing package name does not abort the whole Launcher hook installation.
 */
internal object RecentsCompat {
    private val packages = arrayOf(
        "com.android.quickstep.recents.views",
        "com.android.quickstep.views",
    )

    fun find(simpleName: String, classLoader: ClassLoader): Class<*>? {
        for (pkg in packages) {
            try {
                val cls = XposedHelpers.findClassIfExists("$pkg.$simpleName", classLoader)
                if (cls != null) return cls
            } catch (_: Throwable) {}
        }
        return null
    }

    fun require(simpleName: String, classLoader: ClassLoader): Class<*> {
        return find(simpleName, classLoader)
            ?: throw ClassNotFoundException("$simpleName (recents.views / quickstep.views)")
    }
}
