package neth.iecal.curbox.utils

import android.app.usage.UsageEvents
import android.content.Context
import android.os.Build
import java.lang.reflect.Method

/**
 * Follows activities through system usage events the way Digital Wellbeing does: each activity
 * counts from when it resumes until it stops. Pauses, the screen turning off, and other apps
 * resuming are ignored, because a swipe home that is let go resumes the launcher without pausing
 * the app, and an app that opens a new screen stops its old one while the user is still in it.
 * The stop event covers the screen turning off.
 *
 * An app's time is the overlap free union of its spans, so callers merge spans per package.
 */
class ActivityTimeline(private val ignoredPackages: Set<String>) {

    /** One open or finished activity, with the app its time belongs to. */
    class Span(val packageName: String, val start: Long)

    // Open activities by their key from activityKey().
    private val open = HashMap<Any, Span>()

    val openSpans: Collection<Span> get() = open.values

    /**
     * Feeds one event. Calls [onClosed] with the counted end of every span the event finishes.
     * Returns the span when the event opened a new one.
     */
    fun process(event: UsageEvents.Event, onClosed: (Span, Long) -> Unit): Span? {
        val packageName = event.packageName ?: return null
        val timestamp = event.timeStamp
        when (event.eventType) {
            ACTIVITY_RESUMED -> {
                val owner = taskRootPackage(event) ?: packageName
                if (owner in ignoredPackages) return null
                val key = activityKey(event, packageName)
                if (key in open) return null
                return Span(owner, timestamp).also { open[key] = it }
            }
            ACTIVITY_STOPPED -> {
                val span = open.remove(activityKey(event, packageName)) ?: return null
                onClosed(span, countedEnd(span, timestamp, lost = false))
            }
            DEVICE_SHUTDOWN -> closeAll(timestamp, lost = true, onClosed)
        }
        return null
    }

    /** Ends every open span at [at]. */
    fun closeAll(at: Long, lost: Boolean = false, onClosed: (Span, Long) -> Unit) {
        val spans = open.values.toList()
        open.clear()
        for (span in spans) onClosed(span, countedEnd(span, at, lost))
    }

    private fun countedEnd(span: Span, at: Long, lost: Boolean): Long =
        if (lost || at - span.start > MAX_OPEN_MS) minOf(at, span.start + LOST_ACTIVITY_MS) else at

    companion object {
        // Same values as UsageEvents.Event constants, several of which need API 28 or 29.
        private const val ACTIVITY_RESUMED = 1
        private const val ACTIVITY_STOPPED = 23
        private const val DEVICE_SHUTDOWN = 26

        // Digital Wellbeing counts a new launch only when a visit starts after this gap.
        const val SAME_VISIT_GAP_MS = 250L

        // Digital Wellbeing's guess for an activity it lost track of: one left open for hours,
        // or one still open when the phone shut down, counts only this long.
        private const val LOST_ACTIVITY_MS = 30_000L
        const val MAX_OPEN_MS = 3 * 60 * 60 * 1000L

        private val IGNORED_PACKAGES = setOf("com.android.systemui")

        /** Curbox itself, the system UI, and the home screen, which Digital Wellbeing also skips. */
        fun ignoredPackages(context: Context): Set<String> =
            IGNORED_PACKAGES + context.packageName +
                listOfNotNull(getDefaultLauncherPackageName(context.packageManager))

        // Hidden from the SDK but not blocked for apps as of Android 14. Digital Wellbeing uses
        // the instance ID to tell two copies of one screen apart, and the task root to give a
        // custom tab or an installed web app's time to the app that opened it instead of to the
        // browser. Both are null when an Android version blocks them, and spans fall back to
        // package and class.
        private val getInstanceId: Method? by lazy { hiddenEventMethod("getInstanceId") }
        private val getTaskRootPackageName: Method? by lazy { hiddenEventMethod("getTaskRootPackageName") }

        private fun hiddenEventMethod(name: String): Method? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            return try {
                UsageEvents.Event::class.java.getMethod(name)
            } catch (e: Exception) {
                null
            }
        }

        private fun Method.callOn(event: UsageEvents.Event): Any? =
            try {
                invoke(event)
            } catch (e: Exception) {
                null
            }

        private fun taskRootPackage(event: UsageEvents.Event): String? =
            getTaskRootPackageName?.callOn(event) as? String

        private fun activityKey(event: UsageEvents.Event, packageName: String): Any {
            val instanceId = getInstanceId?.callOn(event) as? Int
            return if (instanceId != null && instanceId != 0) instanceId else packageName to event.className
        }
    }
}
