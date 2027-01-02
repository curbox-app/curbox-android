package neth.iecal.curbox.ui.fragments.main.share

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.activity.RuleImportActivity
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.RuleShare
import java.io.IOException

/**
 * Lets the user pick groups and send or save them as a .cbox file, and open one they got.
 * Make it with the fragment, like any result launcher, so its file pickers are registered in time.
 */
class RuleSharePicker(private val fragment: Fragment) {

    private class Choice(val id: String, val label: String, val name: String, val isFocus: Boolean)
    private class Pick(val appGroupIds: Set<String>, val focusGroupIds: Set<String>, val fileName: String)

    // Waits here while the user picks where to save it.
    private var pendingSave: Pick? = null

    private val saveLauncher = fragment.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) save(uri) }

    private val openLauncher = fragment.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) RuleImportActivity.open(fragment.requireContext(), uri) }

    /** Lets the user pick a .cbox file to look through and add. */
    fun openFile() {
        // Other apps rarely know the type of a .cbox file, so every file is offered.
        openLauncher.launch(arrayOf("*/*"))
    }

    fun show() {
        val context = fragment.requireContext()
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val settings = DataStoreManager(context.applicationContext).settings.first()
            val choices = settings.blockedAppGroups.map { Choice(it.id, it.name, it.name, isFocus = false) } +
                settings.manualFocusGroups.map {
                    Choice(it.groupId, context.getString(R.string.rule_share_focus_label, it.groupName), it.groupName, isFocus = true)
                }
            if (choices.isEmpty()) {
                toast(R.string.rule_share_nothing)
                return@launch
            }
            val checked = BooleanArray(choices.size) { true }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.rule_share_pick_title)
                .setMultiChoiceItems(choices.map { it.label }.toTypedArray(), checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.rule_share_save_file) { _, _ ->
                    pick(choices, checked)?.let {
                        pendingSave = it
                        saveLauncher.launch(it.fileName)
                    }
                }
                .setPositiveButton(R.string.share) { _, _ -> pick(choices, checked)?.let(::send) }
                .show()
        }
    }

    private fun pick(choices: List<Choice>, checked: BooleanArray): Pick? {
        val picked = choices.filterIndexed { index, _ -> checked[index] }
        if (picked.isEmpty()) {
            toast(R.string.rule_share_nothing_picked)
            return null
        }
        return Pick(
            appGroupIds = picked.filterNot { it.isFocus }.mapTo(hashSetOf()) { it.id },
            focusGroupIds = picked.filter { it.isFocus }.mapTo(hashSetOf()) { it.id },
            fileName = RuleShare.fileName(fragment.requireContext(), picked.map { it.name })
        )
    }

    private fun send(pick: Pick) {
        val context = fragment.requireContext().applicationContext
        fragment.lifecycleScope.launch {
            try {
                val file = RuleShare.writeShareFile(context, pick.appGroupIds, pick.focusGroupIds, pick.fileName)
                val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = RuleShare.MIME_TYPE
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, context.getString(R.string.rule_share_message))
                    clipData = ClipData.newRawUri(null, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(send, context.getString(R.string.rule_share_title)).apply {
                    // Curbox opens these files itself, so it would only offer to send it back to this phone.
                    putExtra(
                        Intent.EXTRA_EXCLUDE_COMPONENTS,
                        arrayOf(ComponentName(context, RuleImportActivity::class.java))
                    )
                }
                fragment.startActivity(chooser)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                toast(R.string.rule_share_failed)
            }
        }
    }

    private fun save(uri: Uri) {
        val context = fragment.requireContext().applicationContext
        // The choice is gone if Android closed Curbox while the file picker was open.
        val pick = pendingSave ?: return toast(R.string.rule_share_failed)
        pendingSave = null
        fragment.lifecycleScope.launch {
            try {
                val bytes = RuleShare.encodeChosen(context, pick.appGroupIds, pick.focusGroupIds)
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("Unable to open rules file")
                    output.use { it.write(bytes) }
                }
                toast(R.string.rule_share_saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                toast(R.string.rule_share_failed)
            }
        }
    }

    private fun toast(message: Int) {
        val context = fragment.context ?: return
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
