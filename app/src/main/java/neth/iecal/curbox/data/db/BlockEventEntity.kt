package neth.iecal.curbox.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One time Curbox stopped the user, shown on the blocked attempts screen. */
@Entity(tableName = "block_events", indices = [Index("timestamp")])
data class BlockEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val timestamp: Long,
    /** The app that was stopped. For a website, the browser it was opened in. */
    val packageName: String,
    /** One of the SOURCE_ constants. */
    val source: String,
    /** The app group's name or the website, as they were at the time. Empty when there is none. */
    val detail: String
) {
    companion object {
        const val SOURCE_APP_GROUP = "app_group"
        const val SOURCE_FOCUS = "focus"
        const val SOURCE_WEBSITE = "website"
        const val SOURCE_SHORT_VIDEO = "short_video"
    }
}
