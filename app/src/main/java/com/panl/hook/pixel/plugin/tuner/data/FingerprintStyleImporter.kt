package com.panl.hook.pixel.plugin.tuner.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.util.Base64
import com.caverock.androidsvg.SVG
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.min

/**
 * Loads a user-selected SVG / PNG / WebP through the system file picker and
 * rasterizes it to a 400px transparent PNG stored with the custom fingerprint
 * style. The input URI is not persisted because its pixels are copied.
 */
object FingerprintStyleImporter {
    private const val MAX_INPUT_BYTES = 8 * 1024 * 1024

    fun importImage(
        context: Context,
        uri: Uri,
        size: Int = FingerprintStyleRenderer.MAX_ICON_SIZE_PX,
    ): Result<FingerprintCustomStyle.Image> {
        return runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_INPUT_BYTES) error("图片过大")
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            } ?: error("图片载入失败")
            if (bytes.isEmpty()) error("图片载入失败")

            val bitmap = when {
                isPng(bytes) || isWebp(bytes) -> {
                    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: error("图片载入失败")
                    val fitted = FingerprintStyleRenderer.fitBitmap(source, size)
                    if (fitted !== source) source.recycle()
                    fitted
                }
                looksLikeSvg(bytes) -> renderSvg(bytes, size)
                else -> error("仅支持 SVG、PNG、WebP 图片")
            }
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                bitmap.recycle()
                error("图片载入失败")
            }
            bitmap.recycle()
            FingerprintCustomStyle.Image(
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP),
            )
        }.recoverCatching { error ->
            if (error.message in knownMessages) throw error
            throw IllegalStateException("图片载入失败", error)
        }
    }

    private val knownMessages = setOf(
        "仅支持 SVG、PNG、WebP 图片",
        "图片载入失败",
        "图片过大",
    )

    private fun isPng(bytes: ByteArray): Boolean {
        val signature = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (bytes.size < signature.size) return false
        return signature.indices.all { (bytes[it].toInt() and 0xFF) == signature[it] }
    }

    private fun isWebp(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"
    }

    private fun looksLikeSvg(bytes: ByteArray): Boolean {
        val head = String(
            bytes,
            0,
            min(bytes.size, 4096),
            Charsets.UTF_8,
        ).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (!head.contains("<svg", ignoreCase = true)) return false
        return head.startsWith("<svg", ignoreCase = true) ||
            head.startsWith("<?xml", ignoreCase = true) ||
            head.startsWith("<!--")
    }

    private fun renderSvg(bytes: ByteArray, size: Int): Bitmap {
        val svg = try {
            SVG.getFromInputStream(ByteArrayInputStream(bytes))
        } catch (_: Throwable) {
            error("图片载入失败")
        }
        val documentWidth = svg.documentWidth.takeIf { it > 0f } ?: 24f
        val documentHeight = svg.documentHeight.takeIf { it > 0f } ?: 24f
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            // renderToPicture() keeps the document's intrinsic size. Draw the
            // resulting vector picture into the target canvas ourselves so SVGs
            // that only define a viewBox (or a small width/height) still fill
            // the same area as PNG and WebP imports.
            val picture = svg.renderToPicture(
                ceil(documentWidth).toInt().coerceAtLeast(1),
                ceil(documentHeight).toInt().coerceAtLeast(1),
            )
            val canvas = Canvas(bitmap)
            val scale = min(size / documentWidth, size / documentHeight)
            val drawWidth = documentWidth * scale
            val drawHeight = documentHeight * scale
            canvas.save()
            canvas.translate((size - drawWidth) / 2f, (size - drawHeight) / 2f)
            canvas.scale(scale, scale)
            canvas.drawPicture(picture)
            canvas.restore()
        } catch (_: Throwable) {
            bitmap.recycle()
            error("图片载入失败")
        }
        return bitmap
    }
}
