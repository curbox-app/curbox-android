package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.Manifest
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.widget.ImageView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.InputStream
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.appcompat.widget.TooltipCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.annotation.DrawableRes
import androidx.core.widget.TextViewCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.DonationPrompt
import neth.iecal.curbox.databinding.DialogFocusAchievementBinding
import neth.iecal.curbox.services.FocusBeatsService
import neth.iecal.curbox.services.FocusBeatsStyle
import neth.iecal.curbox.ui.PermissionDisclosure
import java.io.File

/** Celebrates a finished focus session with a card the user can share to stories or chats. */
class FocusAchievementDialog : DialogFragment() {

    private var _binding: DialogFocusAchievementBinding? = null
    private val binding get() = _binding!!

    private lateinit var achievement: FocusAchievement
    private var themeIndex = 0
    private val themes = FocusAchievementCardView.Theme.values().toList()
    private val formats = FocusAchievementCardView.Format.values().toList()
    private var format = FocusAchievementCardView.Format.STORY
    private var revealAnimator: ValueAnimator? = null
    private var timelapseFrames: List<FocusTimelapse.Frame>? = null
    private var timelapseTimeline: FocusTimelapse.Timeline? = null

    /** How long the timelapse video is, in seconds. */
    private var videoSeconds = FocusTimelapse.DEFAULT_SECONDS

    /** The focus beats under the timelapse video, or null for none. */
    private var musicStyle: FocusBeatsStyle? = null

    /** The music last made for the video. It is made again when the length or style changes. */
    private var music: TimelapseMusic? = null
    private var musicJob: Job? = null

    /**
     * The card plays its music out loud. Only after the user picks music, and only while the options are open,
     * so finishing a session never suddenly makes sound.
     */
    private var previewSound = false
    private var musicPreview: TimelapseMusicPreview? = null

    /** Changes when the length or music does, so the playing timelapse starts over with them. */
    private var playbackVersion = 0

    /** Counts the photos the user added, so a file made with an older photo is not used again. */
    private var photoVersion = 0

    /** The user chose the timelapse as the picture for the photo themes. */
    private var photoUsesTimelapse = false

    /** The plain themes show the photo or timelapse behind them. */
    private var backgroundEnabled = false

    /** The picker was opened to choose a background for a plain theme. */
    private var pendingBackground = false

    /** The theme options are showing. They stay hidden until the edit button is pressed. */
    private var isEditing = false

    /** Saved to Curbox, so the Save button is done. */
    private var savedToActivity = false

