package de.zadur.android.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.zadur.core.export.EpubWriter
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

/** Strips GPS/EXIF metadata by re-encoding images and reads cover metadata for EPUB export. */
object ImageSanitizer {
    private const val MAX_PHOTO_PX = 2560

    fun sanitizePhotoToJpeg(file: File): ByteArray? {
        val ext = file.extension.lowercase()
        if (ext !in setOf("jpg", "jpeg", "png", "webp", "heic", "heif")) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null

        val maxSide = maxOf(w, h)
        var sample = 1
        while (maxSide / sample > MAX_PHOTO_PX * 2) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val finalBmp = if (maxOf(decoded.width, decoded.height) > MAX_PHOTO_PX) {
            val scale = MAX_PHOTO_PX.toFloat() / maxOf(decoded.width, decoded.height)
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else decoded

        return try {
            val out = ByteArrayOutputStream()
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            out.toByteArray()
        } finally {
            finalBmp.recycle()
        }
    }

    fun readCoverForEpub(coverFile: File?): EpubWriter.CoverInfo? {
        if (coverFile == null || !coverFile.isFile) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(coverFile.absolutePath, opts)
        val w = opts.outWidth.takeIf { it > 0 } ?: 1600
        val h = opts.outHeight.takeIf { it > 0 } ?: 2400
        val ext = coverFile.extension.lowercase()
        val isPng = ext == "png"
        val isKnown = ext in setOf("jpg", "jpeg", "png")
        val bytes = if (isKnown) coverFile.readBytes() else (sanitizePhotoToJpeg(coverFile) ?: return null)
        return EpubWriter.CoverInfo(
            fileName = if (isPng) "cover.png" else "cover.jpg",
            mimeType = if (isPng) "image/png" else "image/jpeg",
            bytes = bytes,
            width = w,
            height = h
        )
    }
}
