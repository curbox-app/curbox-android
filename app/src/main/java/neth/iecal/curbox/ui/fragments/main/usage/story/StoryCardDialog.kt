package neth.iecal.curbox.ui.fragments.main.usage.story

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.edit
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogStoryCardBinding
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusAchievementCardView.Format
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusCardGallery
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusCardShare
import neth.iecal.curbox.ui.views.dots.DotArt
import neth.iecal.curbox.utils.DataStoreManager
import java.io.File
import kotlin.math.abs

/** Turns screen time or focus stats into a picture to share. The look is picked here and remembered for the next card. */
class StoryCardDialog : DialogFragment() {

    private var _binding: DialogStoryCardBinding? = null
    private val binding get() = _binding!!

    private lateinit var card: StoryCard
    private lateinit var details: List<StoryCardDetail>
    private var detail = StoryCardDetail.TOTAL
    private var artJob: Job? = null

    /** The art on the card now, so it is only read again when it changes. */
    private var shownArt: DotArt? = null

    /** The art the user picked for the usage screen, if any. */
    private var usageArt: DotArt? = null

    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) saveToGallery()
        else Toast.makeText(requireContext(), R.string.focus_card_storage_denied, Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_Curbox_AchievementDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogStoryCardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        card = StoryCard.fromBundle(requireArguments())
        details = card.details

        ViewCompat.setOnApplyWindowInsetsListener(binding.storyContent) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val base = dp(20)
            v.setPadding(base + bars.left, base / 2 + bars.top, base + bars.right, base / 2 + bars.bottom)
            insets
        }

        detail = details.find { it.name == prefs().getString(detailPref(), null) } ?: details.first()
        binding.storyCard.format = Format.values().find { it.name == prefs().getString(PREF_FORMAT, null) } ?: Format.STORY
        buildOptions()
        setupSwipe()
        // The remembered option may start out of sight.
        binding.storyDetailScroller.doOnLayout { scrollToDetail() }

        binding.storyClose.setOnClickListener { dismiss() }
        binding.storyArt.setOnClickListener { showArtDialog() }
        binding.storyShare.setOnClickListener { share() }
        binding.storyGallery.setOnClickListener { saveToGallery() }
        TooltipCompat.setTooltipText(binding.storyGallery, binding.storyGallery.contentDescription)

        binding.storyCard.alpha = 0f
        setBusy(true)
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            usageArt = DotArt.find(DataStoreManager(context).settings.first().usageBackgroundArt)
            val content = withContext(Dispatchers.IO) { StoryCardContent.load(context, card) }
            binding.storyCard.content = content
            refreshOptions()
            showCard()
            artJob?.join()
            setBusy(false)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        shownArt = null
        _binding = null
    }

    private fun buildOptions() {
        val b = binding
        details.forEach { option -> b.storyDetails.addView(pill(option.label) { selectDetail(option) }) }
        Format.values().forEach { option -> b.storyFormats.addView(pill(option.label) { selectFormat(option) }) }
        StoryCardPalette.values().forEach { option ->
            b.storyColors.addView(View(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                contentDescription = getString(option.label)
                TooltipCompat.setTooltipText(this, contentDescription)
                setOnClickListener { selectPalette(option) }
            })
        }
        refreshOptions()
    }

    private fun pill(@StringRes label: Int, onClick: () -> Unit) = TextView(requireContext()).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginEnd = dp(6)
        }
        gravity = Gravity.CENTER
        setPadding(dp(13), 0, dp(13), 0)
        setText(label)
        textSize = 13f
        typeface = ResourcesCompat.getFont(requireContext(), R.font.inter)
        setOnClickListener { onClick() }
    }

    private fun refreshOptions() {
        val b = binding
        b.storyDetails.children.forEachIndexed { i, view -> markPill(view as TextView, details[i] == detail) }
        b.storyFormats.children.forEachIndexed { i, view -> markPill(view as TextView, Format.values()[i] == b.storyCard.format) }
        val palette = palette()
        b.storyColors.children.forEachIndexed { i, view ->
            val option = StoryCardPalette.values()[i]
            view.isSelected = option == palette
            val circle = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(option.paper)
                setStroke(dp(if (option == palette) 3 else 1), if (option == palette) Color.WHITE else 0x4DFFFFFF)
            }
            // The circle is smaller than the area that reacts to a finger.
            view.background = InsetDrawable(circle, dp(if (option == palette) 4 else 7))
        }
        b.storyArt.text = getString(art().title)
    }

    private fun markPill(pill: TextView, isPicked: Boolean) {
        pill.isSelected = isPicked
        pill.background = GradientDrawable().apply {
            cornerRadius = dp(100).toFloat()
            if (isPicked) setColor(0xFFF5F1E8.toInt()) else setStroke(dp(1), 0x4DFFFFFF)
        }
        pill.setTextColor(if (isPicked) 0xFF121212.toInt() else 0xCCFFFFFF.toInt())
    }

    private fun selectDetail(option: StoryCardDetail) {
        if (option == detail) return
        detail = option
        prefs().edit { putString(detailPref(), option.name) }
        tick()
        refreshOptions()
        scrollToDetail()
        showCard()
    }

    private fun scrollToDetail() {
        val scroller = binding.storyDetailScroller
        val pill = binding.storyDetails.getChildAt(details.indexOf(detail))
        scroller.smoothScrollTo(pill.left - (scroller.width - pill.width) / 2, 0)
    }

    private fun selectPalette(option: StoryCardPalette) {
        if (option == palette()) return
        prefs().edit { putString(palettePref(), option.name) }
        tick()
        refreshOptions()
        showCard()
    }

    private fun selectFormat(option: Format) {
        val storyCard = binding.storyCard
        if (option == storyCard.format) return
        prefs().edit { putString(PREF_FORMAT, option.name) }
        tick()
        TransitionManager.beginDelayedTransition(binding.storyContent, AutoTransition().setDuration(220))
        storyCard.format = option
        refreshOptions()
    }

    /** Fades the card over to the picked detail, color and art, once the art is ready. */
    private fun showCard() {
        val nextDetail = detail
        val nextPalette = palette()
        val nextArt = art()
        val context = requireContext().applicationContext
        artJob?.cancel()
        artJob = viewLifecycleOwner.lifecycleScope.launch {
            val isShown = nextArt == shownArt && nextPalette.hasLightInk == binding.storyCard.palette.hasLightInk
            val picture = if (isShown) binding.storyCard.art else withContext(Dispatchers.Default) {
                try {
                    nextArt.load(context, nextPalette.hasLightInk).apply { pose(ART_MOMENT) }
                } catch (e: OutOfMemoryError) {
                    Log.w("StoryCard", "Not enough memory for ${nextArt.id}", e)
                    null
                }
            }
            val view = binding.storyCard
            view.animate().cancel()
            if (view.alpha > 0f) {
                view.animate().alpha(0f).setDuration(FADE_OUT_MS).start()
                delay(FADE_OUT_MS)
            }
            view.detail = nextDetail
            view.palette = nextPalette
            view.art = picture
            shownArt = nextArt
            view.animate().alpha(1f).setDuration(220).start()
        }
    }

    private fun palette(): StoryCardPalette {
        val saved = prefs().getString(palettePref(), null)
        return StoryCardPalette.values().find { it.name == saved }
            ?: if (isFocus) StoryCardPalette.FOREST else StoryCardPalette.NIGHT
    }

    private fun art(): DotArt = prefs().getString(artPref(), null)?.let(DotArt::find)
        ?: if (isFocus) DotArt.LOTUS else usageArt ?: DotArt.SATURN

    private fun showArtDialog() {
        val arts = DotArt.values()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.usage_select_background_art)
            .setSingleChoiceItems(arts.map { getString(it.title) }.toTypedArray(), arts.indexOf(art())) { dialog, which ->
                prefs().edit { putString(artPref(), arts[which].id) }
                refreshOptions()
                showCard()
                dialog.dismiss()
            }
            .show()
    }

    /** Swiping the card goes to the next or previous detail. */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupSwipe() {
        val swipe = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (abs(velocityX) < abs(velocityY)) return false
                val step = if (velocityX < 0) 1 else -1
                details.getOrNull(details.indexOf(detail) + step)?.let(::selectDetail)
                return true
            }
        })
        binding.storyCardArea.setOnTouchListener { _, event -> swipe.onTouchEvent(event) }
    }

    private fun share() = withImage(R.string.focus_card_share_failed) { file ->
        FocusCardShare.send(
            this, file, isVideo = false,
            title = getString(R.string.story_card_share_title),
            text = getString(R.string.story_card_share_text, binding.storyCard.summary)
        )
    }

    private fun saveToGallery() {
        if (FocusCardGallery.needsPermission(requireContext())) {
            PermissionDisclosure.SAVE_TO_GALLERY.show(requireContext()) {
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            return
        }
        val context = requireContext().applicationContext
        withImage(R.string.focus_card_save_failed) { file ->
            withContext(Dispatchers.IO) { FocusCardGallery.save(context, file, isVideo = false, prefix = FILE_PREFIX) }
            Toast.makeText(context, R.string.focus_card_saved_gallery, Toast.LENGTH_SHORT).show()
        }
    }

    /** Draws the card at full size into a file, then runs [action] with it. */
    private fun withImage(@StringRes failure: Int, action: suspend (File) -> Unit) {
        val context = requireContext().applicationContext
        setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // A choice tapped just now may still be fading in. The image should show that one.
                artJob?.join()
                val view = binding.storyCard
                view.animate().cancel()
                view.alpha = 1f
                val image = view.render()
                val file = withContext(Dispatchers.IO) { write(context, image) }
                image.recycle()
                action(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
            } finally {
                setBusy(false)
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        val b = _binding ?: return
        b.storyShare.isEnabled = !busy
        b.storyGallery.isEnabled = !busy
    }

    private fun write(context: Context, image: Bitmap): File {
        val dir = File(context.cacheDir, "story_cards").apply { mkdirs() }
        // Only the newest card is kept. Its new name stops apps from showing an older one.
        dir.listFiles()?.forEach { it.delete() }
        return File(dir, "${FILE_PREFIX}_${System.currentTimeMillis()}.png").also { file ->
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun tick() = binding.storyCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    // Focus is something to be proud of and screen time often is not, so the two should never be mixed up.
    // Each has a look of its own, and what was picked for one is remembered apart from the other.
    private val isFocus get() = card.focus != null

    private fun detailPref() = if (isFocus) PREF_FOCUS_DETAIL else PREF_DETAIL
    private fun palettePref() = if (isFocus) PREF_FOCUS_PALETTE else PREF_PALETTE
    private fun artPref() = if (isFocus) PREF_FOCUS_ART else PREF_ART

    private fun prefs() = requireContext().getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "story_card"
        private const val PREF_DETAIL = "storyCardDetail"
        private const val PREF_FOCUS_DETAIL = "storyCardFocusDetail"
        private const val PREF_FORMAT = "storyCardFormat"
        private const val PREF_PALETTE = "storyCardPalette"
        private const val PREF_FOCUS_PALETTE = "storyCardFocusPalette"
        private const val PREF_ART = "storyCardArt"
        private const val PREF_FOCUS_ART = "storyCardFocusArt"
        private const val FADE_OUT_MS = 110L
        private const val FILE_PREFIX = "curbox_story"

        /** The moment of the moving art that the card holds still, in seconds. */
        private const val ART_MOMENT = 2.4f

        fun show(manager: FragmentManager, card: StoryCard) {
            // A second tap before the card opens should not open another one.
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            StoryCardDialog().apply { arguments = card.toBundle() }.showNow(manager, TAG)
        }
    }
}
