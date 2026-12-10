package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.MindfulMessageConfig
import neth.iecal.curbox.databinding.FragmentMindfulMessagesBinding
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.overlay.OverlayDragHelper
import neth.iecal.curbox.ui.views.ColorPickerDialog

class MindfulMessagesFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "MINDFUL_MESSAGES"
        private const val STATE_LOOK_EXPANDED = "look_expanded"
        private const val EXPAND_DURATION_MS = 220L
    }

    private var _binding: FragmentMindfulMessagesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: MindfulMessagesViewModel by viewModels()
    private var selectedApps = arrayListOf<String>()
    private var sampleAppName = ""
    private var isUpdatingFromViewModel = false
    private var isLookExpanded = false
    private var positionScrim: View? = null

    private val selectAppsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == AppCompatActivity.RESULT_OK) {
            val apps = result.data?.getStringArrayListExtra("SELECTED_APPS")
            if (apps != null) {
                selectedApps = apps
                updateSelectedAppsViews()
                viewModel.updateSelectedApps(apps.toList())
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMindfulMessagesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.toolbar.setNavigationOnClickListener { requireActivity().finish() }

        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.menu_help) {
                val url = "https://curbox.app/docs/reducers/mindful-messages/"
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    startActivity(intent)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                true
            } else {
                false
            }
        }

        sampleAppName = getString(R.string.mindful_sample_app_name)
        setLookExpanded(savedInstanceState?.getBoolean(STATE_LOOK_EXPANDED) == true, animate = false)
        setupUI()
        observeViewModel()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LOOK_EXPANDED, isLookExpanded)
    }

    private fun setupUI() {
        binding.switchIsActive.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingFromViewModel) return@setOnCheckedChangeListener
            // The switch shows what works right now, so it only moves once the change is live.
            renderSwitch(viewModel.isOn.value)
            viewModel.updateIsActive(isChecked)
        }

        binding.btnSelectApps.setOnClickListener {
            val intent = Intent(requireContext(), SelectAppsActivity::class.java)
            intent.putStringArrayListExtra("PRE_SELECTED_APPS", selectedApps)
            selectAppsLauncher.launch(intent)
        }

        binding.etMessages.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingFromViewModel) return
                val messages = s?.toString() ?: ""
                renderPreview(viewModel.configState.value.copy(messages = messages))
                viewModel.updateMessages(messages)
            }
        })

        binding.btnAddInfo.setOnClickListener { showInfoPicker() }

        binding.rowLookHeader.setOnClickListener {
            setLookExpanded(!isLookExpanded, animate = true)
        }

        binding.sliderTextSize.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            renderPreview(viewModel.configState.value.copy(textSize = value))
            viewModel.updateTextSize(value)
        }

        binding.sliderTextOpacity.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            renderPreview(viewModel.configState.value.copy(textOpacity = value.toInt()))
            viewModel.updateTextOpacity(value.toInt())
        }

        binding.sliderBgOpacity.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            renderPreview(viewModel.configState.value.copy(bgOpacity = value.toInt()))
            viewModel.updateBgOpacity(value.toInt())
        }

        binding.rowBackgroundColor.setOnClickListener {
            ColorPickerDialog.show(
                context = requireContext(),
                title = getString(R.string.mindful_background_color),
                initialColor = viewModel.configState.value.bgColor,
                onColorSelected = viewModel::updateBgColor
            )
        }

        binding.rowTextColor.setOnClickListener {
            ColorPickerDialog.show(
                context = requireContext(),
                title = getString(R.string.mindful_text_color),
                initialColor = viewModel.configState.value.textColor,
                onColorSelected = viewModel::updateTextColor
            )
        }

        binding.btnSetPosition.setOnClickListener { showPositionDragOverlay() }
    }

    private fun renderSwitch(isOn: Boolean) {
        isUpdatingFromViewModel = true
        binding.switchIsActive.isChecked = isOn
        isUpdatingFromViewModel = false
    }

    private fun observeViewModel() {
        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.MINDFUL_MESSAGES)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.isOn.collect(::renderSwitch) }
                viewModel.configState.collect { config ->
                    isUpdatingFromViewModel = true

                    if (selectedApps.toList() != config.selectedApps) {
                        selectedApps = ArrayList(config.selectedApps)
                        updateSelectedAppsViews()
                    }

                    if (binding.etMessages.text.toString() != config.messages) {
                        val cursor = binding.etMessages.selectionStart
                        binding.etMessages.setText(config.messages)
                        if (cursor >= 0 && cursor <= (binding.etMessages.text?.length ?: 0)) {
                            binding.etMessages.setSelection(cursor)
                        }
                    }

                    if (binding.sliderTextSize.value != config.textSize) {
                        binding.sliderTextSize.value = config.textSize.coerceIn(8f, 28f)
                    }
                    if (binding.sliderTextOpacity.value != config.textOpacity.toFloat()) {
                        binding.sliderTextOpacity.value = config.textOpacity.toFloat().coerceIn(0f, 100f)
                    }
                    if (binding.sliderBgOpacity.value != config.bgOpacity.toFloat()) {
                        binding.sliderBgOpacity.value = config.bgOpacity.toFloat().coerceIn(0f, 100f)
                    }

                    binding.backgroundColorPreview.setCardBackgroundColor(toOpaqueColor(config.bgColor))
                    binding.textColorPreview.setCardBackgroundColor(toOpaqueColor(config.textColor))
                    renderPreview(config)

                    isUpdatingFromViewModel = false
                }
            }
        }
    }

    private fun setLookExpanded(expanded: Boolean, animate: Boolean) {
        isLookExpanded = expanded
        if (animate) {
            TransitionManager.beginDelayedTransition(
                binding.content,
                AutoTransition().setDuration(EXPAND_DURATION_MS)
            )
        }
        binding.lookContent.isVisible = expanded
        binding.ivLookChevron.animate()
            .rotation(if (expanded) 180f else 0f)
            .setDuration(if (animate) EXPAND_DURATION_MS else 0L)
            .start()
    }

    /** Lists every piece of live info by its plain name, with an example of what it shows. */
    private fun showInfoPicker() {
        val context = requireContext()
        val content = layoutInflater.inflate(R.layout.dialog_mindful_info_picker, null)
        val list = content.findViewById<LinearLayout>(R.id.infoList)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.mindful_add_info)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun addSection(@StringRes title: Int) {
            val header = layoutInflater.inflate(R.layout.item_mindful_info_section, list, false)
            (header as TextView).setText(title)
            list.addView(header)
        }

        fun addOption(token: String) {
            val row = layoutInflater.inflate(R.layout.item_mindful_info_option, list, false)
            row.findViewById<TextView>(R.id.tvInfoLabel).text = MessageInfo.label(context, token)
            row.findViewById<TextView>(R.id.tvInfoExample).text = getString(
                R.string.mindful_info_example,
                MessageInfo.sample(context, token, sampleAppName)
            )
            row.setOnClickListener {
                binding.etMessages.insertToken(token)
                dialog.dismiss()
            }
            list.addView(row)
        }

        MessageInfo.values().groupBy { it.section }.forEach { (section, infos) ->
            addSection(section.title)
            infos.forEach { addOption(it.token) }
        }

        val groupNames = viewModel.appGroups.value
            .map { it.name.trim() }
            .filter(MessageInfo::canUseGroup)
            .distinctBy { it.lowercase() }
        if (groupNames.isNotEmpty()) {
            addSection(R.string.mindful_info_section_groups)
            groupNames.forEach { name ->
                addOption(MessageInfo.groupToken(name, today = true))
                addOption(MessageInfo.groupToken(name, today = false))
            }
        }

        dialog.show()
    }

    private fun previewText(config: MindfulMessageConfig): String =
        MessageInfo.fillSamples(requireContext(), config.messages, sampleAppName)
            .ifBlank { getString(R.string.mindful_message_default) }

    /** The look settings get their own copy of the preview, since the top one scrolls away. */
    private fun renderPreview(config: MindfulMessageConfig) {
        val text = previewText(config)
        for (preview in listOf(binding.tvPreview, binding.tvLookPreview)) {
            styleLikeOverlay(preview, config)
            preview.text = text
        }
    }

    /** Matches how MindfulMessageOverlayManager draws the real message. */
    private fun styleLikeOverlay(textView: TextView, config: MindfulMessageConfig) {
        textView.textSize = config.textSize
        textView.setTextColor(Color.argb(
            config.textOpacity * 255 / 100,
            (config.textColor shr 16) and 0xFF,
            (config.textColor shr 8) and 0xFF,
            config.textColor and 0xFF
        ))
        textView.setBackgroundColor(Color.argb(
            config.bgOpacity * 255 / 100,
            (config.bgColor shr 16) and 0xFF,
            (config.bgColor shr 8) and 0xFF,
            config.bgColor and 0xFF
        ))
        textView.setPadding(32, 32, 32, 32)
    }

    private fun showPositionDragOverlay() {
        if (positionScrim != null) return
        val config = viewModel.configState.value
        positionScrim = OverlayDragHelper.showDragOverlay(
            fragment = this,
            layoutResId = R.layout.mindfulmsg_overlay,
            positionX = config.positionX,
            positionY = config.positionY,
            setupWidget = { widget ->
                widget.findViewById<TextView>(R.id.mindful_txt).apply {
                    styleLikeOverlay(this, config)
                    text = previewText(config)
                }
            },
            onPositionSaved = { x, y -> viewModel.updatePosition(x, y) },
            onDismiss = { positionScrim = null }
        )
    }

    private fun updateSelectedAppsViews() {
        binding.btnSelectApps.text = getString(R.string.select_apps_count, selectedApps.size)
        val packageManager = requireContext().packageManager
        sampleAppName = selectedApps.firstNotNullOfOrNull { pkg ->
            runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            }.getOrNull()
        } ?: getString(R.string.mindful_sample_app_name)
    }

    private fun toOpaqueColor(color: Int): Int = Color.rgb(
        (color shr 16) and 0xFF,
        (color shr 8) and 0xFF,
        color and 0xFF
    )

    override fun onDestroyView() {
        positionScrim?.let {
            (activity?.window?.decorView as? FrameLayout)?.removeView(it)
            positionScrim = null
        }
        super.onDestroyView()
        _binding = null
    }
}
