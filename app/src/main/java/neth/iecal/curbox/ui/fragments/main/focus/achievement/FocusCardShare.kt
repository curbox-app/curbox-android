package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.fragment.app.Fragment
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import java.io.File

/** Opens the share sheet for a finished card, used by focus cards and story cards. */
object FocusCardShare {

    fun send(fragment: Fragment, file: File, isVideo: Boolean, focusMs: Long) {
        val context = fragment.requireContext()
        send(
            fragment, file, isVideo,
            title = context.getString(R.string.focus_card_share_title),
            text = context.getString(R.string.focus_card_share_text, durationText(context, focusMs))
        )
    }

    fun send(fragment: Fragment, file: File, isVideo: Boolean, title: String, text: String) {
        val context = fragment.requireContext()
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (isVideo) "video/mp4" else "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, text)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        fragment.startActivity(Intent.createChooser(intent, title))
    }

    private fun durationText(context: Context, focusMs: Long): String {
        val totalMinutes = (focusMs / 60_000L).toInt()
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours == 0 -> context.getString(R.string.focus_duration_minutes_short, minutes)
            minutes == 0 -> context.getString(R.string.focus_duration_hours_short, hours)
            else -> context.getString(R.string.focus_duration_hours_minutes_short, hours, minutes)
        }
    }
}
