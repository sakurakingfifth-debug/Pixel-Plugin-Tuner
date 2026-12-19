package com.panl.hook.pixel.plugin.tuner.data

/**
 * Checks whether this app can actually execute a command as UID 0.
 * This is a functional check: the su binary merely being present does not
 * count when the root manager has not granted this app access.
 */
object RootDetector {
    fun detect(): Boolean {
        return try {
            val result = RootShell.exec("id -u", timeoutSeconds = 5)
            if (!result.ok) return false
            result.output.lineSequence().any { it.trim() == "0" }
        } catch (_: Throwable) {
            false
        }
    }
}
