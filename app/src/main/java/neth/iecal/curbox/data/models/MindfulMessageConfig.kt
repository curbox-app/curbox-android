package neth.iecal.curbox.data.models

data class MindfulMessageConfig(
    val isActive: Boolean = false,
    val selectedApps: List<String> = emptyList(),
    val messages: String =
        "Is this really important? \n App Usage: {app_usage_today} \n Screen Time: {screentime_today} \n Session: {live_session_duration}",
    val textSize: Float = 14f,
    val textColor: Int = 0xFFFFFF,
    val textOpacity: Int = 100,
    val bgColor: Int = 0x000000,
    val bgOpacity: Int = 37,
    val positionX: Float = 0.5f,
    val positionY: Float = 0.05f,
    /** File names kept by MindfulPictures on this phone. One shows at random each time. */
    val pictures: List<String> = emptyList(),
    /** The largest width or height of the picture, in dp. */
    val pictureSize: Int = 140,
    val pictureOpacity: Int = 100
)
