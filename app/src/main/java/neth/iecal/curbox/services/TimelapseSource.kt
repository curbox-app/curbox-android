package neth.iecal.curbox.services

import java.io.File

/** Something the focus timelapse takes its pictures from: a camera or the screen. */
interface TimelapseSource {

    /** Takes one picture and writes it to the file [target] names for its upright rotation. */
    suspend fun capture(target: (rotation: Int) -> File)

    /** Frees what it can between pictures that are far apart. */
    suspend fun closeIfIdle() {}

    suspend fun release()

    /** False while a picture would show nothing useful, such as when the screen is off. */
    fun canCaptureNow(): Boolean = true

    /** True once no more pictures can be taken, such as after the user stops screen recording. */
    val hasEnded: Boolean get() = false
}
