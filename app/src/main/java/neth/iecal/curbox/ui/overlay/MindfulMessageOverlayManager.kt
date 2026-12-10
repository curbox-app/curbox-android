package neth.iecal.curbox.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlinx.coroutines.*
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.anti_stimulants.MindfulMessageVariableValues
import neth.iecal.curbox.anti_stimulants.MindfulMessageVariables
import neth.iecal.curbox.blockers.ReelsLeft
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.MindfulMessageConfig
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.UsageStatsHelper

class MindfulMessageOverlayManager(
    private val context: Context,
    private val remainingUsageMillis: (String) -> Long?,
    private val reelsLeft: (String) -> ReelsLeft?
) {

    private var overlayView: View? = null
    var isOverlayVisible = false
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var updateJob: Job? = null

    private var sessionStartTime = 0L
    private var textView: TextView? = null

    private val usageHelper = UsageStatsHelper(context)
    private val database = AppDatabase.getInstance(context.applicationContext)

    @SuppressLint("InflateParams")
    fun startDisplaying(
        pkgName: String,
        config: MindfulMessageConfig,
        appGroups: List<AppGroup>
    ) {
        if (!isOverlayVisible || overlayView == null) {
            setupView(config)
            startTicker(pkgName, config, appGroups)
        }
    }

    private fun setupView(config: MindfulMessageConfig) {
        sessionStartTime = System.currentTimeMillis()
        overlayView = LayoutInflater.from(context).inflate(R.layout.mindfulmsg_overlay, null)
        textView = overlayView?.findViewById<TextView>(R.id.mindful_txt)

        val r = (config.bgColor shr 16) and 0xFF
        val g = (config.bgColor shr 8) and 0xFF
        val b = config.bgColor and 0xFF
        val alpha = (config.bgOpacity * 255 / 100)

        textView?.apply {
            textSize = config.textSize
            setTextColor(Color.argb(
                config.textOpacity * 255 / 100,
                (config.textColor shr 16) and 0xFF,
                (config.textColor shr 8) and 0xFF,
                config.textColor and 0xFF
            ))
            setBackgroundColor(Color.argb(alpha, r, g, b))
            setPadding(32, 32, 32, 32)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        positionOverlay(params, config, 0, 0)
        layoutParams = params

        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager?.addView(overlayView, params)
        isOverlayVisible = true

        // Kept for the overlay's lifetime: a rotation or a longer message relays it out,
        // and the saved position is relative to the current screen size.
        val view = overlayView
        view?.viewTreeObserver?.addOnGlobalLayoutListener {
            if (overlayView !== view) return@addOnGlobalLayoutListener
            if (positionOverlay(params, config, view.width, view.height)) {
                try {
                    windowManager?.updateViewLayout(view, params)
                } catch (_: Exception) {}
            }
        }
    }

    /** Centers the overlay on the saved point. Returns true when the position changed. */
    private fun positionOverlay(
        params: WindowManager.LayoutParams,
        config: MindfulMessageConfig,
        viewWidth: Int,
        viewHeight: Int
    ): Boolean {
        val dm = context.resources.displayMetrics
        val screenWidth = dm.widthPixels
        val screenHeight = dm.heightPixels
        val x = ((screenWidth * config.positionX) - viewWidth / 2f)
            .toInt().coerceIn(0, (screenWidth - viewWidth).coerceAtLeast(0))
        val y = ((screenHeight * config.positionY) - viewHeight / 2f)
            .toInt().coerceIn(0, (screenHeight - viewHeight).coerceAtLeast(0))
        if (params.x == x && params.y == y) return false
        params.x = x
        params.y = y
        return true
    }

    private fun startTicker(
        pkgName: String,
        config: MindfulMessageConfig,
        appGroups: List<AppGroup>
    ) {
        updateJob?.cancel()
        val appName = runCatching {
            val appInfo = context.packageManager.getApplicationInfo(pkgName, 0)
            context.packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(pkgName)
        val noUsageLimitText = context.getString(R.string.mindful_no_usage_limit)
        updateJob = scope.launch {
            try {
                while (isActive) {
                    val formatted = withContext(Dispatchers.IO) {
                        val todayStats =
                            if (MindfulMessageVariables.needsTodayUsage(config.messages)) {
                                usageHelper.getForegroundStatsByRelativeDay(0)
                            } else {
                                emptyList()
                            }
                        val yesterdayStats =
                            if (MindfulMessageVariables.needsYesterdayUsage(config.messages)) {
                                usageHelper.getForegroundStatsByRelativeDay(1)
                            } else {
                                emptyList()
                            }
                        val reelCount = if (MindfulMessageVariables.needsReelCount(config.messages)) {
                            database.reelStatsDao().getCount(TimeTools.getCurrentDate()) ?: 0
                        } else {
                            0
                        }
                        val remainingUsage =
                            if (MindfulMessageVariables.needsRemainingUsage(config.messages)) {
                                remainingUsageMillis(pkgName)
                            } else {
                                null
                            }
                        val reelsLeftText =
                            if (MindfulMessageVariables.needsReelsLeft(config.messages)) {
                                formatReelsLeft(reelsLeft(pkgName), noUsageLimitText)
                            } else {
                                ""
                            }
                        val todayByPackage =
                            todayStats.associate { it.packageName to it.totalTime }
                        val yesterdayByPackage =
                            yesterdayStats.associate { it.packageName to it.totalTime }
                        val appStat = todayStats.find { it.packageName == pkgName }

                        MindfulMessageVariables.format(
                            template = config.messages,
                            values = MindfulMessageVariableValues(
                                appName = appName,
                                appUsageTodayMs = appStat?.totalTime ?: 0L,
                                appUsageYesterdayMs = yesterdayByPackage[pkgName] ?: 0L,
                                appOpensToday = appStat?.sessions ?: 0,
                                screenTimeTodayMs = todayStats.sumOf { it.totalTime },
                                screenTimeYesterdayMs = yesterdayStats.sumOf { it.totalTime },
                                liveSessionMs = System.currentTimeMillis() - sessionStartTime,
                                reelCount = reelCount,
                                remainingUsageMs = remainingUsage,
                                noUsageLimitText = noUsageLimitText,
                                reelsLeftText = reelsLeftText,
                                todayUsageByPackage = todayByPackage,
                                yesterdayUsageByPackage = yesterdayByPackage
                            ),
                            mindfulApps = config.selectedApps,
                            appGroups = appGroups
                        )
                    }

                    textView?.text = formatted

                    delay(1000)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
            }
        }
    }

    private fun formatReelsLeft(left: ReelsLeft?, noLimitText: String): String {
        val time = left?.timeMs?.let(MindfulMessageVariables::formatRemaining)
        val videos = left?.count?.let {
            context.resources.getQuantityString(R.plurals.mindful_videos_left, it, it)
        }
        return when {
            time != null && videos != null ->
                context.getString(R.string.mindful_time_or_videos_left, time, videos)
            else -> time ?: videos ?: noLimitText
        }
    }

    fun removeOverlay() {
        updateJob?.cancel()
        if (overlayView != null && windowManager != null) {
            try {
                windowManager?.removeView(overlayView)
            } catch (_: Exception) {}
            overlayView = null
            isOverlayVisible = false
        }
    }
}
