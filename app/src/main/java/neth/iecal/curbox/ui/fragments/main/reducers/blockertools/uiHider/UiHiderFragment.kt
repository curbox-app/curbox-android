package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.databinding.FragmentUiHiderBinding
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

    private val anyAppPresetAdapter = createAdapter()
    private val oneAppPresetAdapter = createAdapter()
    private val ownScriptAdapter = createAdapter()

    private fun createAdapter() = UiHiderScriptAdapter(
        onClick = { openEditor(it.script.id) },
        onToggle = { item, checked ->
            // Turned on without its picks, it would silently do nothing.
            if (checked && item.needsPicks) openEditor(item.script.id)
            else viewModel.setScriptEnabled(item.script.id, checked)
        }
    )

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUiHiderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rvAnyAppPresets.layoutManager = LinearLayoutManager(requireContext())
        binding.rvAnyAppPresets.adapter = anyAppPresetAdapter
        binding.rvOneAppPresets.layoutManager = LinearLayoutManager(requireContext())
        binding.rvOneAppPresets.adapter = oneAppPresetAdapter
        binding.rvScripts.layoutManager = LinearLayoutManager(requireContext())
        binding.rvScripts.adapter = ownScriptAdapter

        binding.switchEnableUiHider.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            // The switch shows what works right now, so it only moves once the change is live.
            renderSwitch(viewModel.state.value?.isActive == true)
            viewModel.setIsActive(isChecked)
        }
        binding.btnAddScript.setOnClickListener { openEditor(null) }
        binding.btnStartNodePicker.setOnClickListener { startNodePicker() }

        binding.btnHelp.setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_ui_hider), "https://curbox.app/docs/reducers/hide-ui-elements/")
        }

        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.UI_HIDER)
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.state.filterNotNull().collect { state ->
                renderSwitch(state.isActive)
                anyAppPresetAdapter.submitList(state.anyAppPresets)
                oneAppPresetAdapter.submitList(state.oneAppPresets)
                ownScriptAdapter.submitList(state.ownScripts)
                binding.textOwnScripts.isVisible = state.ownScripts.isNotEmpty()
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

    /** Pass null to write a new script. */
    private fun openEditor(scriptId: String?) {
        startActivity(
            Intent(requireContext(), FragmentActivity::class.java)
                .putExtra("fragment", UiHiderEditorFragment.FRAGMENT_ID)
                .putExtra(UiHiderEditorFragment.EXTRA_SCRIPT_ID, scriptId)
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "ui_hider"
    }
}
