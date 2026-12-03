package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.ChipGroup
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppUsageConfig
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.UsageDayItem
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.UsageSettingsAdapter

abstract class BaseUsageSettingsFragment : BottomSheetDialogFragment() {

    private val presetMinutes = mapOf(
        R.id.chipUsage15m to 15,
        R.id.chipUsage30m to 30,
        R.id.chipUsage1h to 60,
        R.id.chipUsage2h to 120
    )

    private val dayItems = mutableListOf<UsageDayItem>()
    private var uniformMinutes = 0
    private var isDailyUniform = true

    private lateinit var modeToggle: MaterialButtonToggleGroup
    private lateinit var uniformContainer: View
    private lateinit var uniformHoursInput: EditText
    private lateinit var uniformMinutesInput: EditText
    private lateinit var presetChips: ChipGroup
    private lateinit var daysListContainer: RecyclerView
    private lateinit var summaryText: TextView

    protected abstract fun inflateView(inflater: LayoutInflater, container: ViewGroup?): View
    protected abstract fun loadUsageConfig(): AppUsageConfig
    protected abstract fun saveUsageConfig(config: AppUsageConfig)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflateView(inflater, container)
        modeToggle = root.findViewById(R.id.usageModeToggle)
        uniformContainer = root.findViewById(R.id.uniformLimitContainer)
        uniformHoursInput = root.findViewById(R.id.uniformHoursInput)
        uniformMinutesInput = root.findViewById(R.id.uniformMinutesInput)
        presetChips = root.findViewById(R.id.usagePresetChips)
        daysListContainer = root.findViewById(R.id.daysListContainer)
        summaryText = root.findViewById(R.id.usageLimitSummary)
        root.findViewById<View>(R.id.btnUsageLimitDone).setOnClickListener { dismiss() }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        populateFromConfig()
        setupUniformInputs()
        setupDaysList()
        setupModeToggle()
        showMode()
    }

    override fun onDismiss(dialog: DialogInterface) {
        persistConfig()
        super.onDismiss(dialog)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).also {
            it.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            // Fully open so switching modes changes the height without the sheet jumping between states.
            (it as BottomSheetDialog).behavior.apply {
                skipCollapsed = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
    }

    private fun populateFromConfig() {
        val config = loadUsageConfig()
        isDailyUniform = config.isDailyUniform
        uniformMinutes = config.uniformLimit.toInt()

        // List is Mon-Sun; dailyLimits[1-6] = Mon-Sat, dailyLimits[0] = Sun
        val dayNames = resources.getStringArray(R.array.days_of_week_monday_first)
        dayItems.clear()
        dayNames.forEachIndexed { index, name ->
            val limit = config.dailyLimits[(index + 1) % 7].toInt()
            dayItems.add(UsageDayItem(name, limit / 60, limit % 60))
        }
    }

    private fun setupUniformInputs() {
        uniformHoursInput.setText((uniformMinutes / 60).toString())
        uniformMinutesInput.setText((uniformMinutes % 60).toString())
        syncPresetChips()

        val onTyped = {
            uniformMinutes = readMinutes(uniformHoursInput, uniformMinutesInput)
            syncPresetChips()
            updateSummary()
        }
        uniformHoursInput.doAfterTextChanged { onTyped() }
        uniformMinutesInput.doAfterTextChanged { onTyped() }

        presetMinutes.forEach { (chipId, minutes) ->
            presetChips.findViewById<View>(chipId).setOnClickListener {
                uniformHoursInput.setText((minutes / 60).toString())
                uniformMinutesInput.setText((minutes % 60).toString())
            }
        }
    }

    private fun setupDaysList() {
        daysListContainer.layoutManager = LinearLayoutManager(requireContext())
        daysListContainer.adapter = UsageSettingsAdapter(dayItems)
    }

    private fun setupModeToggle() {
        modeToggle.check(if (isDailyUniform) R.id.btnUsageSameEveryDay else R.id.btnUsagePerDay)
        modeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            isDailyUniform = checkedId == R.id.btnUsageSameEveryDay
            if (!isDailyUniform && dayItems.all { it.hours == 0 && it.minutes == 0 }) {
                // Start each day from the shared limit instead of an empty list.
                dayItems.forEach {
                    it.hours = uniformMinutes / 60
                    it.minutes = uniformMinutes % 60
                }
                daysListContainer.adapter?.notifyDataSetChanged()
            }
            showMode()
            fadeIn(if (isDailyUniform) uniformContainer else daysListContainer)
        }
    }

    private fun showMode() {
        uniformContainer.visibility = if (isDailyUniform) View.VISIBLE else View.GONE
        daysListContainer.visibility = if (isDailyUniform) View.GONE else View.VISIBLE
        updateSummary()
    }

    private fun fadeIn(view: View) {
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(200).start()
    }

    private fun syncPresetChips() {
        val chipId = presetMinutes.entries.firstOrNull { it.value == uniformMinutes }?.key
        if (chipId == null) presetChips.clearCheck() else presetChips.check(chipId)
    }

    private fun updateSummary() {
        summaryText.text = when {
            !isDailyUniform -> getString(R.string.usage_limit_summary_per_day)
            uniformMinutes <= 0 -> getString(R.string.usage_limit_summary_zero)
            else -> getString(R.string.usage_limit_summary_uniform, formatDuration(uniformMinutes))
        }
    }

    private fun formatDuration(totalMinutes: Int): String {
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        val parts = mutableListOf<String>()
        if (hours > 0) parts.add(resources.getQuantityString(R.plurals.usage_limit_hours, hours, hours))
        if (minutes > 0) parts.add(resources.getQuantityString(R.plurals.usage_limit_minutes, minutes, minutes))
        return parts.joinToString(" ")
    }

    private fun readMinutes(hoursInput: EditText, minutesInput: EditText): Int {
        val hours = hoursInput.text?.toString()?.toIntOrNull() ?: 0
        val minutes = minutesInput.text?.toString()?.toIntOrNull() ?: 0
        return hours * 60 + minutes
    }

    private fun persistConfig() {
        val config = AppUsageConfig(
            isDailyUniform = isDailyUniform,
            uniformLimit = if (isDailyUniform) uniformMinutes.toLong() else 0L
        )
        if (!isDailyUniform) {
            dayItems.forEachIndexed { index, item ->
                config.dailyLimits[(index + 1) % 7] = (item.hours * 60 + item.minutes).toLong()
            }
        }
        saveUsageConfig(config)
    }
}
