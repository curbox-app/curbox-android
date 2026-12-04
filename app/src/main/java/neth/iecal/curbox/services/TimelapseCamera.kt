package neth.iecal.curbox.services

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * Takes single small photos for the focus timelapse with Camera2.
 * Nothing is kept in memory between photos: each JPEG goes straight from the camera buffer to disk.
 * Callers close the camera between photos when they are far apart, so it is off most of the time,
 * unless the focus screen is showing the camera through [setPreview].
 */
class TimelapseCamera(context: Context, private var useFront: Boolean) {

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("TimelapseCamera").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Mutex()

    private var cameraId: String? = null
    private var sensorOrientation = 90
    private var facingFront = false
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var stillReader: ImageReader? = null
    private var exposureReader: ImageReader? = null
    private var previewTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var exposureReady = CompletableDeferred<Unit>()

    @Volatile
    private var deviceOrientation = 0
    private val orientationListener = object : OrientationEventListener(context.applicationContext) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation != ORIENTATION_UNKNOWN) deviceOrientation = (orientation + 45) / 90 * 90 % 360
        }
    }

    /** Takes one photo and writes it to the file [target] names for its upright rotation. */
    suspend fun capture(target: (rotation: Int) -> File) = lock.withLock {
        try {
            if (device == null) open()
            // A freshly opened camera needs a few frames to set its exposure, or the photo comes out dark.
            withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) { exposureReady.await() }
            val file = target(rotation())
            val image = takeStill()
            try {
                FileOutputStream(file).use { it.channel.write(image.planes[0].buffer) }
            } catch (e: Exception) {
                file.delete()
                throw e
            } finally {
                image.close()
            }
        } catch (e: Exception) {
            closeLocked()
            throw e
        }
    }

    /** Shows the camera in [texture], or stops showing it when null. The camera stays open while shown. */
    suspend fun setPreview(texture: SurfaceTexture?) = lock.withLock {
        if (texture === previewTexture) return@withLock
        previewTexture = texture
        closeLocked()
        if (texture == null) return@withLock
        try {
            open()
        } catch (e: Exception) {
            closeLocked()
            throw e
        }
    }

    /** Switches between the front and back camera, reopening it if it was on. */
    suspend fun setFacing(front: Boolean) = lock.withLock {
        if (front == useFront) return@withLock
        useFront = front
        cameraId = null
        val wasOpen = device != null
        closeLocked()
        if (wasOpen) open()
    }

    /** Turns the camera off between photos, unless the focus screen is showing it. */
    suspend fun closeIfIdle() = lock.withLock {
        if (previewTexture == null) closeLocked()
    }

    suspend fun release() {
        lock.withLock {
            previewTexture = null
            closeLocked()
        }
        thread.quitSafely()
    }

    private fun closeLocked() {
        orientationListener.disable()
        if (previewSurface != null) TimelapsePreview.spec.value = null
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        stillReader?.close()
        stillReader = null
        exposureReader?.close()
        exposureReader = null
        previewSurface?.release()
        previewSurface = null
    }

    private suspend fun open() {
        val id = cameraId ?: pickCamera().also { cameraId = it }
        val characteristics = manager.getCameraCharacteristics(id)
        sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        facingFront = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: error("Camera has no output sizes")
        val stillSize = pickSize(map.getOutputSizes(ImageFormat.JPEG), STILL_LONG_EDGE)
        val still = ImageReader.newInstance(stillSize.width, stillSize.height, ImageFormat.JPEG, 1)
        stillReader = still

        // Repeating frames drive auto exposure. They go to the screen when it shows the camera,
        // and otherwise to a tiny reader that drops each one as soon as it arrives.
        val texture = previewTexture
        val repeatingSurface: Surface
        var previewSize: Size? = null
        if (texture != null) {
            val size = pickSize(map.getOutputSizes(SurfaceTexture::class.java), SCREEN_LONG_EDGE)
            texture.setDefaultBufferSize(size.width, size.height)
            repeatingSurface = Surface(texture).also { previewSurface = it }
            previewSize = size
        } else {
            val size = pickSize(map.getOutputSizes(ImageFormat.YUV_420_888), EXPOSURE_LONG_EDGE)
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, handler)
            exposureReader = reader
            repeatingSurface = reader.surface
        }
        orientationListener.enable()

        val camera = openDevice(id)
        device = camera
        val captureSession = createSession(camera, listOf(repeatingSurface, still.surface))
        session = captureSession

        val ready = CompletableDeferred<Unit>()
        exposureReady = ready
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(repeatingSurface)
            // The screen needs smooth motion. Without it, a slow rate saves power and helps in dim rooms.
            if (texture == null) slowestFpsRange(characteristics)?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }.build()
        var frames = 0
        captureSession.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                frames++
                val state = result.get(CaptureResult.CONTROL_AE_STATE)
                val settled = state == null ||
                    state == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                    state == CaptureResult.CONTROL_AE_STATE_LOCKED
                if (settled && frames >= MIN_PREVIEW_FRAMES) ready.complete(Unit)
            }
        }, handler)
        if (previewSize != null) {
            TimelapsePreview.spec.value = TimelapsePreview.Spec(previewSize.width, previewSize.height, sensorOrientation)
        }
    }

    private fun pickCamera(): String {
        val wanted = if (useFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val ids = manager.cameraIdList
        return ids.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted }
            ?: ids.firstOrNull() ?: error("No camera")
    }

    /** The smallest size with a long edge of at least [longEdge], preferring the 16:9 shape of a story. */
    private fun pickSize(sizes: Array<Size>?, longEdge: Int): Size {
        val all = sizes.orEmpty().toList()
        val bigEnough = all.filter { maxOf(it.width, it.height) >= longEdge }
        val wide = bigEnough.filter {
            abs(maxOf(it.width, it.height).toFloat() / minOf(it.width, it.height) - 16f / 9f) < 0.05f
        }
        return wide.ifEmpty { bigEnough }.minByOrNull { it.width * it.height }
            ?: all.maxByOrNull { it.width * it.height }
            ?: error("Camera has no sizes")
    }

    private fun slowestFpsRange(characteristics: CameraCharacteristics): Range<Int>? =
        characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.minWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })

    private fun rotation(): Int {
        val turn = if (facingFront) -deviceOrientation else deviceOrientation
        return (sensorOrientation + turn + 360) % 360
    }

    @SuppressLint("MissingPermission")
    private suspend fun openDevice(id: String): CameraDevice = suspendCancellableCoroutine { cont ->
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (cont.isActive) cont.resume(camera) else camera.close()
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                if (cont.isActive) cont.resumeWithException(IllegalStateException("Camera disconnected"))
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                if (cont.isActive) cont.resumeWithException(IllegalStateException("Camera error $error"))
            }
        }, handler)
    }

    @Suppress("DEPRECATION")
    private suspend fun createSession(camera: CameraDevice, surfaces: List<Surface>): CameraCaptureSession =
        suspendCancellableCoroutine { cont ->
            camera.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cont.isActive) cont.resume(session) else session.close()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("Camera session failed"))
                }
            }, handler)
        }

    private suspend fun takeStill(): Image {
        val camera = device ?: error("Camera closed")
        val captureSession = session ?: error("Camera closed")
        val reader = stillReader ?: error("Camera closed")
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            set(CaptureRequest.JPEG_QUALITY, JPEG_QUALITY)
            // Pixels stay as the sensor sees them. The rotation is stored in the file name instead.
            set(CaptureRequest.JPEG_ORIENTATION, 0)
        }.build()
        return withTimeout(CAPTURE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                reader.setOnImageAvailableListener({ r ->
                    val image = runCatching { r.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    if (cont.isActive) cont.resume(image) { image.close() } else image.close()
                }, handler)
                captureSession.capture(request, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                        if (cont.isActive) cont.resumeWithException(IllegalStateException("Capture failed ${failure.reason}"))
                    }
                }, handler)
            }
        }
    }

    private companion object {
        // About 960 by 540. Sharp enough for a story video at around 40 KB per photo.
        const val STILL_LONG_EDGE = 960
        const val EXPOSURE_LONG_EDGE = 320
        const val SCREEN_LONG_EDGE = 1280
        const val JPEG_QUALITY: Byte = 75
        const val MIN_PREVIEW_FRAMES = 3
        const val EXPOSURE_TIMEOUT_MS = 2_500L
        const val CAPTURE_TIMEOUT_MS = 5_000L
    }
}
