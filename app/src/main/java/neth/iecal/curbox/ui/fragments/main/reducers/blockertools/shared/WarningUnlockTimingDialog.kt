package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED

internal class WarningUnlockTimingDialog(
    private val fragment: Fragment,
    private val doKeysSetTime: () -> Boolean
) {
    fun show(onConfigured: (Long) -> Unit) {
        if (!doKeysSetTime()) {
            onConfigured(UNLOCK_TIME_ASKED)
            return
        }
        val context = fragment.requireContext()
        val pickerContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }
        val switchDynamic = SwitchMaterial(context).apply {
            text = fragment.getString(R.string.warning_option_choose_time)
            isChecked = true
        }
        val pickerInnerContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 24
            }
        }
        val timeInput = TextInputEditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSelectAllOnFocus(true)
            setText(DEFAULT_MINUTES.toString())
        }
        val timeInputLayout = TextInputLayout(
            context,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = fragment.getString(R.string.warning_fixed_unlock_duration_input)
            suffixText = fragment.getString(R.string.unit_minutes)
            addView(timeInput)
        }
        timeInput.doAfterTextChanged { timeInputLayout.error = null }
        pickerInnerContainer.addView(timeInputLayout)
        switchDynamic.setOnCheckedChangeListener { _, isChecked ->
            pickerInnerContainer.isVisible = !isChecked
        }
        pickerContainer.addView(switchDynamic)
        pickerContainer.addView(pickerInnerContainer)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.warning_qr_timing_title)
            .setMessage(R.string.warning_qr_timing_message)
            .setView(pickerContainer)
            .setPositiveButton(R.string.common_continue, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (switchDynamic.isChecked) {
                dialog.dismiss()
                onConfigured(UNLOCK_TIME_ASKED)
                return@setOnClickListener
            }
            val minutes = timeInput.text?.toString()?.toLongOrNull()
            when {
                minutes == null || minutes < 1L -> timeInputLayout.error =
                    fragment.getString(R.string.warning_numeric_value_minimum, 1)
                minutes > Long.MAX_VALUE / 60_000L -> timeInputLayout.error =
                    fragment.getString(R.string.warning_numeric_value_too_large)
                else -> {
                    dialog.dismiss()
                    onConfigured(minutes * 60_000L)
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_MINUTES = 5L
    }
}
