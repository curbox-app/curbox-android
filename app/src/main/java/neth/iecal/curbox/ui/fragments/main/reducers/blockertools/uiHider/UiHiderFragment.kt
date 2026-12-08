package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.databinding.FragmentUiHiderBinding
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.services.NodePickerService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.SystemPermission

class UiHiderFragment : Fragment() {

    private var _binding: FragmentUiHiderBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UiHiderViewModel by activityViewModels()
    private var isUpdatingUi = false

    private val adapter = UiHiderScriptAdapter(
        onClick = { openEditor(it) },
        onToggle = { id, checked -> viewModel.setScriptEnabled(id, checked) }
    )

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUiHiderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rvScripts.layoutManager = LinearLayoutManager(requireContext())
        binding.rvScripts.adapter = adapter

        binding.switchEnableUiHider.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            // The switch shows what works right now, so it only moves once the change is live.
            renderSwitch(viewModel.config.value.isActive)
            viewModel.setIsActive(isChecked)
        }
        binding.btnAddScript.setOnClickListener { openEditor(null) }
        binding.btnStartNodePicker.setOnClickListener { startNodePicker() }

        binding.btnHelp.setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_ui_hider), "https://curbox.app/docs/reducers/hide-ui-elements/")
        }

        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.UI_HIDER)
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.config.collectLatest { config ->
                renderSwitch(config.isActive)
                adapter.submitList(config.allScripts())
            }
        }
    }

    private fun renderSwitch(isOn: Boolean) {
        isUpdatingUi = true
        binding.switchEnableUiHider.isChecked = isOn
        isUpdatingUi = false
    }

    private fun startNodePicker() {
        val context = requireContext()
        if (!PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)) {
            PermissionDisclosure.ACCESSIBILITY.show(context) { SystemPermission.ACCESSIBILITY.open(context) }
            return
        }
        if (!PermissionUtils.hasOverlayPermission(context)) {
            PermissionDisclosure.OVERLAY.show(context) { SystemPermission.OVERLAY.open(context) }
            return
        }
        NodePickerService.start(context)
        Toast.makeText(context, R.string.node_picker_started_hint, Toast.LENGTH_LONG).show()
    }

    private fun openEditor(script: UiHiderScript?) {
        val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", UiHiderEditorFragment.FRAGMENT_ID)
            if (script != null) {
                putExtra(UiHiderEditorFragment.EXTRA_SCRIPT_ID, script.id)
                putExtra(UiHiderEditorFragment.EXTRA_PACKAGE_NAME, script.packageName)
                putExtra(UiHiderEditorFragment.EXTRA_LABEL, script.label)
                putExtra(UiHiderEditorFragment.EXTRA_SOURCE, script.source)
                putExtra(UiHiderEditorFragment.EXTRA_IS_ENABLED, script.isEnabled)
            }
        }
        startActivity(intent)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "ui_hider"
    }
}
