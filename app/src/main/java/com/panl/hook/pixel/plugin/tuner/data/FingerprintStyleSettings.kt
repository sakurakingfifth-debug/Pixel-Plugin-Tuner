package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface FingerprintCustomStyle {
    data class Text(val text: String) : FingerprintCustomStyle
    data class Image(val pngBase64: String) : FingerprintCustomStyle
}

/**
 * One Secure setting stores either a single text/emoji style or a pre-rendered
 * 250px transparent PNG image (Base64). Keeping it in one key makes switching
 * or clearing styles atomic.
 */
object FingerprintStyleSettings {
    const val KEY_CUSTOM_STYLE = "pixel_tuner_fingerprint_custom_style"
    const val KEY_CUSTOM_SIZE = "pixel_tuner_fingerprint_custom_size"
    private const val TEXT_PREFIX = "text:"
    private const val IMAGE_PREFIX = "image:"

    fun read(context: Context): FingerprintCustomStyle? =
        parse(readSecureString(context, KEY_CUSTOM_STYLE, null))

    fun parse(raw: String?): FingerprintCustomStyle? {
        if (raw.isNullOrEmpty()) return null
        return try {
            when {
                raw.startsWith(TEXT_PREFIX) -> {
                    val text = String(
                        Base64.decode(raw.removePrefix(TEXT_PREFIX), Base64.NO_WRAP),
                        Charsets.UTF_8,
                    )
                    text.takeIf { it.isNotEmpty() }?.let(FingerprintCustomStyle::Text)
                }
                raw.startsWith(IMAGE_PREFIX) -> {
                    val image = raw.removePrefix(IMAGE_PREFIX)
                    image.takeIf { it.isNotEmpty() }?.let(FingerprintCustomStyle::Image)
                }
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun encode(style: FingerprintCustomStyle): String = when (style) {
        is FingerprintCustomStyle.Text -> TEXT_PREFIX +
            Base64.encodeToString(style.text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        is FingerprintCustomStyle.Image -> IMAGE_PREFIX + style.pngBase64
    }

    suspend fun save(context: Context, style: FingerprintCustomStyle): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureString(context, KEY_CUSTOM_STYLE, encode(style)).getOrThrow()
            }
        }

    suspend fun clear(context: Context): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureString(context, KEY_CUSTOM_STYLE, "").getOrThrow()
            }
        }

    fun readSize(context: Context): Int =
        readSecureInt(
            context,
            KEY_CUSTOM_SIZE,
            FingerprintStyleRenderer.ICON_SIZE_PX,
        ).coerceIn(
            FingerprintStyleRenderer.MIN_ICON_SIZE_PX,
            FingerprintStyleRenderer.MAX_ICON_SIZE_PX,
        )

    suspend fun saveSize(context: Context, sizePx: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                writeSecureInt(
                    context,
                    KEY_CUSTOM_SIZE,
                    sizePx.coerceIn(
                        FingerprintStyleRenderer.MIN_ICON_SIZE_PX,
                        FingerprintStyleRenderer.MAX_ICON_SIZE_PX,
                    ),
                ).getOrThrow()
            }
        }
}
