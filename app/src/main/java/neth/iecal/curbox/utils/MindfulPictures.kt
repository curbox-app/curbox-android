package neth.iecal.curbox.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlin.math.roundToInt

/**
 * The pictures people add to mindful messages. Each one is copied into Curbox's own storage,
 * turned upright and made smaller, so the overlay can show it quickly from any process.
 * Settings keep only the file names.
 */
object MindfulPictures {
    const val MAX_COUNT = 10
    private const val DIRECTORY = "mindful_pictures"
    private const val MAX_SIDE = 1080
    private const val JPEG_QUALITY = 90

    /** Copies a picture in and returns its new file name. Runs on a background thread. */
    fun import(context: Context, open: () -> InputStream): String {
        val directory = directory(context).apply { mkdirs() }
        val temp = File.createTempFile("mindful_import", null, context.cacheDir)
        try {
            open().use { input -> temp.outputStream().use { input.copyTo(it) } }
            val picture = decodeUpright(temp, MAX_SIDE) ?: error("Picture could not be read")
            val scaled = scaleDown(picture, MAX_SIDE)
            val keepsTransparency = scaled.hasAlpha()
            val name = UUID.randomUUID().toString() + if (keepsTransparency) ".png" else ".jpg"
            File(directory, name).outputStream().use {
                scaled.compress(
                    if (keepsTransparency) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                    JPEG_QUALITY,
                    it
                )
            }
            if (scaled !== picture) scaled.recycle()
            picture.recycle()
            return name
        } finally {
            temp.delete()
        }
    }

    /** The picture, no bigger than [maxSidePx] on its longest side, or null when it is gone. */
    fun decode(context: Context, name: String, maxSidePx: Int): Bitmap? {
        val file = file(context, name) ?: return null
        if (!file.exists()) return null
        return decodeSampled(file, maxSidePx)
    }

    /** Deletes the pictures no setting uses anymore. */
    fun deleteUnused(context: Context, inUse: Set<String>) {
        directory(context).listFiles()?.forEach { file ->
            if (file.name !in inUse) file.delete()
        }
    }

    private fun directory(context: Context) = File(context.filesDir, DIRECTORY)

    // Names come from settings, so refuse anything that could point outside the folder.
    private fun file(context: Context, name: String): File? {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.startsWith(".")) return null
        return File(directory(context), name)
    }

    private fun decodeSampled(file: File, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSidePx) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun decodeUpright(file: File, maxSidePx: Int): Bitmap? {
        val bitmap = decodeSampled(file, maxSidePx) ?: return null
        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val upright = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height,
            Matrix().apply { postRotate(degrees) }, true
        )
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    private fun scaleDown(bitmap: Bitmap, maxSidePx: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSidePx) return bitmap
        val scale = maxSidePx.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            true
        )
    }
}