    /** Saved to Curbox or the gallery, so closing does not need to warn about losing the timelapse. */
    private var isKept = false

    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) saveToGallery() else Toast.makeText(requireContext(), R.string.focus_card_storage_denied, Toast.LENGTH_SHORT).show()
    }

    /** A photo theme the user picked before adding a photo. It applies once the photo loads. */
    private var pendingPhotoTheme = -1

    private val photoFile get() = File(requireContext().filesDir, PHOTO_FILE)
    private val captureFile get() = File(File(requireContext().cacheDir, "focus_photos").apply { mkdirs() }, "capture.jpg")

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else Toast.makeText(requireContext(), R.string.focus_card_camera_denied, Toast.LENGTH_SHORT).show()
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) importPhoto { captureFile.inputStream() } else clearPendingImageChoice()
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            importPhoto { requireContext().contentResolver.openInputStream(uri) ?: error("Photo could not be opened") }
        } else {
            clearPendingImageChoice()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_Curbox_AchievementDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogFocusAchievementBinding.inflate(inflater, container, false)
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
        achievement = FocusAchievement.fromBundle(requireArguments())
        pendingPhotoTheme = savedInstanceState?.getInt(STATE_PENDING_PHOTO, -1) ?: -1
        val restoredTheme = savedInstanceState?.getString(STATE_THEME)
        photoUsesTimelapse = savedInstanceState?.getBoolean(STATE_PHOTO_TIMELAPSE) ?: false
        themeIndex = themes.indexOfFirst { it.name == restoredTheme }.takeIf { it >= 0 } ?: savedThemeIndex()

        ViewCompat.setOnApplyWindowInsetsListener(binding.achievementContent) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val base = (20 * resources.displayMetrics.density).toInt()
            v.setPadding(base + bars.left, base / 2 + bars.top, base + bars.right, base / 2 + bars.bottom)
            insets
        }

        format = formats.find { it.name == (savedInstanceState?.getString(STATE_FORMAT) ?: prefs().getString(PREF_FORMAT, null)) }
            ?: FocusAchievementCardView.Format.STORY
        binding.achievementCard.format = format
        binding.achievementCard.bind(achievement)
        binding.achievementCard.theme = themes[themeIndex]
        binding.achievementCard.photoUsesTimelapse = photoUsesTimelapse
        backgroundEnabled = savedInstanceState?.getBoolean(STATE_BACKGROUND) ?: false
        binding.achievementCard.backgroundEnabled = backgroundEnabled
        // The length picked before focus, which the photos were taken for.
        videoSeconds = savedInstanceState?.getInt(STATE_LENGTH)?.takeIf { it in FocusTimelapse.LENGTHS }
            ?: FocusTimelapse.chosenSeconds(requireContext())
        musicStyle = if (savedInstanceState != null) {
            styleNamed(savedInstanceState.getString(STATE_MUSIC))
        } else {
            savedMusic()
        }
        musicPreview = TimelapseMusicPreview(requireContext()) { previewSound = false }
        buildSwatches()
        buildFormatOptions()
        buildLengthOptions()
        buildMusicOptions()
        setupImageGestures()
        binding.achievementCard.imagePanX = savedInstanceState?.getFloat(STATE_PAN_X) ?: 0f
        binding.achievementCard.imagePanY = savedInstanceState?.getFloat(STATE_PAN_Y) ?: 0f
        binding.achievementCard.imageZoom = savedInstanceState?.getFloat(STATE_ZOOM) ?: 1f
        binding.achievementCard.timelapseRotation = savedInstanceState?.getInt(STATE_ROTATION) ?: 0
        if (photoFile.exists()) loadSavedPhoto()

        photoVersion = savedInstanceState?.getInt(STATE_PHOTO_VERSION) ?: 0
        savedToActivity = savedInstanceState?.getBoolean(STATE_SAVED) ?: false
        isKept = savedInstanceState?.getBoolean(STATE_KEPT) ?: false
        binding.achievementEdit.setOnClickListener { setEditing(!isEditing) }
        TooltipCompat.setTooltipText(binding.achievementEdit, getString(R.string.focus_card_edit))
        setEditing(savedInstanceState?.getBoolean(STATE_EDITING) ?: false, animate = false)
        binding.achievementClose.setOnClickListener { close() }
        binding.achievementShare.setOnClickListener { share() }
        binding.achievementSave.setOnClickListener { saveToActivity() }
        binding.achievementGallery.setOnClickListener { saveToGallery() }
        TooltipCompat.setTooltipText(binding.achievementSave, getString(R.string.focus_card_save))
        TooltipCompat.setTooltipText(binding.achievementGallery, getString(R.string.focus_card_save_gallery))
        binding.achievementSave.isEnabled = !savedToActivity
        binding.achievementCancel.setOnClickListener { FocusCardMaker.cancel() }
        (dialog as? ComponentDialog)?.onBackPressedDispatcher?.addCallback(viewLifecycleOwner) { close() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { FocusCardMaker.watch(::showStatus) }
        }
        TooltipCompat.setTooltipText(binding.achievementPhoto, binding.achievementPhoto.contentDescription)
        binding.achievementPhoto.setOnClickListener {
            showPhotoChooser(forBackground = !themes[themeIndex].usesPhoto)
        }

        if (savedInstanceState == null) playEntrance() else binding.achievementCard.reveal = 1f
        loadTimelapse(isFresh = savedInstanceState == null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_THEME, themes[themeIndex].name)
        outState.putInt(STATE_PENDING_PHOTO, pendingPhotoTheme)
        outState.putBoolean(STATE_PHOTO_TIMELAPSE, photoUsesTimelapse)
        outState.putBoolean(STATE_SAVED, savedToActivity)
        outState.putInt(STATE_PHOTO_VERSION, photoVersion)
        outState.putBoolean(STATE_KEPT, isKept)
        outState.putBoolean(STATE_BACKGROUND, backgroundEnabled)
        outState.putBoolean(STATE_EDITING, isEditing)
        outState.putString(STATE_FORMAT, format.name)
        outState.putInt(STATE_LENGTH, videoSeconds)
        outState.putString(STATE_MUSIC, musicStyle?.name ?: MUSIC_NONE)
        _binding?.achievementCard?.let {
            outState.putFloat(STATE_PAN_X, it.imagePanX)
            outState.putFloat(STATE_PAN_Y, it.imagePanY)
            outState.putFloat(STATE_ZOOM, it.imageZoom)
            outState.putInt(STATE_ROTATION, it.timelapseRotation)
        }
    }

    override fun onDestroyView() {
        revealAnimator?.cancel()
        musicPreview?.release()
        musicPreview = null
        super.onDestroyView()
        _binding = null
    }

    // The card cannot come back once dismissed, so its photos go. A rotation also lands here, and keeps them.
    // A video still being made keeps them until it is done.
    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (activity?.isChangingConfigurations == true || !::achievement.isInitialized) return
        val context = context?.applicationContext ?: return
        FocusCardMaker.cardClosed(context, achievement.endMs, clearTimelapse = timelapseFrames != null)
        activity?.let { DonationPrompt.maybeAskAfterFocus(it, achievement.focusMs) }
    }

    private fun loadTimelapse(isFresh: Boolean) {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val frames = FocusTimelapse.awaitFor(context, achievement) ?: return@launch
            val timeline = FocusTimelapse.timelineFor(context, frames)
            timelapseTimeline = timeline
            timelapseFrames = frames
            binding.achievementCard.hasBreaks = timeline.includesBreaks
            refreshRotateOption()
            refreshVideoOptions()
            // Every card uses the timelapse, Mono and Ink as their background. A photo picked later still replaces it,
            // and after a rotation the user's last choice is kept.
            if (isFresh) {
                setPhotoUsesTimelapse(true)
                setBackgroundEnabled(true)
                // The card opened before the timelapse was ready, so a photo theme was not usable yet.
                val wanted = savedThemeIndex()
                if (wanted != themeIndex) {
                    themeIndex = wanted
                    binding.achievementCard.theme = themes[wanted]
                    refreshSwatches(animate = false)
                }
            }
            playTimelapse(frames, timeline)
        }
    }

    /**
     * Loops the photos on the card at video speed, the same way the shared video plays them.
     * While the user picks music, it plays from the start of each loop.
     */
    private fun playTimelapse(frames: List<FocusTimelapse.Frame>, timeline: FocusTimelapse.Timeline) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var version = playbackVersion
                var player = FocusTimelapse.FramePlayer(frames, timeline, videoSeconds)
                var position = 0
                var loopStart = 0L
                try {
                    while (true) {
                        val card = _binding?.achievementCard ?: return@repeatOnLifecycle
                        if (!card.isAnimated) {
                            musicPreview?.stop()
                            position = 0
                            delay(IDLE_CHECK_MS)
                            continue
                        }
                        if (version != playbackVersion) {
                            version = playbackVersion
                            player = FocusTimelapse.FramePlayer(frames, timeline, videoSeconds)
                            position = 0
                        }
                        if (position == 0) {
                            loopStart = SystemClock.uptimeMillis()
                            val sound = previewMusic()
                            if (sound != null) musicPreview?.playFromStart(sound) else musicPreview?.stop()
                        }
                        val shot = withContext(Dispatchers.IO) { runCatching { player.shotAt(position) }.getOrNull() }
                        if (shot != null) _binding?.achievementCard?.showShot(shot)
                        position++
                        // Each frame is timed from the start of the loop, so the picture stays in step with the music.
                        val nextAt = loopStart + position * 1000L / FocusTimelapse.FPS
                        if (position >= player.frameCount) position = 0
                        delay(nextAt - SystemClock.uptimeMillis())
                    }
                } finally {
                    musicPreview?.stop()
                }
            }
        }
    }

    /** The music to play on the card right now, once it is made for the chosen style and length. */
    private fun previewMusic(): TimelapseMusic? =
        music?.takeIf { previewSound && it.style == musicStyle && it.seconds == videoSeconds }

    /** The music for the chosen style and length, made the first time it is needed. */
    private suspend fun currentMusic(): TimelapseMusic? {
        val style = musicStyle ?: return null
        val seconds = videoSeconds
        music?.takeIf { it.style == style && it.seconds == seconds }?.let { return it }
        // Seeded by the session, so the same choice always gives this card the same tune.
        val made = withContext(Dispatchers.Default) { TimelapseMusic.render(style, seconds, achievement.endMs) }
        music = made
        return made
    }

    /** Starts the timelapse over with the chosen length and music, once the music is made. */
    private fun restartPlayback() {
        musicJob?.cancel()
        musicPreview?.stop()
        val context = requireContext().applicationContext
        musicJob = viewLifecycleOwner.lifecycleScope.launch {
            if (previewSound) {
                try {
                    currentMusic()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CrashLogger(context).logNonFatalError(e)
                }
            }
            playbackVersion++
        }
    }

    private fun playEntrance() {
        val b = binding
        val card = b.achievementCard
        val density = resources.displayMetrics.density
        card.reveal = 0f
        card.alpha = 0f
        card.scaleX = 0.94f
        card.scaleY = 0.94f
        card.translationY = 24 * density
        card.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setStartDelay(80)
            .setDuration(520)
            .setInterpolator(DecelerateInterpolator(2f))
            .withStartAction {
                val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.VIRTUAL_KEY
                }
                card.performHapticFeedback(feedback)
            }
            .start()

        revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            startDelay = 300
            interpolator = LinearInterpolator()
            addUpdateListener { _binding?.achievementCard?.reveal = it.animatedValue as Float }
            start()
        }

        listOf(b.achievementHeader, b.achievementEdit, b.achievementPhoto, b.achievementSwatchScroller, b.achievementThemeRow, b.achievementActions)
            .forEachIndexed { index, item ->
                item.alpha = 0f
                item.translationY = 16 * density
                item.animate()
                    .alpha(1f).translationY(0f)
                    .setStartDelay(300L + index * 70L)
                    .setDuration(420)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
    }

    /** Shows or hides the theme swatches and the photo button, so the card stays clean until the user wants to change it. */
    private fun setEditing(editing: Boolean, animate: Boolean = true) {
        isEditing = editing
        val b = binding
        if (animate) TransitionManager.beginDelayedTransition(b.achievementContent, AutoTransition().setDuration(EDIT_TRANSITION_MS))
        val visibility = if (editing) View.VISIBLE else View.GONE
        b.achievementSwatchScroller.visibility = visibility
        b.achievementThemeRow.visibility = visibility
        b.achievementFormatRow.visibility = visibility
        refreshVideoOptions()
        b.achievementEdit.imageTintList = ColorStateList.valueOf(if (editing) Color.WHITE else 0xB3FFFFFF.toInt())
        if (editing) refreshSwatches(animate = false)
        if (!editing) stopPreviewSound()
    }

    private fun stopPreviewSound() {
        previewSound = false
        musicPreview?.stop()
    }

    // The length and music only change a timelapse video, so they wait until one has loaded.
    private fun refreshVideoOptions() {
        val b = _binding ?: return
        val visibility = if (isEditing && timelapseFrames != null) View.VISIBLE else View.GONE
        b.achievementLengthRow.visibility = visibility
        b.achievementMusicScroller.visibility = visibility
        if (visibility == View.VISIBLE) scrollToSelectedMusic()
    }

    /** Pills for the social media sizes, so the card and its video fit where they will be posted. */
    private fun buildFormatOptions() {
        val row = binding.achievementFormatRow
        row.removeAllViews()
        val density = resources.displayMetrics.density
        formats.forEach { option ->
            row.addView(newPill(getString(option.label)) { selectFormat(option) })
        }
        val size = (30 * density).toInt()
        val rotate = ImageView(requireContext()).apply {
            id = R.id.achievement_rotate
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins((8 * density).toInt(), 0, (4 * density).toInt(), 0)
            }
            val inset = (6 * density).toInt()
            setPadding(inset, inset, inset, inset)
            setImageResource(R.drawable.ic_rotate_right_24)
            imageTintList = ColorStateList.valueOf(0xCCFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke((1 * density).toInt(), 0x4DFFFFFF)
            }
            contentDescription = getString(R.string.focus_card_rotate)
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { rotateTimelapse() }
        }
        row.addView(rotate)
        refreshFormatOptions()
        refreshRotateOption()
    }

    // Only a timelapse can be turned, so the button waits until one has loaded.
    private fun refreshRotateOption() {
        val rotate = _binding?.achievementFormatRow?.findViewById<View>(R.id.achievement_rotate) ?: return
        rotate.visibility = if (timelapseFrames != null) View.VISIBLE else View.GONE
    }

    /** Turns the timelapse a quarter turn clockwise, for a phone that recorded on its side. */
    private fun rotateTimelapse() {
        val card = binding.achievementCard
        card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        // The old position meant a different part of the picture once turned, so it starts centered again.
        card.imagePanX = 0f
        card.imagePanY = 0f
        card.timelapseRotation += 90
    }

    private fun refreshFormatOptions() {
        val row = _binding?.achievementFormatRow ?: return
        formats.forEachIndexed { i, option ->
            (row.getChildAt(i) as? TextView)?.let { paintPill(it, selected = option == format) }
        }
    }

    /** A rounded choice for the rows under the card. [icon] shows before the text. */
    private fun newPill(text: String, @DrawableRes icon: Int? = null, onClick: () -> Unit): TextView {
        val density = resources.displayMetrics.density
        return TextView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (30 * density).toInt()
            ).apply { setMargins((4 * density).toInt(), 0, (4 * density).toInt(), 0) }
            gravity = android.view.Gravity.CENTER
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            this.text = text
            textSize = 13f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(requireContext(), R.font.inter)
            if (icon != null) {
                val drawable = ContextCompat.getDrawable(requireContext(), icon)?.mutate()
                val side = (16 * density).toInt()
                drawable?.setBounds(0, 0, side, side)
                setCompoundDrawablesRelative(drawable, null, null, null)
                compoundDrawablePadding = (6 * density).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun paintPill(pill: TextView, selected: Boolean) {
        val density = resources.displayMetrics.density
        pill.background = GradientDrawable().apply {
            cornerRadius = 100 * density
            if (selected) setColor(0xFFF5F1E8.toInt()) else setStroke((1 * density).toInt(), 0x4DFFFFFF)
        }
        val color = if (selected) 0xFF121212.toInt() else 0xCCFFFFFF.toInt()
        pill.setTextColor(color)
        TextViewCompat.setCompoundDrawableTintList(pill, ColorStateList.valueOf(color))
    }

    /** Pills for how long the timelapse video is. */
    private fun buildLengthOptions() {
        val row = binding.achievementLengthRow
        row.removeAllViews()
        FocusTimelapse.LENGTHS.forEach { seconds ->
            val pill = newPill(getString(R.string.focus_card_length, seconds)) { selectLength(seconds) }
            pill.contentDescription = getString(R.string.focus_card_length_description, seconds)
            row.addView(pill)
        }
        refreshLengthOptions()
    }

    private fun refreshLengthOptions() {
        val row = _binding?.achievementLengthRow ?: return
        FocusTimelapse.LENGTHS.forEachIndexed { i, seconds ->
            (row.getChildAt(i) as? TextView)?.let { paintPill(it, selected = seconds == videoSeconds) }
        }
    }

    private fun selectLength(seconds: Int) {
        if (seconds == videoSeconds) return
        videoSeconds = seconds
        FocusTimelapse.saveSeconds(requireContext(), seconds)
        binding.achievementCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        refreshLengthOptions()
        restartPlayback()
    }

    /** Pills for the music under the timelapse video: none, or any focus beats style. */
    private fun buildMusicOptions() {
        val row = binding.achievementMusic
        row.removeAllViews()
        row.addView(newPill(getString(R.string.focus_card_music_none)) { selectMusic(null) })
        FocusBeatsStyle.values().forEach { style ->
            row.addView(newPill(getString(FocusBeatsService.labelOf(style)), FocusBeatsService.iconOf(style)) { selectMusic(style) })
        }
        refreshMusicOptions()
    }

    private fun refreshMusicOptions() {
        val row = _binding?.achievementMusic ?: return
        for (i in 0 until row.childCount) {
            val style = if (i == 0) null else FocusBeatsStyle.values()[i - 1]
            (row.getChildAt(i) as? TextView)?.let { paintPill(it, selected = style == musicStyle) }
        }
    }

    private fun scrollToSelectedMusic() {
        val index = musicStyle?.let { it.ordinal + 1 } ?: 0
        binding.achievementMusicScroller.post {
            val scroller = _binding?.achievementMusicScroller ?: return@post
            val selected = _binding?.achievementMusic?.getChildAt(index) ?: return@post
            scroller.smoothScrollTo(selected.left - (scroller.width - selected.width) / 2, 0)
        }
    }

    /** Picks the music and plays it on the card, so the user hears each style while choosing. */
    private fun selectMusic(style: FocusBeatsStyle?) {
        val wasPlaying = previewSound
        previewSound = style != null
        // Tapping the picked style again plays it when it was quiet.
        if (style == musicStyle && (style == null || wasPlaying)) return
        binding.achievementCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        musicStyle = style
        prefs().edit().putString(PREF_MUSIC, style?.name ?: MUSIC_NONE).apply()
        refreshMusicOptions()
        if (style != null) {
            restartPlayback()
        } else {
            musicJob?.cancel()
            musicPreview?.stop()
        }
    }

    private fun styleNamed(name: String?): FocusBeatsStyle? = FocusBeatsStyle.values().firstOrNull { it.name == name }

    /** The music last picked for a card. Before any is picked, the beats the user plays during focus. */
    private fun savedMusic(): FocusBeatsStyle? {
        val saved = prefs().getString(PREF_MUSIC, null) ?: run {
            val context = requireContext()
            return if (FocusBeatsService.isEnabled(context)) FocusBeatsService.chosenStyle(context) else null
        }
        return styleNamed(saved)
    }

    private fun selectFormat(option: FocusAchievementCardView.Format) {
        if (option == format) return
        format = option
        prefs().edit().putString(PREF_FORMAT, option.name).apply()
        binding.achievementCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        TransitionManager.beginDelayedTransition(binding.achievementContent, AutoTransition().setDuration(EDIT_TRANSITION_MS))
        binding.achievementCard.format = option
        refreshFormatOptions()
    }

    private fun buildSwatches() {
        val row = binding.achievementSwatches
        row.removeAllViews()
        val density = resources.displayMetrics.density
        val size = (30 * density).toInt()
        val margin = (6 * density).toInt()
        themes.forEachIndexed { index, theme ->
            val swatch = ImageView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { setMargins(margin, 0, margin, 0) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.background)
                }
                if (theme.usesPhoto) {
                    val padding = (7 * density).toInt()
                    setPadding(padding, padding, padding, padding)
                    setImageResource(R.drawable.ic_photo_camera_24)
                    val isLight = ColorUtils.calculateLuminance(theme.background) > 0.5
                    imageTintList = ColorStateList.valueOf(if (isLight) 0xFF222222.toInt() else Color.WHITE)
                }
                contentDescription = getString(theme.label)
                setOnClickListener { selectTheme(index) }
            }
            row.addView(swatch)
        }
        refreshSwatches(animate = false)
    }

    private fun refreshSwatches(animate: Boolean) {
        val density = resources.displayMetrics.density
        val theme = themes[themeIndex]
        binding.achievementThemeName.setText(theme.label)
        refreshImageButton()
        for (i in 0 until binding.achievementSwatches.childCount) {
            val swatch = binding.achievementSwatches.getChildAt(i)
            val selected = i == themeIndex
            (swatch.background as GradientDrawable).setStroke(
                (2 * density).toInt(),
                if (selected) Color.WHITE else 0x33FFFFFF
            )
            val scale = if (selected) 1.15f else 0.9f
            if (animate) {
                swatch.animate().scaleX(scale).scaleY(scale).setDuration(200).start()
            } else {
                swatch.scaleX = scale
                swatch.scaleY = scale
            }
        }
        binding.achievementSwatches.getChildAt(themeIndex)?.let { selected ->
            binding.achievementSwatchScroller.post {
                val scroller = _binding?.achievementSwatchScroller ?: return@post
                scroller.smoothScrollTo(selected.left - (scroller.width - selected.width) / 2, 0)
            }
        }
    }

    private fun selectTheme(index: Int) {
        val theme = themes[index]
        if (index == themeIndex) {
            if (theme.usesPhoto) showPhotoChooser()
            return
        }
        if (theme.usesPhoto && !hasImage()) {
            pendingPhotoTheme = index
            showPhotoChooser()
            return
        }
        applyTheme(index)
    }

    private fun applyTheme(index: Int) {
        themeIndex = index
        prefs().edit().putString(PREF_THEME, themes[index].name).apply()
        binding.achievementCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        refreshSwatches(animate = true)
        val card = binding.achievementCard
        card.animate().cancel()
        card.animate().alpha(0f).setDuration(110).withEndAction {
            card.theme = themes[index]
            card.animate().alpha(1f).setDuration(220).start()
        }.start()
    }

    private fun savedThemeIndex(): Int {
        val saved = themes.find { it.name == prefs().getString(PREF_THEME, null) }
            ?: FocusAchievementCardView.Theme.PHOTO
        val usable = if (saved.usesPhoto && !hasImage()) FocusAchievementCardView.Theme.MONO else saved
        return themes.indexOf(usable)
    }

    private fun hasImage() = photoFile.exists() || photoUsesTimelapse

    /** The camera button on the card. Plain themes use it to add or change their background. */
    private fun refreshImageButton() {
        val b = _binding ?: return
        val theme = themes[themeIndex]
        val label = getString(
            when {
                theme.usesPhoto -> R.string.focus_card_photo_change
                backgroundEnabled -> R.string.focus_card_background_change
                else -> R.string.focus_card_background_add
            }
        )
        b.achievementPhoto.contentDescription = label
        TooltipCompat.setTooltipText(b.achievementPhoto, label)
    }

    /** With [forBackground], the choice becomes the background of the plain themes. */
    private fun showPhotoChooser(forBackground: Boolean = false) {
        val options = mutableListOf(R.string.focus_card_photo_take, R.string.focus_card_photo_pick)
        if (timelapseFrames != null) options.add(0, R.string.focus_card_photo_timelapse)
        if (forBackground && backgroundEnabled) options.add(R.string.focus_card_background_none)
        pendingBackground = forBackground
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (forBackground) R.string.focus_card_background_title else R.string.focus_card_photo_title)
            .setItems(options.map { getString(it) }.toTypedArray()) { _, which ->
                when (options[which]) {
                    R.string.focus_card_photo_timelapse -> useTimelapseAsPhoto()
                    R.string.focus_card_photo_take -> openCamera()
                    R.string.focus_card_background_none -> {
                        pendingBackground = false
                        setBackgroundEnabled(false)
                    }
                    else -> pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
            .setOnCancelListener {
                pendingPhotoTheme = -1
                pendingBackground = false
            }
            .show()
    }

    private fun useTimelapseAsPhoto() {
        setPhotoUsesTimelapse(true)
        applyPendingImageChoice()
    }

    /** After a photo or the timelapse is picked, applies the theme or background it was picked for. */
    private fun applyPendingImageChoice() {
        if (pendingPhotoTheme >= 0) applyTheme(pendingPhotoTheme)
        if (pendingBackground) setBackgroundEnabled(true)
        pendingPhotoTheme = -1
        pendingBackground = false
    }

    private fun clearPendingImageChoice() {
        pendingPhotoTheme = -1
        pendingBackground = false
    }

    private fun setBackgroundEnabled(enabled: Boolean) {
        backgroundEnabled = enabled
        binding.achievementCard.backgroundEnabled = enabled
        refreshImageButton()
    }

    private fun setPhotoUsesTimelapse(enabled: Boolean) {
        photoUsesTimelapse = enabled
        binding.achievementCard.photoUsesTimelapse = enabled
    }

    private fun openCamera() {
        // A library declares the camera permission, so the system camera needs it granted too.
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        } else {
            PermissionDisclosure.CAMERA_PHOTO.show(requireContext(), onCancel = ::clearPendingImageChoice) {
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun launchCamera() {
        try {
            val uri = FileProvider.getUriForFile(requireContext(), "${BuildConfig.APPLICATION_ID}.provider", captureFile)
            takePicture.launch(uri)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.focus_card_photo_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun importPhoto(open: () -> InputStream) {
        val context = requireContext().applicationContext
        val target = photoFile
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    open().use { input -> target.outputStream().use { input.copyTo(it) } }
                    decodePhoto(target)
                } ?: error("Photo could not be decoded")
                binding.achievementCard.photo = bitmap
                photoVersion++
                setPhotoUsesTimelapse(false)
                applyPendingImageChoice()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_photo_failed, Toast.LENGTH_SHORT).show()
            } finally {
                pendingPhotoTheme = -1
                pendingBackground = false
            }
        }
    }

    private fun loadSavedPhoto() {
        val file = photoFile
        viewLifecycleOwner.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { decodePhoto(file) }.getOrNull() }
            _binding?.achievementCard?.photo = bitmap
        }
    }

    /** Drag to move the picture inside the card and pinch to zoom it, like cropping a photo. */
    private fun setupImageGestures() {
        val card = binding.achievementCard
        val pinch = ScaleGestureDetector(requireContext(), object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                card.zoomBy(detector.scaleFactor)
                return true
            }
        })
        val drag = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                card.panBy(-distanceX, -distanceY)
                return true
            }
        })
        card.setOnTouchListener { v, event ->
            if (isLocked) return@setOnTouchListener true
            if (card.showsImage) v.parent?.requestDisallowInterceptTouchEvent(true)
            pinch.onTouchEvent(event)
            val handled = if (pinch.isInProgress) true else drag.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !handled) v.performClick()
            true
        }
    }

    /** Everything about the card that changes its finished file, so a file already made can be used again. */
    private fun currentLook(): FocusCardMaker.Look {
        val card = binding.achievementCard
        val isVideo = card.isAnimated && timelapseFrames != null && timelapseTimeline != null
        return FocusCardMaker.Look(
            sessionEnd = achievement.endMs,
            theme = card.theme,
            format = card.format,
            panX = card.imagePanX,
            panY = card.imagePanY,
            zoom = card.imageZoom,
            rotation = card.timelapseRotation,
            photoUsesTimelapse = photoUsesTimelapse,
            backgroundEnabled = backgroundEnabled,
            photoVersion = photoVersion,
            isVideo = isVideo,
            seconds = if (isVideo) videoSeconds else 0,
            music = if (isVideo) musicStyle else null
        )
    }

    private fun recipeFor(look: FocusCardMaker.Look): FocusCardMaker.Recipe {
        val card = binding.achievementCard
        val preview = card.renderStory()
        val frames = timelapseFrames
        val timeline = timelapseTimeline
        if (!look.isVideo || frames == null || timeline == null) {
            return FocusCardMaker.Recipe(look, achievement, preview, video = null)
        }
        // A separate card off screen, so the preview keeps playing while the video is drawn. It keeps this
        // screen's language without holding on to the screen, since the video can outlive it.
        val exportContext = requireContext().applicationContext.createConfigurationContext(resources.configuration)
        val exportCard = FocusAchievementCardView(exportContext).apply {
            bind(achievement)
            theme = card.theme
            format = card.format
            imagePanX = card.imagePanX
            imagePanY = card.imagePanY
            imageZoom = card.imageZoom
            timelapseRotation = card.timelapseRotation
            photoUsesTimelapse = this@FocusAchievementDialog.photoUsesTimelapse
            backgroundEnabled = this@FocusAchievementDialog.backgroundEnabled
            photo = card.photo
            hasBreaks = timeline.includesBreaks
        }
        val sound = music?.takeIf { it.style == look.music && it.seconds == look.seconds }
        return FocusCardMaker.Recipe(look, achievement, preview, FocusCardMaker.Video(exportCard, frames, timeline, sound))
    }

    /** Shares or saves the card. A file made for this same look is used again, so only a changed card is made twice. */
    private fun runAction(action: FocusCardMaker.Action) {
        // The user is done picking, and the share screen should not play over the music.
        stopPreviewSound()
        val context = requireContext()
        val look = currentLook()
        if (FocusCardMaker.runIfMade(context, action, look)) return
        try {
            FocusCardMaker.make(context, action, recipeFor(look))
        } catch (e: Exception) {
            CrashLogger(context).logNonFatalError(e)
            val failure = if (action == FocusCardMaker.Action.SHARE) R.string.focus_card_share_failed else R.string.focus_card_save_failed
            Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
        }
    }

    /** The card is drawn as it was when its video started, so it cannot change until the video is done. */
    private var isLocked = false

    private fun showStatus(status: FocusCardMaker.Status) {
        val b = _binding ?: return
        val isMine = status.look?.sessionEnd == achievement.endMs
        if (!isMine) return
        if (FocusCardMaker.Action.SAVE in status.done) {
            savedToActivity = true
            isKept = true
        }
        if (FocusCardMaker.Action.GALLERY in status.done) isKept = true

        val makingVideo = status.isMaking && status.look?.isVideo == true
        val progress = b.achievementProgress
        if (makingVideo != (progress.visibility == View.VISIBLE)) {
            TransitionManager.beginDelayedTransition(b.achievementContent, AutoTransition().setDuration(EDIT_TRANSITION_MS))
            if (makingVideo) b.achievementProgressBar.setProgressCompat(0, false)
            progress.visibility = if (makingVideo) View.VISIBLE else View.GONE
        }
        if (makingVideo) {
            b.achievementProgressBar.setProgressCompat(status.percent, true)
            b.achievementProgressPercent.text = getString(R.string.focus_card_percent, status.percent)
        }

        isLocked = makingVideo
        if (isLocked && isEditing) setEditing(false)
        listOf(b.achievementEdit, b.achievementPhoto).forEach {
            it.isEnabled = !isLocked
            it.alpha = if (isLocked) LOCKED_ALPHA else 1f
        }
        // An action already on its way waits for the video instead of starting it again.
        val pending = status.pending
        b.achievementShare.isEnabled = FocusCardMaker.Action.SHARE !in pending
        b.achievementShare.alpha = if (FocusCardMaker.Action.SHARE in pending) LOCKED_ALPHA else 1f
        b.achievementSave.isEnabled = FocusCardMaker.Action.SAVE !in pending && !savedToActivity
        b.achievementSave.alpha = if (FocusCardMaker.Action.SAVE in pending) LOCKED_ALPHA else 1f
        b.achievementGallery.isEnabled = FocusCardMaker.Action.GALLERY !in pending
        b.achievementGallery.alpha = if (FocusCardMaker.Action.GALLERY in pending) LOCKED_ALPHA else 1f

        if (status.shareWaiting) {
            val shared = FocusCardMaker.takeShare() ?: return
            try {
                FocusCardShare.send(this, shared.file, shared.isVideo, shared.focusMs)
            } catch (e: Exception) {
                CrashLogger(requireContext()).logNonFatalError(e)
                Toast.makeText(requireContext(), R.string.focus_card_share_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun share() = runAction(FocusCardMaker.Action.SHARE)

    private fun saveToActivity() = runAction(FocusCardMaker.Action.SAVE)

    private fun saveToGallery() {
        if (FocusCardGallery.needsPermission(requireContext())) {
            PermissionDisclosure.SAVE_TO_GALLERY.show(requireContext()) {
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            return
        }
        runAction(FocusCardMaker.Action.GALLERY)
    }

    /** A timelapse is deleted when the card closes, so leaving without saving it asks first. */
    private fun close() {
        // A save on its way finishes after the card closes.
        val pending = FocusCardMaker.status.value.takeIf { it.look?.sessionEnd == achievement.endMs }?.pending.orEmpty()
        val willKeep = FocusCardMaker.Action.SAVE in pending || FocusCardMaker.Action.GALLERY in pending
        if (timelapseFrames == null || isKept || willKeep) {
            dismiss()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.focus_card_leave_title)
            .setMessage(R.string.focus_card_leave_message)
            .setPositiveButton(R.string.focus_card_leave_save) { _, _ ->
                // Saving goes on after the card closes, so the user does not wait for the video.
                if (_binding == null) return@setPositiveButton
                saveToActivity()
                dismiss()
            }
            .setNegativeButton(R.string.focus_card_leave_discard) { _, _ -> dismiss() }
            .show()
    }

    private fun prefs() = requireContext().getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)

    companion object {
        const val TAG = "focus_achievement"
        private const val STATE_THEME = "theme"
        private const val STATE_PENDING_PHOTO = "pending_photo"
        private const val STATE_PHOTO_TIMELAPSE = "photo_timelapse"
        private const val STATE_SAVED = "saved"
        private const val STATE_PHOTO_VERSION = "photo_version"
        private const val STATE_KEPT = "kept"
        private const val STATE_BACKGROUND = "background"
        private const val STATE_EDITING = "editing"
        private const val STATE_FORMAT = "format"
        private const val STATE_PAN_X = "pan_x"
        private const val STATE_PAN_Y = "pan_y"
        private const val STATE_ZOOM = "zoom"
        private const val STATE_ROTATION = "timelapse_rotation"
        private const val STATE_LENGTH = "video_seconds"
        private const val STATE_MUSIC = "music"
        private const val PREF_FORMAT = "focusCardFormatName"
        private const val PREF_MUSIC = "focusCardMusicName"
        private const val MUSIC_NONE = "none"
        private const val PREF_THEME = "focusCardThemeName"
        private const val PHOTO_FILE = "focus_card_photo.jpg"
        private const val MAX_PHOTO_SIDE = 2000
        private const val IDLE_CHECK_MS = 250L
        private const val EDIT_TRANSITION_MS = 220L
        private const val LOCKED_ALPHA = 0.4f

        /** Decodes a photo small enough to draw quickly, turned upright using its camera tag. */
        private fun decodePhoto(file: File): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_PHOTO_SIDE) sample *= 2
            val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val degrees = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> return bitmap
            }
            val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
            if (upright != bitmap) bitmap.recycle()
            return upright
        }

        fun newInstance(achievement: FocusAchievement) = FocusAchievementDialog().apply {
            arguments = achievement.toBundle()
        }
    }
}
