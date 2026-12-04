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
import android.content.ClipData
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
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogFocusAchievementBinding
import java.io.File
import kotlin.math.abs

/** Celebrates a finished focus session with a card the user can share to stories or chats. */
class FocusAchievementDialog : DialogFragment() {

    private var _binding: DialogFocusAchievementBinding? = null
    private val binding get() = _binding!!

    private lateinit var achievement: FocusAchievement
    private var themeIndex = 0
    // The timelapse theme joins once photos for this session are found.
    private var themes = FocusAchievementCardView.Theme.values().filter { !it.usesTimelapse }
    private var revealAnimator: ValueAnimator? = null
    private var timelapseFrames: List<FocusTimelapse.Frame>? = null
    private var timelapseTimeline: FocusTimelapse.Timeline? = null

    /** The user chose the timelapse as the picture for the photo themes. */
    private var photoUsesTimelapse = false

    /** A photo theme the user picked before adding a photo. It applies once the photo loads. */
    private var pendingPhotoTheme = -1

    private val photoFile get() = File(requireContext().filesDir, PHOTO_FILE)
    private val captureFile get() = File(File(requireContext().cacheDir, "focus_photos").apply { mkdirs() }, "capture.jpg")

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else Toast.makeText(requireContext(), R.string.focus_card_camera_denied, Toast.LENGTH_SHORT).show()
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) importPhoto { captureFile.inputStream() }
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            importPhoto { requireContext().contentResolver.openInputStream(uri) ?: error("Photo could not be opened") }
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

        binding.achievementCard.bind(achievement)
        binding.achievementCard.theme = themes[themeIndex]
        binding.achievementCard.photoUsesTimelapse = photoUsesTimelapse
        buildSwatches()
        setupSwipe()
        if (photoFile.exists()) loadSavedPhoto()

        binding.achievementClose.setOnClickListener { dismiss() }
        binding.achievementDone.setOnClickListener { dismiss() }
        binding.achievementShare.setOnClickListener { share() }
        binding.achievementChangePhoto.setOnClickListener { showPhotoChooser() }

        if (savedInstanceState == null) playEntrance() else binding.achievementCard.reveal = 1f
        loadTimelapse(
            isFresh = savedInstanceState == null,
            select = savedInstanceState == null || restoredTheme == FocusAchievementCardView.Theme.TIMELAPSE.name
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_THEME, themes[themeIndex].name)
        outState.putInt(STATE_PENDING_PHOTO, pendingPhotoTheme)
        outState.putBoolean(STATE_PHOTO_TIMELAPSE, photoUsesTimelapse)
    }

    override fun onDestroyView() {
        revealAnimator?.cancel()
        super.onDestroyView()
        _binding = null
    }

    // The card cannot come back once dismissed, so its photos go. A rotation also lands here, and keeps them.
    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (timelapseFrames == null || activity?.isChangingConfigurations == true) return
        val context = context?.applicationContext ?: return
        Thread { FocusTimelapse.clear(context) }.start()
    }

    private fun loadTimelapse(isFresh: Boolean, select: Boolean) {
        val context = requireContext().applicationContext
        val initialTheme = themes[themeIndex]
        viewLifecycleOwner.lifecycleScope.launch {
            val frames = FocusTimelapse.awaitFor(context, achievement) ?: return@launch
            val timeline = FocusTimelapse.timelineFor(context, frames)
            timelapseTimeline = timeline
            timelapseFrames = frames
            binding.achievementCard.hasBreaks = timeline.includesBreaks
            // The photo cards use the timelapse too. A photo picked later still replaces it,
            // and after a rotation the user's last choice is kept.
            if (isFresh) setPhotoUsesTimelapse(true)
            val current = themes[themeIndex]
            themes = FocusAchievementCardView.Theme.values().toList()
            themeIndex = themes.indexOf(current)
            buildSwatches()
            playTimelapse(frames, timeline)
            // The user asked for the timelapse before focusing, so it is shown first unless they already moved on.
            if (select && current == initialTheme) applyTheme(themes.indexOf(FocusAchievementCardView.Theme.TIMELAPSE))
        }
    }

    /** Loops the photos on the card at video speed, the same way the shared video plays them. */
    private fun playTimelapse(frames: List<FocusTimelapse.Frame>, timeline: FocusTimelapse.Timeline) {
        val player = FocusTimelapse.FramePlayer(frames, timeline)
        val frameMs = 1000L / FocusTimelapse.FPS
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var position = 0
                while (true) {
                    val card = _binding?.achievementCard ?: return@repeatOnLifecycle
                    if (!card.isAnimated) {
                        delay(IDLE_CHECK_MS)
                        continue
                    }
                    val started = SystemClock.uptimeMillis()
                    val shot = withContext(Dispatchers.IO) { runCatching { player.shotAt(position) }.getOrNull() }
                    if (shot != null) _binding?.achievementCard?.showShot(shot)
                    position = (position + 1) % FocusTimelapse.OUTPUT_FRAMES
                    delay(frameMs - (SystemClock.uptimeMillis() - started))
                }
            }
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

        listOf(b.achievementHeader, b.achievementSwatchScroller, b.achievementThemeRow, b.achievementActions)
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
                if (theme.usesPhoto || theme.usesTimelapse) {
                    val padding = (7 * density).toInt()
                    setPadding(padding, padding, padding, padding)
                    setImageResource(if (theme.usesTimelapse) R.drawable.ic_timelapse_24 else R.drawable.ic_photo_camera_24)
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
        binding.achievementChangePhoto.visibility = if (theme.usesPhoto) View.VISIBLE else View.GONE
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
        // Most sessions have no timelapse, so it is never remembered as the usual theme.
        if (!themes[index].usesTimelapse) prefs().edit().putString(PREF_THEME, themes[index].name).apply()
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
            ?: FocusAchievementCardView.Theme.MONO
        val usable = if (saved.usesPhoto && !hasImage()) FocusAchievementCardView.Theme.MONO else saved
        return themes.indexOf(usable)
    }

    private fun hasImage() = photoFile.exists() || photoUsesTimelapse

    private fun showPhotoChooser() {
        val options = mutableListOf(R.string.focus_card_photo_take, R.string.focus_card_photo_pick)
        if (timelapseFrames != null) options.add(0, R.string.focus_card_photo_timelapse)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.focus_card_photo_title)
            .setItems(options.map { getString(it) }.toTypedArray()) { _, which ->
                when (options[which]) {
                    R.string.focus_card_photo_timelapse -> useTimelapseAsPhoto()
                    R.string.focus_card_photo_take -> openCamera()
                    else -> pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
            .setOnCancelListener { pendingPhotoTheme = -1 }
            .show()
    }

    private fun useTimelapseAsPhoto() {
        setPhotoUsesTimelapse(true)
        if (pendingPhotoTheme >= 0) applyTheme(pendingPhotoTheme)
        pendingPhotoTheme = -1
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
            cameraPermission.launch(Manifest.permission.CAMERA)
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
                setPhotoUsesTimelapse(false)
                if (pendingPhotoTheme >= 0) applyTheme(pendingPhotoTheme)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_photo_failed, Toast.LENGTH_SHORT).show()
            } finally {
                pendingPhotoTheme = -1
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

    private fun setupSwipe() {
        val detector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (abs(velocityX) < abs(velocityY) || abs(velocityX) < 300) return false
                val step = if (velocityX < 0) 1 else -1
                // Swiping skips photo themes until there is a photo, so it never opens the camera.
                var next = themeIndex
                do {
                    next = (next + step + themes.size) % themes.size
                } while (themes[next].usesPhoto && !hasImage())
                applyTheme(next)
                return true
            }
        })
        binding.achievementCard.setOnTouchListener { v, event ->
            val handled = detector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !handled) v.performClick()
            true
        }
    }

    private fun share() {
        val frames = timelapseFrames
        val timeline = timelapseTimeline
        if (binding.achievementCard.isAnimated && frames != null && timeline != null) {
            shareVideo(frames, timeline)
            return
        }
        val context = requireContext().applicationContext
        val card = binding.achievementCard
        binding.achievementShare.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val bitmap = card.renderStory()
                val file = withContext(Dispatchers.IO) { writeCard(context, bitmap) }
                sendShare(context, file, "image/png")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_share_failed, Toast.LENGTH_SHORT).show()
            } finally {
                _binding?.achievementShare?.isEnabled = true
            }
        }
    }

    private fun shareVideo(frames: List<FocusTimelapse.Frame>, timeline: FocusTimelapse.Timeline) {
        val context = requireContext().applicationContext
        // A separate card off screen, so the preview keeps playing while the video is drawn.
        val exportCard = FocusAchievementCardView(requireContext()).apply {
            bind(achievement)
            theme = binding.achievementCard.theme
            photoUsesTimelapse = this@FocusAchievementDialog.photoUsesTimelapse
            hasBreaks = timeline.includesBreaks
        }
        binding.achievementShare.isEnabled = false
        binding.achievementShare.setText(R.string.focus_card_making_video)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.Default) {
                    newShareFile(context, "mp4").also { FocusTimelapseExporter.export(exportCard, frames, timeline, it) }
                }
                sendShare(context, file, "video/mp4")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_share_failed, Toast.LENGTH_SHORT).show()
            } finally {
                _binding?.achievementShare?.apply {
                    isEnabled = true
                    setText(R.string.focus_card_share)
                }
            }
        }
    }

    private fun sendShare(context: Context, file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.provider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, getString(R.string.focus_card_share_text, durationText()))
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.focus_card_share_title)))
    }

    private fun writeCard(context: Context, bitmap: Bitmap): File {
        val file = newShareFile(context, "png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    /** Only the newest shared card is kept. */
    private fun newShareFile(context: Context, extension: String): File {
        val dir = File(context.cacheDir, "focus_cards").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        // A new name each time stops apps from showing a cached older card.
        return File(dir, "curbox_focus_${System.currentTimeMillis()}.$extension")
    }

    private fun durationText(): String {
        val totalMinutes = (achievement.focusMs / 60_000L).toInt()
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours == 0 -> getString(R.string.focus_duration_minutes_short, minutes)
            minutes == 0 -> getString(R.string.focus_duration_hours_short, hours)
            else -> getString(R.string.focus_duration_hours_minutes_short, hours, minutes)
        }
    }

    private fun prefs() = requireContext().getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)

    companion object {
        const val TAG = "focus_achievement"
        private const val STATE_THEME = "theme"
        private const val STATE_PENDING_PHOTO = "pending_photo"
        private const val STATE_PHOTO_TIMELAPSE = "photo_timelapse"
        private const val PREF_THEME = "focusCardThemeName"
        private const val PHOTO_FILE = "focus_card_photo.jpg"
        private const val MAX_PHOTO_SIDE = 2000
        private const val IDLE_CHECK_MS = 250L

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
