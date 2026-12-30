package com.velox.ai.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File

/** An image attachment ready to be sent inline to Gemini. */
data class Attachment(val path: String, val mimeType: String, val base64: String)

object Attachments {

    private val MIME_BY_EXTENSION = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
        "webp" to "image/webp", "gif" to "image/gif", "heic" to "image/heic",
    )

    /**
     * Reads an image file, downsamples it to ≤ [maxDim] px and base64-encodes it.
     * Returns null for anything that is not a decodable image.
     */
    fun load(path: String, maxDim: Int = 1280): Attachment? {
        val file = File(path)
        if (!file.exists() || file.length() == 0L) return null
        val mime = MIME_BY_EXTENSION[file.extension.lowercase()] ?: return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) sample *= 2
        val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null

        val scaled = if (decoded.width > maxDim || decoded.height > maxDim) {
            val ratio = maxDim.toFloat() / maxOf(decoded.width, decoded.height)
            Bitmap.createScaledBitmap(decoded, (decoded.width * ratio).toInt().coerceAtLeast(1), (decoded.height * ratio).toInt().coerceAtLeast(1), true)
        } else decoded

        val out = ByteArrayOutputStream()
        val format = if (mime == "image/png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        scaled.compress(format, 88, out)
        if (scaled !== decoded) decoded.recycle()

        return Attachment(
            path = path,
            mimeType = if (format == Bitmap.CompressFormat.PNG) "image/png" else "image/jpeg",
            base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP),
        )
    }
}
