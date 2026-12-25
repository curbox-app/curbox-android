package neth.iecal.curbox.utils

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.KeywordBlocker
import kotlin.coroutines.resume

/**
 * The groups the user has unlocked for a while, by group ID, with the time each unlock ends.
 * The blockers keep these in the service process, so they are asked with a broadcast. A group's
 * apps and its websites are unlocked apart from each other.
 */
object ActiveUnlocks {
    const val EXTRA_GROUP_IDS = "group_ids"
    private const val TIMEOUT_MS = 2_000L

    suspend fun ofApps(context: Context): Map<String, Long> =
        ask(context, Intent(AppBlocker.INTENT_ACTION_REPORT_UNLOCKS))

    suspend fun ofWebsites(context: Context): Map<String, Long> =
        ask(context, Intent(KeywordBlocker.INTENT_ACTION_REPORT_UNLOCKS))

    /** Blocks the groups' apps again before their time is up. Returns once it is done. */
    suspend fun endForApps(context: Context, groupIds: List<String>) {
        ask(context, Intent(AppBlocker.INTENT_ACTION_END_UNLOCK).withGroups(groupIds))
    }

    /** Blocks the groups' websites again before their time is up. Returns once it is done. */
    suspend fun endForWebsites(context: Context, groupIds: List<String>) {
        ask(context, Intent(KeywordBlocker.INTENT_ACTION_END_UNLOCK).withGroups(groupIds))
    }

    private fun Intent.withGroups(groupIds: List<String>) =
        putExtra(EXTRA_GROUP_IDS, groupIds.toTypedArray())

    /** Empty when the service is not running, since nothing answers then. */
    private suspend fun ask(context: Context, intent: Intent): Map<String, Long> =
        withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val answer = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        val unlocks: Bundle? = getResultExtras(false)
                        continuation.resume(unlocks?.keySet().orEmpty().associateWith { unlocks!!.getLong(it) })
                    }
                }
                context.sendOrderedBroadcast(
                    intent.setPackage(context.packageName), null, answer, null, Activity.RESULT_OK, null, null
                )
            }
        }.orEmpty()

    /** For the blockers: packs the unlocks in [endTimes] that are still running as an answer. */
    fun toAnswer(endTimes: Map<String, Long>): Bundle = Bundle().apply {
        val now = System.currentTimeMillis()
        endTimes.forEach { (groupId, end) -> if (end > now) putLong(groupId, end) }
    }
}
