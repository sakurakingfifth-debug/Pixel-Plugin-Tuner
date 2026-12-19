package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings for the optional side-back gesture that opens the bubble add-app
 * panel. Stored in Settings.Secure so the SystemUI hook can read the same
 * values without an extra bridge.
 */
object BubbleBackGestureSettings {
    const val KEY_ENABLED = "pixel_tuner_bubble_back_hold_enabled"
    const val KEY_SECONDS = "pixel_tuner_bubble_back_hold_seconds"
    const val KEY_INSTANT = "pixel_tuner_bubble_back_hold_instant"
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 15
    const val DEFAULT_SECONDS = 3

    fun readEnabled(context: Context): Boolean =
        readSecureInt(context, KEY_ENABLED, 0) != 0

    fun readSeconds(context: Context): Int =
        readSecureInt(context, KEY_SECONDS, DEFAULT_SECONDS).coerceIn(
            MIN_SECONDS,
            MAX_SECONDS,
        )

    fun readInstantEnabled(context: Context): Boolean =
        readSecureInt(context, KEY_INSTANT, 0) != 0

    suspend fun setEnabled(context: Context, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(
                    context,
                    KEY_ENABLED,
                    if (enabled) 1 else 0,
                ).getOrThrow()
            }
        }

    suspend fun setSeconds(context: Context, seconds: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(
                    context,
                    KEY_SECONDS,
                    seconds.coerceIn(MIN_SECONDS, MAX_SECONDS),
                ).getOrThrow()
            }
        }

    suspend fun setInstantEnabled(context: Context, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(
                    context,
                    KEY_INSTANT,
                    if (enabled) 1 else 0,
                ).getOrThrow()
            }
        }
}
