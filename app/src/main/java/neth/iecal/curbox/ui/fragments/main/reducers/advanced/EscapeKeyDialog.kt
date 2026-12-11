package neth.iecal.curbox.ui.fragments.main.reducers.advanced

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogEscapeKeyBinding
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.EscapeKey

/** Shows the request code to send to the Curbox developer, and takes the escape key they send back. */
object EscapeKeyDialog {

    fun show(fragment: Fragment, onUsed: () -> Unit) {
        val context = fragment.requireContext()
        val scope = fragment.viewLifecycleOwner.lifecycleScope
        val binding = DialogEscapeKeyBinding.inflate(fragment.layoutInflater)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.escape_key_title)
            .setView(binding.root)
            .setNegativeButton(R.string.anti_uninstall_cancel, null)
            .setPositiveButton(R.string.escape_key_use, null)
            .show()
        val useButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)

        // Asking Curbox Anti Uninstall for its code may have to start that app, so it is not done here.
        scope.launch {
            val (request, isLocked) = withContext(Dispatchers.IO) {
                EscapeKey.request(context) to AntiUninstallBridge.isLocked(context)
            }
            binding.textEscapeRequest.text = request.shown
            binding.textEscapeUpdate.isVisible = isLocked && !request.opensLock
            binding.btnEscapeCopy.isEnabled = true
            binding.btnEscapeCopy.setOnClickListener {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.escape_key_title), request.shown))
                // Android 13 and up show their own note when something is copied.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, R.string.escape_key_copied, Toast.LENGTH_SHORT).show()
                }
            }
            binding.btnEscapeSend.isEnabled = true
            binding.btnEscapeSend.setOnClickListener {
                val share = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.escape_key_share_text, request.shown))
                try {
                    context.startActivity(Intent.createChooser(share, null))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.anti_uninstall_cannot_open, Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.inputEscapeKey.doAfterTextChanged { binding.layoutEscapeKey.error = null }
        useButton.setOnClickListener {
            useButton.isEnabled = false
            scope.launch {
                val result = try {
                    EscapeKey.use(context, binding.inputEscapeKey.text?.toString().orEmpty())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CrashLogger(context).logNonFatalError(e)
                    null
                }
                useButton.isEnabled = true
                when (result) {
                    is EscapeKey.Result.Used -> {
                        dialog.dismiss()
                        onUsed()
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.escape_key_done_title)
                            .setMessage(
                                if (result.stillLocked) R.string.escape_key_done_still_locked
                                else R.string.escape_key_done
                            )
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                    EscapeKey.Result.Wrong -> binding.layoutEscapeKey.error = context.getString(R.string.escape_key_wrong)
                    EscapeKey.Result.Expired -> binding.layoutEscapeKey.error = context.getString(R.string.escape_key_expired)
                    null -> binding.layoutEscapeKey.error = context.getString(R.string.escape_key_failed)
                }
            }
        }
    }
}
