package neth.iecal.curbox.ui.fragments.main.reducers.advanced

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R

/**
 * Sends someone who needs an escape key to the request form on the Curbox website. Requests sent by
 * email get no answer. Commitment Lock has the same flow, so change both together.
 */
object EscapeKeyRequest {
    private const val FORM = "https://curbox.app/getescapekey/"

    fun ask(context: Context, code: String) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.escape_key_request_title)
            .setMessage(R.string.escape_key_request_message)
            .setNegativeButton(R.string.escape_key_no_reply_back, null)
            .setPositiveButton(R.string.escape_key_open_website) { _, _ -> openForm(context, code) }
            .show()
    }

    /** The form asks for the code, so it goes on the clipboard first. */
    private fun openForm(context: Context, code: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(code, code))
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FORM)))
        } catch (_: ActivityNotFoundException) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.escape_key_no_browser_title)
                .setMessage(context.getString(R.string.escape_key_no_browser_message, FORM))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }
}
