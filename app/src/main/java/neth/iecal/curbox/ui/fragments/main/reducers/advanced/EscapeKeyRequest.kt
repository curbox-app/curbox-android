package neth.iecal.curbox.ui.fragments.main.reducers.advanced

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.WindowManager
import android.widget.RadioButton
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogEscapeKeyReasonBinding

/** Asks why someone needs an escape key, then opens an email to the Curbox developer with it filled in. */
object EscapeKeyRequest {
    private const val EMAIL = "questphone@proton.me"
    private const val GMAIL = "com.google.android.gm"

    fun ask(context: Context, code: String) {
        val binding = DialogEscapeKeyReasonBinding.inflate(LayoutInflater.from(context))
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.escape_key_reason_title)
            .setView(binding.root)
            .setNegativeButton(R.string.anti_uninstall_cancel, null)
            .setPositiveButton(R.string.escape_key_reason_next, null)
            .show()
        val nextButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        nextButton.isEnabled = false
        // Keeps the buttons above the keyboard while typing.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        binding.groupEscapeReason.setOnCheckedChangeListener { _, checkedId ->
            nextButton.isEnabled = true
            binding.layoutEscapeDetails.hint = context.getString(question(checkedId))
        }
        binding.inputEscapeDetails.doAfterTextChanged { binding.layoutEscapeDetails.isErrorEnabled = false }
        nextButton.setOnClickListener {
            val details = binding.inputEscapeDetails.text?.toString().orEmpty().trim()
            if (details.isEmpty()) {
                binding.layoutEscapeDetails.error = context.getString(R.string.escape_key_reason_empty)
                return@setOnClickListener
            }
            val group = binding.groupEscapeReason
            val reason = group.findViewById<RadioButton>(group.checkedRadioButtonId).text
            val body = context.getString(R.string.escape_key_email_body, reason, details, code)
            // The reason stays open underneath, so going back keeps what was typed.
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.escape_key_no_reply_title)
                .setMessage(R.string.escape_key_no_reply_message)
                .setNegativeButton(R.string.escape_key_no_reply_back, null)
                .setPositiveButton(R.string.escape_key_open_email) { _, _ ->
                    dialog.dismiss()
                    openEmail(context, context.getString(R.string.escape_key_email_subject, code), body)
                }
                .show()
        }
    }

    private fun question(reasonId: Int) = when (reasonId) {
        R.id.reason_urgent -> R.string.escape_key_reason_urgent_question
        R.id.reason_mistake -> R.string.escape_key_reason_mistake_question
        R.id.reason_password -> R.string.escape_key_reason_password_question
        R.id.reason_broken -> R.string.escape_key_reason_broken_question
        R.id.reason_stop -> R.string.escape_key_reason_stop_question
        else -> R.string.escape_key_reason_other_question
    }

    /** Opens Gmail, or any other email app when Gmail is missing. */
    private fun openEmail(context: Context, subject: String, body: String) {
        val uri = Uri.parse("mailto:$EMAIL?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
        for (app in listOf(GMAIL, null)) {
            try {
                context.startActivity(Intent(Intent.ACTION_SENDTO, uri).setPackage(app))
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(subject, body))
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.escape_key_no_email_title)
            .setMessage(context.getString(R.string.escape_key_no_email_message, EMAIL))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
