package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Controls the device-entry background protection drawn behind the UDFPS
 * fingerprint icon. Enabled by default to preserve the stock appearance.
 */
object FingerprintSettings {
    const val KEY_WHITE_BACKGROUND = "pixel_tuner_fingerprint_white_background"

    fun read(context: Context): Boolean =
        readSecureInt(context, KEY_WHITE_BACKGROUND, 1) != 0

    suspend fun setEnabled(context: Context, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(
                    context,
                    KEY_WHITE_BACKGROUND,
                    if (enabled) 1 else 0,
                ).getOrThrow()
            }
        }
}
