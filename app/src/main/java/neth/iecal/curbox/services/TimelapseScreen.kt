package neth.iecal.curbox.services

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream

/**
 * Takes small pictures of the screen for the focus timelapse, using the screen recording the user allowed.
 * Android only lets one display be made from each recording, so it stays open until [release],
 * and only changes size when the phone turns.
 */
class TimelapseScreen(context: Context, private val projection: MediaProjection) : TimelapseSource {

    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val thread = HandlerThread("TimelapseScreen").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Mutex()

    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var bitmap: Bitmap? = null

    // The newest frame the screen drew. The screen only draws when something changes,
    // so the last frame is kept to still have a picture of a screen that sits still.
    private val frameLock = Any()
    private var latest: Image? = null

    @Volatile
    override var hasEnded = false
        private set

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            hasEnded = true
        }
    }

    init {
        // Android needs this before a display is made from the recording.
        projection.registerCallback(callback, handler)
    }

    // A locked or dark screen has nothing of the user's work on it.
    override fun canCaptureNow() = power.isInteractive && !keyguard.isKeyguardLocked

    override suspend fun capture(target: (rotation: Int) -> File): Unit = lock.withLock {
        if (hasEnded) error("Screen recording stopped")
        val (width, height, dpi) = outputSize()
        val current = reader
        if (current == null || current.width != width || current.height != height) {
            showOn(width, height, dpi)
        }
        val frame = withTimeout(FRAME_TIMEOUT_MS) { awaitFrame(width, height) }
        val file = target(turnToStandUp(width, height))
        try {
            FileOutputStream(file).use { frame.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally {
            if (frame !== bitmap) frame.recycle()
        }
    }

    override suspend fun release() {
        lock.withLock {
            runCatching { display?.release() }
            display = null
            dropFrames()
            reader?.close()
            reader = null
            bitmap?.recycle()
            bitmap = null
            projection.unregisterCallback(callback)
            runCatching { projection.stop() }
        }
        thread.quitSafely()
    }

    private fun showOn(width: Int, height: Int, dpi: Int) {
        val newReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
        newReader.setOnImageAvailableListener({ r ->
            synchronized(frameLock) {
                // Closed first, so the reader always has room for the next frame.
                latest?.close()
                latest = runCatching { r.acquireLatestImage() }.getOrNull()
            }
        }, handler)
        val existing = display
        if (existing == null) {
            display = projection.createVirtualDisplay(
                "CurboxTimelapse", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                newReader.surface, null, handler
            )
        } else {
            existing.resize(width, height, dpi)
            existing.surface = newReader.surface
        }
        dropFrames()
        reader?.close()
        reader = newReader
    }

    private fun dropFrames() = synchronized(frameLock) {
        latest?.close()
        latest = null
    }

    /** Waits for a frame of this size and copies it, as frames can be closed at any time once the lock is let go. */
    private suspend fun awaitFrame(width: Int, height: Int): Bitmap {
        while (true) {
            synchronized(frameLock) {
                val image = latest
                if (image != null && image.width == width && image.height == height) return copy(image)
            }
            delay(FRAME_POLL_MS)
        }
    }

    private fun copy(image: Image): Bitmap {
        val plane = image.planes[0]
        // Rows can be wider than the picture, so the copy is made as wide as a row and cut down after.
        val rowWidth = plane.rowStride / plane.pixelStride
        val padded = bitmap?.takeIf { it.width == rowWidth && it.height == image.height }
            ?: Bitmap.createBitmap(rowWidth, image.height, Bitmap.Config.ARGB_8888).also {
                bitmap?.recycle()
                bitmap = it
            }
        plane.buffer.rewind()
        padded.copyPixelsFromBuffer(plane.buffer)
        return if (rowWidth == image.width) padded else Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
    }

    /**
     * The cards are tall, so a wide frame, like a full screen video, would be cropped to its middle.
     * Instead it is turned on its side the way the phone was held, so it stays whole and the viewer can tilt to watch.
     */
    private fun turnToStandUp(width: Int, height: Int): Int {
        if (width <= height) return 0
        val rotation = displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation
        return if (rotation == Surface.ROTATION_270) 270 else 90
    }

    /** The screen's shape, shrunk so its long edge matches the camera photos. */
    @Suppress("DEPRECATION")
    private fun outputSize(): Triple<Int, Int, Int> {
        val metrics = DisplayMetrics()
        displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        val scale = LONG_EDGE.toFloat() / maxOf(metrics.widthPixels, metrics.heightPixels)
        // Even sizes keep every phone's image buffers happy.
        val width = (metrics.widthPixels * scale).toInt() / 2 * 2
        val height = (metrics.heightPixels * scale).toInt() / 2 * 2
        return Triple(width, height, (metrics.densityDpi * scale).toInt().coerceAtLeast(1))
    }

    private companion object {
        // Matches the camera photos, around 40 KB each.
        const val LONG_EDGE = 960
        const val JPEG_QUALITY = 75
        const val MAX_IMAGES = 3
        const val FRAME_POLL_MS = 50L
        const val FRAME_TIMEOUT_MS = 3_000L
    }
}
