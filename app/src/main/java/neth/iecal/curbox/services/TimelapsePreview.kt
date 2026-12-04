package neth.iecal.curbox.services

import android.graphics.SurfaceTexture
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Connects the focus screen to the timelapse camera. Both run in the main process,
 * so the recorder shows its own camera on the screen instead of a second camera fighting it.
 */
object TimelapsePreview {

    /** Set by the focus screen while it is visible. The recorder draws the camera into it. */
    val texture = MutableStateFlow<SurfaceTexture?>(null)

    /** Set by the recorder while the camera is drawing into [texture]. */
    val spec = MutableStateFlow<Spec?>(null)

    /** The camera buffer size and how the sensor is turned, needed to fit the picture to the screen. */
    data class Spec(val width: Int, val height: Int, val sensorOrientation: Int)
}
