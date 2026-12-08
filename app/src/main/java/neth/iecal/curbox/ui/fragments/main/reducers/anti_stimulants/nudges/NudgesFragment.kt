package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.anti_stimulants.NudgeNotifier
import neth.iecal.curbox.data.models.NudgeConfig
import neth.iecal.curbox.databinding.FragmentNudgesBinding
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import java.util.Calendar

class NudgesFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "NUDGES"
        private const val REASON_SAVE_DELAY_MS = 600L
    }

    private var _binding: FragmentNudgesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: NudgesViewModel by viewModels()
    private var isUpdatingFromViewModel = false
    private var saveReasonJob: Job? = null
    private var ignoredApps = arrayListOf<String>()

    private val selectAppsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == AppCompatActivity.RESULT_OK) {
            val apps = result.data?.getStringArrayListExtra("SELECTED_APPS") ?: return@registerForActivityResult
            ignoredApps = apps
            updateIgnoredAppsText()
            viewModel.updateIgnoredApps(apps.toList())
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showPreview()
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNudgesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbar.setNavigationOnClickListener { requireActivity().finish() }

        setupUI()
        observeViewModel()
    }

    private fun setupUI() {
        binding.switchIsEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingFromViewModel) return@setOnCheckedChangeListener
            viewModel.updateIsEnabled(isChecked)
        }

        binding.intensityToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || isUpdatingFromViewModel) return@addOnButtonCheckedListener
            val intensity = when (checkedId) {
                R.id.btnChill -> NudgeConfig.INTENSITY_CHILL
                R.id.btnStrict -> NudgeConfig.INTENSITY_STRICT
                else -> NudgeConfig.INTENSITY_BALANCED
            }
            viewModel.updateIntensity(intensity)
        }

        binding.switchLateNight.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingFromViewModel) return@setOnCheckedChangeListener
            viewModel.updateLateNight(isChecked)
        }

        binding.btnBedtime.setOnClickListener { pickBedtime() }

        binding.btnIgnoredApps.setOnClickListener {
            val intent = Intent(requireContext(), SelectAppsActivity::class.java)
            intent.putStringArrayListExtra("PRE_SELECTED_APPS", ignoredApps)
            selectAppsLauncher.launch(intent)
        }

        // Saves after a short pause in typing, so each key press does not rewrite settings.
        binding.etReason.doAfterTextChanged { text ->
            if (isUpdatingFromViewModel) return@doAfterTextChanged
            saveReasonJob?.cancel()
            saveReasonJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(REASON_SAVE_DELAY_MS)
                viewModel.updateReason(text?.toString().orEmpty())
            }
        }

        binding.btnPreview.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !NudgeNotifier(requireContext()).canPost()
            ) {
                PermissionDisclosure.NOTIFICATIONS.show(requireContext()) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                showPreview()
            }
        }
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.configState.collect { config ->
                    isUpdatingFromViewModel = true

                    binding.switchIsEnabled.isChecked = config.isEnabled
                    binding.settingsContainer.isVisible = config.isEnabled
                    binding.intensityToggle.check(
                        when (config.intensity) {
                            NudgeConfig.INTENSITY_CHILL -> R.id.btnChill
                            NudgeConfig.INTENSITY_STRICT -> R.id.btnStrict
                            else -> R.id.btnBalanced
                        }
                    )
                    binding.tvIntensityDesc.setText(
                        when (config.intensity) {
                            NudgeConfig.INTENSITY_CHILL -> R.string.nudges_intensity_chill_desc
                            NudgeConfig.INTENSITY_STRICT -> R.string.nudges_intensity_strict_desc
                            else -> R.string.nudges_intensity_balanced_desc
                        }
                    )
                    ignoredApps = ArrayList(config.ignoredApps)
                    updateIgnoredAppsText()
                    binding.switchLateNight.isChecked = config.isLateNightOn
                    binding.btnBedtime.isVisible = config.isLateNightOn
                    binding.btnBedtime.text =
                        getString(R.string.nudges_bedtime, formatTime(config.bedtimeMinutes))
                    // Only fills the box from storage while the user is not typing in it.
                    if (!binding.etReason.hasFocus() && binding.etReason.text?.toString()?.trim() != config.reason) {
                        binding.etReason.setText(config.reason)
                    }

                    isUpdatingFromViewModel = false
                }
            }
        }
    }

    private fun updateIgnoredAppsText() {
        binding.btnIgnoredApps.text = getString(R.string.nudges_ignored_apps, ignoredApps.size)
    }

    private fun showPreview() {
        val notifier = NudgeNotifier(requireContext())
        if (!notifier.canPost()) {
            Toast.makeText(requireContext(), R.string.nudges_notifications_off, Toast.LENGTH_LONG).show()
            return
        }
        notifier.postPreview()
    }

    private fun pickBedtime() {
        val bedtime = viewModel.configState.value.bedtimeMinutes
        val clockFormat =
            if (DateFormat.is24HourFormat(requireContext())) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(clockFormat)
            .setHour(bedtime / 60)
            .setMinute(bedtime % 60)
            .setTitleText(R.string.nudges_pick_bedtime)
            .build()
        picker.addOnPositiveButtonClickListener {
            viewModel.updateBedtime(picker.hour * 60 + picker.minute)
        }
        picker.show(childFragmentManager, "nudge_bedtime")
    }

    private fun formatTime(minutes: Int): String {
        val time = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
        }.time
        return DateFormat.getTimeFormat(requireContext()).format(time)
    }

    override fun onPause() {
        super.onPause()
        // Saves right away when leaving, in case the delayed save has not run yet.
        if (saveReasonJob?.isActive == true) {
            saveReasonJob?.cancel()
            viewModel.updateReason(binding.etReason.text?.toString().orEmpty())
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
