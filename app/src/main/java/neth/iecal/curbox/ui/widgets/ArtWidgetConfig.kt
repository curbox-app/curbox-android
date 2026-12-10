package neth.iecal.curbox.ui.widgets

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.first
import neth.iecal.curbox.ui.views.dots.DotArt
import neth.iecal.curbox.utils.DataStoreManager

/** What one art widget shows. */
internal data class ArtWidgetConfig(val art: DotArt, val showScreenTime: Boolean) {

    companion object {
        private const val PREFS = "art_widgets"

        /** Until the user picks a picture, the widget shows the one behind the usage stats. */
        suspend fun load(context: Context, widgetId: Int): ArtWidgetConfig {
            val prefs = prefs(context)
            val art = prefs.getString(artKey(widgetId), null)?.let(DotArt::find)
                ?: DotArt.find(DataStoreManager(context).settings.first().usageBackgroundArt)
                ?: DotArt.SATURN
            return ArtWidgetConfig(art, prefs.getBoolean(screenTimeKey(widgetId), true))
        }

        fun save(context: Context, widgetId: Int, config: ArtWidgetConfig) {
            prefs(context).edit {
                putString(artKey(widgetId), config.art.id)
                putBoolean(screenTimeKey(widgetId), config.showScreenTime)
            }
        }

        fun forget(context: Context, widgetIds: IntArray) {
            prefs(context).edit {
                widgetIds.forEach {
                    remove(artKey(it))
                    remove(screenTimeKey(it))
                }
            }
        }

        private fun artKey(widgetId: Int) = "art_$widgetId"
        private fun screenTimeKey(widgetId: Int) = "screen_time_$widgetId"
        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
