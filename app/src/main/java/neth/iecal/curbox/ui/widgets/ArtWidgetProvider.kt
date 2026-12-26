package neth.iecal.curbox.ui.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import neth.iecal.curbox.ui.views.dots.DotArtStill
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One of the pictures from behind the usage stats, held still, with today's screen time in front if the user wants it. */
class ArtWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        redraw(context, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        redraw(context, intArrayOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        ArtWidgetConfig.forget(context, appWidgetIds)
    }

    private fun redraw(context: Context, widgetIds: IntArray) {
        val pending = goAsync()
        scope.launch {
            try {
                update(context.applicationContext, widgetIds)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ArtWidgetProvider"
        private const val DEFAULT_SIZE_DP = 170
        private const val PADDING_DP = 12

        /** From the top of the screen time to the bottom of the widget. */
        private const val TEXT_ZONE_DP = 64

        /** The most pixels in all layers together, which stays well under what a widget may send. */
        private const val MAX_PIXELS = 1_280_000

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Draws these widgets again, without waiting for it. */
        fun refresh(context: Context, widgetIds: IntArray) {
            val appContext = context.applicationContext
            scope.launch { update(appContext, widgetIds) }
        }

        private suspend fun update(context: Context, widgetIds: IntArray) {
            val manager = AppWidgetManager.getInstance(context)
            val screenTime = try {
                WidgetUsage.todayTotal(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not read today's usage", e)
                ""
            }
            val density = context.resources.displayMetrics.density
            for (widgetId in widgetIds) {
                try {
                    val options = manager.getAppWidgetOptions(widgetId)
                    // The size in portrait, where the widget is narrow and tall.
                    val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: DEFAULT_SIZE_DP
                    val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: DEFAULT_SIZE_DP
                    val config = ArtWidgetConfig.load(context, widgetId)
                    val views = views(context, config, (widthDp * density).roundToInt(), (heightDp * density).roundToInt(), screenTime)
                    views.setOnClickPendingIntent(R.id.widget_art_root, openUsage(context, widgetId))
                    manager.updateAppWidget(widgetId, views)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Could not draw widget $widgetId", e)
                } catch (e: OutOfMemoryError) {
                    Log.w(TAG, "Not enough memory for widget $widgetId", e)
                }
            }
        }

        /** The widget for [config] at [width] by [height] pixels. Too slow for the main thread. */
        internal fun views(context: Context, config: ArtWidgetConfig, width: Int, height: Int, screenTime: String): RemoteViews {
            val density = context.resources.displayMetrics.density
            // A big widget gets a smaller picture that the widget stretches to fit.
            val layers = if (config.art.isShaded) 4 else 2
            val shrink = min(1f, sqrt(MAX_PIXELS / layers / (width.toFloat() * height)))
            val w = (width * shrink).roundToInt().coerceAtLeast(1)
            val h = (height * shrink).roundToInt().coerceAtLeast(1)
            val textTop = if (config.showScreenTime) h - TEXT_ZONE_DP * density * shrink else null
            val still = DotArtStill.draw(context, config.art, w, h, PADDING_DP * density * shrink, textTop)
            return RemoteViews(context.packageName, R.layout.widget_art).apply {
                setImageViewBitmap(R.id.widget_art_ink, still.ink)
                setImageViewBitmap(R.id.widget_art_accent, still.accent)
                val night = still.night ?: still
                setImageViewBitmap(R.id.widget_art_night_ink, night.ink)
                setImageViewBitmap(R.id.widget_art_night_accent, night.accent)
                setViewVisibility(R.id.widget_art_text, if (config.showScreenTime) View.VISIBLE else View.GONE)
                setTextViewText(R.id.widget_art_screentime, screenTime)
            }
        }

        private fun openUsage(context: Context, widgetId: Int): PendingIntent {
            val intent = Intent(context, FragmentActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                putExtra("fragment", AllAppsUsageFragment.FRAGMENT_ID)
            }
            return PendingIntent.getActivity(
                context,
                widgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
