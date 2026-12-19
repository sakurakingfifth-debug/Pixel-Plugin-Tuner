package com.panl.hook.pixel.plugin.tuner.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.Base64
import kotlin.math.max
import kotlin.math.min

object FingerprintStyleRenderer {
    const val MIN_ICON_SIZE_PX = 10
    const val ICON_SIZE_PX = 250
    const val MAX_ICON_SIZE_PX = 400

    fun render(
        style: FingerprintCustomStyle,
        tintColor: Int,
        size: Int = ICON_SIZE_PX,
    ): Bitmap? = when (style) {
        is FingerprintCustomStyle.Text -> renderText(style.text, tintColor, size)
        is FingerprintCustomStyle.Image -> renderImage(style.pngBase64, size)
    }

    fun renderText(text: String, tintColor: Int, size: Int = ICON_SIZE_PX): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = tintColor
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.LEFT
            textSize = size.toFloat()
        }
        val inset = max(2f, size * 0.02f)
        val available = size - inset * 2f
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val initialMetrics = paint.fontMetrics
        var width = bounds.width().toFloat().takeIf { it > 0f }
            ?: paint.measureText(text).coerceAtLeast(1f)
        var height = bounds.height().toFloat().takeIf { it > 0f }
            ?: (initialMetrics.descent - initialMetrics.ascent).coerceAtLeast(1f)
        val scale = min(available / width, available / height)
        paint.textSize *= scale
        paint.getTextBounds(text, 0, text.length, bounds)
        val metrics = paint.fontMetrics
        width = bounds.width().toFloat().takeIf { it > 0f }
            ?: paint.measureText(text).coerceAtLeast(1f)
        height = bounds.height().toFloat().takeIf { it > 0f }
            ?: (metrics.descent - metrics.ascent).coerceAtLeast(1f)
        val x = if (bounds.width() > 0) {
            size / 2f - bounds.exactCenterX()
        } else {
            size / 2f - width / 2f
        }
        val baseline = if (bounds.height() > 0) {
            size / 2f - bounds.exactCenterY()
        } else {
            size / 2f - (metrics.ascent + metrics.descent) / 2f
        }
        canvas.drawText(text, x, baseline, paint)
        return bitmap
    }

    fun renderImage(pngBase64: String, size: Int = ICON_SIZE_PX): Bitmap? {
        val raw = try {
            Base64.decode(pngBase64, Base64.NO_WRAP)
        } catch (_: Throwable) {
            return null
        }
        val source = try {
            BitmapFactory.decodeByteArray(raw, 0, raw.size)
        } catch (_: Throwable) {
            null
        } ?: return null
        val fitted = fitBitmap(source, size)
        if (fitted !== source) source.recycle()
        return fitted
    }

    fun fitBitmap(source: Bitmap, size: Int): Bitmap {
        if (source.width == size && source.height == size) {
            return source.copy(Bitmap.Config.ARGB_8888, true)
        }
        val target = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)
        val scale = min(size.toFloat() / source.width, size.toFloat() / source.height)
        val drawWidth = source.width * scale
        val drawHeight = source.height * scale
        val left = (size - drawWidth) / 2f
        val top = (size - drawHeight) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, android.graphics.RectF(left, top, left + drawWidth, top + drawHeight), paint)
        return target
    }
}
