package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages

import android.content.Intent
import android.graphics.Bitmap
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.MindfulMessageConfig
import neth.iecal.curbox.databinding.FragmentMindfulMessagesBinding
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.overlay.MindfulMessageLook
import neth.iecal.curbox.ui.overlay.OverlayDragHelper
import neth.iecal.curbox.ui.views.ColorPickerDialog
import neth.iecal.curbox.utils.MindfulPictures

class MindfulMessagesFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "MINDFUL_MESSAGES"
        private const val STATE_LOOK_EXPANDED = "look_expanded"
        private const val EXPAND_DURATION_MS = 220L
        private const val THUMBNAIL_DP = 88
        private const val PICTURE_SIZE_MIN = 64
        private const val PICTURE_SIZE_MAX = 320
        private const val PICTURE_SIZE_STEP = 4
        private const val UNDO_DURATION_MS = 5000
    }

    private var _binding: FragmentMindfulMessagesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: MindfulMessagesViewModel by viewModels()
    private var selectedApps = arrayListOf<String>()
    private var sampleAppName = ""
    private var isUpdatingFromViewModel = false
    private var isLookExpanded = false
    private var positionScrim: View? = null
    private var renderedPictures: List<String>? = null
    private val thumbnails = mutableMapOf<String, Bitmap>()
    // The preview shows the first picture, loaded at the largest size it can be shown at.
    private var previewPictureName: String? = null
    private var previewPicture: Bitmap? = null

    private val pickPicture = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.addPicture(uri)
    }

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

        binding.btnAddPicture.setOnClickListener {
            pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        bindLookSlider(
            binding.sliderPictureSize,
            preview = { copy(pictureSize = it.toInt()) },
            save = { viewModel.updatePictureSize(it.toInt()) }
        )
        bindLookSlider(
            binding.sliderPictureOpacity,
            preview = { copy(pictureOpacity = it.toInt()) },
            save = { viewModel.updatePictureOpacity(it.toInt()) }
        )

        binding.rowLookHeader.setOnClickListener {
            setLookExpanded(!isLookExpanded, animate = true)
        }

        bindLookSlider(
            binding.sliderTextSize,
            preview = { copy(textSize = it) },
            save = viewModel::updateTextSize
        )
        bindLookSlider(
            binding.sliderTextOpacity,
            preview = { copy(textOpacity = it.toInt()) },
            save = { viewModel.updateTextOpacity(it.toInt()) }
        )
        bindLookSlider(
            binding.sliderBgOpacity,
            preview = { copy(bgOpacity = it.toInt()) },
            save = { viewModel.updateBgOpacity(it.toInt()) }
        )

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
                    val pictureSize = pictureSizeOnSlider(config.pictureSize)
                    if (binding.sliderPictureSize.value != pictureSize) {
                        binding.sliderPictureSize.value = pictureSize
                    }
                    if (binding.sliderPictureOpacity.value != config.pictureOpacity.toFloat()) {
                        binding.sliderPictureOpacity.value = config.pictureOpacity.toFloat().coerceIn(0f, 100f)
                    }
                    renderPictures(config.pictures)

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

    private fun renderPictures(pictures: List<String>) {
        binding.pictureLookGroup.isVisible = pictures.isNotEmpty()
        binding.btnAddPicture.isVisible = pictures.size < MindfulPictures.MAX_COUNT
        loadPreviewPicture(pictures.firstOrNull())
        if (pictures == renderedPictures) return
        if (renderedPictures != null) {
            TransitionManager.beginDelayedTransition(
                binding.content,
                AutoTransition().setDuration(EXPAND_DURATION_MS)
            )
        }
        renderedPictures = pictures

        val row = binding.pictureRow
        // The add tile stays last; everything before it is a picture.
        row.removeViews(0, row.childCount - 1)
        pictures.forEachIndexed { index, name ->
            val item = layoutInflater.inflate(R.layout.item_mindful_picture, row, false)
            item.findViewById<View>(R.id.btnRemovePicture).setOnClickListener {
                removePicture(name, index)
            }
            row.addView(item, index)
            loadThumbnail(name, item.findViewById(R.id.ivPicture))
        }
    }

    private fun removePicture(name: String, index: Int) {
        viewModel.removePicture(name)
        Snackbar.make(binding.root, R.string.mindful_picture_removed, UNDO_DURATION_MS)
            .setAction(R.string.undo) { viewModel.restorePicture(name, index) }
            .show()
    }

    private fun loadThumbnail(name: String, into: ImageView) {
        thumbnails[name]?.let {
            into.setImageBitmap(it)
            return
        }
        val context = requireContext().applicationContext
        val sizePx = (THUMBNAIL_DP * resources.displayMetrics.density).toInt()
        viewLifecycleOwner.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { MindfulPictures.decode(context, name, sizePx) }.getOrNull()
            } ?: return@launch
            thumbnails[name] = bitmap
            into.setImageBitmap(bitmap)
        }
    }

    private fun loadPreviewPicture(name: String?) {
        if (name == previewPictureName) return
        previewPictureName = name
        previewPicture = null
        if (name == null) return
        val context = requireContext().applicationContext
        val sizePx = (PICTURE_SIZE_MAX * resources.displayMetrics.density).toInt()
        viewLifecycleOwner.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { MindfulPictures.decode(context, name, sizePx) }.getOrNull()
            }
            if (previewPictureName != name) return@launch
            previewPicture = bitmap
            renderPreview(viewModel.configState.value)
        }
    }

    private fun previewPictureFor(config: MindfulMessageConfig): Bitmap? =
        previewPicture.takeIf { config.pictures.firstOrNull() == previewPictureName }

    private fun previewText(config: MindfulMessageConfig, hasPicture: Boolean): String {
        val text = MessageInfo.fillSamples(requireContext(), config.messages, sampleAppName)
        return if (text.isBlank() && !hasPicture) getString(R.string.mindful_message_default) else text
    }

    /** The look settings get their own copy of the preview, since the top one scrolls away. */
    private fun renderPreview(config: MindfulMessageConfig) {
        val picture = previewPictureFor(config)
        val text = previewText(config, picture != null)
        for (preview in listOf(binding.preview.root, binding.lookPreview.root)) {
            MindfulMessageLook.style(preview, config)
            MindfulMessageLook.show(preview, text, picture)
        }
    }

    /**
     * The preview follows the finger, but the value is saved once when it lifts.
     * Saving every step sends old values back while dragging, and the change delay would park each one.
     */
    private fun bindLookSlider(
        slider: Slider,
        preview: MindfulMessageConfig.(Float) -> MindfulMessageConfig,
        save: (Float) -> Unit
    ) {
        var dragging = false
        slider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            keepInPlace(slider) { renderPreview(viewModel.configState.value.preview(value)) }
            if (!dragging) save(value)
        }
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                dragging = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                dragging = false
                save(slider.value)
            }
        })
    }

    /** Both previews sit above [anchor], so without this it slides away under the finger as they resize. */
    private fun keepInPlace(anchor: View, change: () -> Unit) {
        val before = screenTop(anchor)
        change()
        anchor.doOnPreDraw { binding.scroll.scrollBy(0, screenTop(anchor) - before) }
    }

    private fun screenTop(view: View): Int = IntArray(2).also { view.getLocationOnScreen(it) }[1]

    private fun pictureSizeOnSlider(pictureSize: Int): Float {
        val size = pictureSize.coerceIn(PICTURE_SIZE_MIN, PICTURE_SIZE_MAX)
        return (PICTURE_SIZE_MIN + (size - PICTURE_SIZE_MIN) / PICTURE_SIZE_STEP * PICTURE_SIZE_STEP).toFloat()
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
                val picture = previewPictureFor(config)
                MindfulMessageLook.style(widget, config)
                MindfulMessageLook.show(widget, previewText(config, picture != null), picture)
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
        renderedPictures = null
        previewPictureName = null
        super.onDestroyView()
        _binding = null
    }
}
