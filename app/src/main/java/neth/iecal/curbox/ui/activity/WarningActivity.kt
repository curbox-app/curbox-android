package neth.iecal.curbox.ui.activity

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.res.ColorStateList
import android.graphics.Color
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.transition.ChangeBounds
import androidx.transition.Fade
import androidx.transition.TransitionSet
import androidx.transition.TransitionManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.Constants
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.KeywordBlocker
import neth.iecal.curbox.blockers.ReelBlocker
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTimeSource
import neth.iecal.curbox.databinding.DialogWarningOverlayBinding
import neth.iecal.curbox.ui.activity.unlockstep.IntentStep
import neth.iecal.curbox.ui.activity.unlockstep.UnlockStep
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.FocusGoalProgress
import neth.iecal.curbox.utils.TimeTools
import java.util.Calendar
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.edit
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.data.models.UrgeSurfConfig
import neth.iecal.curbox.data.models.unlockTimeSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * The card shown over a blocked app. The user waits, does every unlock task one after another, picks
 * the time when it is theirs to pick, and then unlocks. Each task lives in its own [UnlockStep].
 */
class WarningActivity : AppCompatActivity() {

    internal lateinit var binding: DialogWarningOverlayBinding
        private set
    internal lateinit var config: AppBlockerWarningScreenConfig
        private set
    internal val mode: Int get() = intent.getIntExtra("mode", 0)
    private val targetId: String get() = intent.getStringExtra("result_id").orEmpty()

    /** The user is turning a blocker off, so there is no app to open and no time to pick. */
    internal var isConfirmOnly = false
        private set
    private var isOpenedInApp = false
    private var isCancelable = true

    internal var steps: List<UnlockStep> = emptyList()
        private set
    private var currentStep: UnlockStep? = null
    /** Steps the user has done, with the unlock time each one gave or [UNLOCK_TIME_ASKED]. */
    private val finishedSteps = LinkedHashMap<UnlockStep, Long>()
    private val progressStore by lazy { WarningProgressStore(this, intent, isConfirmOnly) }
    /** Set once an unlock used the progress up, so closing the card does not save it again. */
    private var isProgressUsed = false
    /** What the user had typed in a step when the card last closed, put back once it shows. */
    private val drafts = HashMap<UnlockStep, String>()

    private var proceedTimer: CountDownTimer? = null
    private var countdownAnimator: ValueAnimator? = null
    private var lostUnlockMethodTimer: CountDownTimer? = null
    /** The step whose "lost it" wait runs, or ran when the card last closed, and when it ends. */
    private var lostUnlockMethodStep: UnlockStep? = null
    private var lostUnlockMethodEndsAt = 0L
    private var isFocusGoalVerified = false
    private var isFocusGoalMissed = false
    private var isActionReady = false
    private var lastImeBottom = -1
    private var vibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableSystemTransitions()
        sendWarningScreenVisibility(true)

        isConfirmOnly = intent.getBooleanExtra(EXTRA_CONFIRM_ONLY, false)
        isOpenedInApp = intent.getBooleanExtra(EXTRA_OPENED_IN_APP, false)
        config = Gson().fromJson(
            intent.getStringExtra("warning_config"),
            AppBlockerWarningScreenConfig::class.java
        )
        binding = DialogWarningOverlayBinding.inflate(layoutInflater)
        isFocusGoalVerified = !config.isFocusGoalRequirementEnabled
        // Holds the fixed unlock length. The picker only shows when the user may choose.
        binding.minsPicker.setValue(
            (config.timeInterval / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        )
        if (config.vibrateAndIncBrightness) grabAttention()

        val recentProceeds = recentProceeds()
        when {
            // "Never unlock" protects the blocked content, not the switch that turns the blocker off.
            config.isProceedDisabled && !isConfirmOnly -> hideProceed()
            isProceedLimitReached(recentProceeds) -> showProceedLimitReached(recentProceeds)
            else -> {
                if (isProceedLimited) {
                    binding.proceedsLeft.visibility = View.VISIBLE
                    binding.proceedsLeft.text = getString(
                        R.string.warning_proceeds_left,
                        config.allowedProceeds - recentProceeds.size,
                        config.allowedProceeds
                    )
                }
                steps = config.unlockTasks.map { UnlockStep.create(it, this) }
                restoreProgress(savedInstanceState)
                if (config.isFocusGoalRequirementEnabled) checkFocusGoal()
                startWait()
            }
        }

        showWindow()
        val isHomePressRequested = intent.getBooleanExtra("is_press_home", false)
        isCancelable = mode != Constants.WARNING_SCREEN_MODE_APP_BLOCKER || isHomePressRequested ||
            isConfirmOnly || isOpenedInApp
        binding.warningFrame.setOnClickListener { if (isCancelable) cancelWarning() }
        onBackPressedDispatcher.addCallback(this) { if (isCancelable) cancelWarning() }

        val warningMessage = config.message.randomOrNull()
        binding.warningMsg.text = warningMessage
        binding.warningMsg.isVisible = warningMessage != null
        playEntranceAnimation()

        if (!isConfirmOnly) setupUrgeSurf(mode)

        binding.btnCancel.setOnClickListener {
            resetUnlockStreak()
            if (!isConfirmOnly && !isOpenedInApp && (mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER || mode == Constants.WARNING_SCREEN_MODE_KEYWORD_BLOCKER || isHomePressRequested)) {
                val intent = Intent(Intent.ACTION_MAIN)
                intent.addCategory(Intent.CATEGORY_HOME)
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            }
            finishWarning()
        }
        binding.btnProceed.setOnClickListener {
            val step = currentStep
            if (step != null) step.submit() else unlock()
        }
    }

    private fun showWindow() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.warningScroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            // Only the keyboard should move the card smoothly; the first bar insets apply instantly.
            if (lastImeBottom >= 0 && lastImeBottom != imeBottom) animateLayoutChange()
            lastImeBottom = imeBottom
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun startWait() {
        val waitMs = config.proceedDelayInSecs * 1000L
        if (waitMs > 0) startCountdown(waitMs)
        proceedTimer = object : CountDownTimer(waitMs, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                showCountdownSeconds(((millisUntilFinished + 999L) / 1000L).toInt())
            }

            override fun onFinish() {
                animateLayoutChange()
                countdownAnimator?.cancel()
                binding.countdownContainer.visibility = View.GONE
                if (isFocusGoalMissed) return
                showNextStep()
                binding.btnProceed.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun nextStep(): UnlockStep? = steps.firstOrNull { it !in finishedSteps }

    private fun showNextStep() {
        animateLayoutChange()
        val step = nextStep()
        currentStep = step
        showLostUnlockMethodOption(step)
        showGivenTime()
        showStackProgress(step)
        if (step != null) {
            step.show()
            resumeStep(step)
        } else {
            showUnlock()
        }
    }

    /** Puts back what the user was in the middle of on [step] when the card last closed. */
    private fun resumeStep(step: UnlockStep) {
        drafts.remove(step)?.let { draft ->
            step.input?.apply {
                setText(draft)
                setSelection(length())
            }
        }
        // Last, since a wait that ended while the card was closed moves on to the next step.
        if (step === lostUnlockMethodStep && lostUnlockMethodTimer == null) {
            startLostUnlockMethodWait(step, lostUnlockMethodEndsAt)
        }
    }

    /** One pill for each task of a stack, filled up to the one the user is on. */
    private fun showStackProgress(step: UnlockStep?) {
        binding.stackProgress.isVisible = step != null && steps.size > 1
        if (step == null) return
        val place = steps.indexOf(step) + 1
        binding.stackStep.text = getString(R.string.warning_stack_step, place, steps.size)
        val pills = binding.stackPills
        while (pills.childCount < steps.size) layoutInflater.inflate(R.layout.item_warning_step_pill, pills)
        pills.children.forEachIndexed { index, pill ->
            // A later step can be done already, when this one has to be done again.
            val isReached = index < place || steps.getOrNull(index)?.let(finishedSteps::containsKey) == true
            val color = if (isReached) androidx.appcompat.R.attr.colorPrimary
                else com.google.android.material.R.attr.colorSurfaceContainerHighest
            pill.backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(pill, color))
        }
    }

    /** Every task is done. All that is left is to pick the time, if it is the user's to pick. */
    private fun showUnlock() {
        if (canPickTime()) {
            val reasons = steps.filterIsInstance<IntentStep>().map { it.reason }
            if (reasons.isNotEmpty()) {
                binding.intentEcho.text = reasons.joinToString("\n") { getString(R.string.warning_typing_quote, it) }
                binding.intentEcho.visibility = View.VISIBLE
            }
            binding.timeStepTitle.isVisible = steps.isNotEmpty()
            showMinsPicker()
        }
        binding.btnProceed.setText(R.string.proceed)
        setActionReady(true)
    }

    /** Says how long the unlock will be once a friend decided it. */
    private fun showGivenTime() {
        if (config.unlockTimeSource != UnlockTimeSource.FRIEND) return
        val givenMs = givenUnlockMs() ?: return
        val message = if (endsOnLeaving) R.string.warning_friend_accepted_until_leaving
            else R.string.warning_friend_accepted
        binding.givenTime.text = getString(message, TimeTools.formatTime(givenMs, showSeconds = false))
        binding.givenTime.visibility = View.VISIBLE
    }

    internal fun setStepReady(step: UnlockStep, isReady: Boolean) {
        // A keyboard can still change the text of a step that was just finished.
        if (step === currentStep) setActionReady(isReady)
    }

    internal fun finishStep(step: UnlockStep, unlockMs: Long) {
        if (step in finishedSteps) return
        finishedSteps[step] = unlockMs
        saveProgress()
        // Android can restart this screen behind a scanner, which then answers during the new wait.
        if (step !== currentStep) return
        if (step.unlocksWhenLast && nextStep() == null && !canPickTime()) unlock() else leaveStep(step)
    }

    private fun leaveStep(step: UnlockStep) {
        currentFocus?.let { focused ->
            WindowInsetsControllerCompat(window, focused).hide(WindowInsetsCompat.Type.ime())
            focused.clearFocus()
        }
        animateLayoutChange()
        step.hide()
        showNextStep()
    }

    /** What the main button says on a step that ends when it is tapped. */
    internal fun continueLabel(): Int {
        val isLast = steps.count { it !in finishedSteps } <= 1
        return if (isLast && !canPickTime()) R.string.proceed else R.string.common_continue
    }

    /** This unlock lasts until the user leaves the app, so codes and tags cannot set its length. */
    private val endsOnLeaving: Boolean
        get() = config.isOnOpenConfig && mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER

    /**
     * The time the code, the tag, or the friend gave, or null when this screen decides it. A friend's
     * time is a promise to them, so it also ends an "on each open" unlock. With more than one friend
     * the shortest time keeps every promise, so it only counts once they all answered.
     */
    private fun givenUnlockMs(): Long? = when (config.unlockTimeSource) {
        UnlockTimeSource.WARNING -> null
        UnlockTimeSource.KEY -> finishedSteps.values.singleOrNull().takeIf { !endsOnLeaving }
        UnlockTimeSource.FRIEND -> {
            val friends = steps.filter { it.task == UnlockTask.FRIEND }
            if (friends.all { it in finishedSteps }) {
                friends.mapNotNull { finishedSteps[it] }.filter { it != UNLOCK_TIME_ASKED }.minOrNull()
            } else {
                null
            }
        }
    }?.takeIf { it != UNLOCK_TIME_ASKED }

    /** Turning a blocker off and "on each open" have no unlock length to choose. */
    private fun canPickTime(): Boolean = !isConfirmOnly && !config.isOnOpenConfig && givenUnlockMs() == null &&
        (config.isDynamicIntervalSettingAllowed || config.unlockTimeSource != UnlockTimeSource.WARNING)

    internal fun unlockMinutes(): Int =
        givenUnlockMs()?.let { (it / 60_000L).toInt() } ?: binding.minsPicker.getValue()

    /** What the unlock is for: the blocked app, or the ID of the group when it is not about one app. */
    internal val blockedTarget: String
        get() = intent.getStringExtra("launch_package")
            ?.takeIf { mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER } ?: targetId

    private fun unlock() {
        if (!isFocusGoalVerified) return
        if (!recordProceed()) {
            binding.btnProceed.isEnabled = false
            return
        }
        steps.forEach { it.onUnlock() }
        useUpProgress()
        recordUnlock()

        if (isConfirmOnly) {
            setResult(RESULT_OK)
            closeWarningScreen()
            return
        }
        recordRecentUnlock(if (config.isOnOpenConfig) 0L else unlockMinutes() * 60_000L)
        // Tells the unlock sheet to show the next group's warning, if another one blocks too.
        if (isOpenedInApp) setResult(RESULT_OK)

        val groupId = intent.getStringExtra("result_id")
        when {
            groupId == null -> closeWarningScreen()
            mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER && !isOpenedInApp -> unlockAndOpenApp(groupId)
            else -> {
                when (mode) {
                    Constants.WARNING_SCREEN_MODE_APP_BLOCKER -> AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN
                    Constants.WARNING_SCREEN_MODE_VIEW_BLOCKER -> ReelBlocker.INTENT_ACTION_REFRESH_REEL_BLOCKER_COOLDOWN
                    Constants.WARNING_SCREEN_MODE_KEYWORD_BLOCKER -> KeywordBlocker.INTENT_ACTION_REFRESH_KEYWORD_BLOCKER_COOLDOWN
                    else -> null
                }?.let { action -> sendRefreshRequest(groupId, action, unlockMinutes()) }
                closeWarningScreen()
            }
        }
    }

    private fun unlockAndOpenApp(groupId: String) {
        binding.btnProceed.isEnabled = false
        val minutes = if (endsOnLeaving && givenUnlockMs() == null) ON_OPEN_UNLOCK_MINUTES else unlockMinutes()
        sendRefreshRequest(
            groupId,
            AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN,
            minutes,
            onDelivered = {
                try {
                    val launchPackage = intent.getStringExtra("launch_package") ?: groupId
                    packageManager.getLaunchIntentForPackage(launchPackage)?.let(::startActivity)
                } finally {
                    closeWarningScreen()
                }
            }
        )
    }

    private val isProceedLimited: Boolean get() = config.proceedLimitEnabled && targetId.isNotEmpty()

    /** When the user got past this warning inside the current limit window. */
    private fun recentProceeds(): List<Long> {
        if (!isProceedLimited) return emptyList()
        val windowMs = config.proceedsTimeWindowMn * 60_000L
        val now = System.currentTimeMillis()
        return getSharedPreferences(PROCEED_LIMIT_PREFS, Context.MODE_PRIVATE)
            .getString("proceeds_$targetId", "").orEmpty()
            .split(",").mapNotNull { it.toLongOrNull() }
            .filter { now - it < windowMs }
    }

    private fun isProceedLimitReached(recentProceeds: List<Long>): Boolean =
        isProceedLimited && recentProceeds.size >= config.allowedProceeds

    /** Returns false when the limit was used up while this warning was open. */
    private fun recordProceed(): Boolean {
        if (!isProceedLimited) return true
        val recentProceeds = recentProceeds()
        if (isProceedLimitReached(recentProceeds)) return false
        getSharedPreferences(PROCEED_LIMIT_PREFS, Context.MODE_PRIVATE).edit {
            putString("proceeds_$targetId", (recentProceeds + System.currentTimeMillis()).joinToString(","))
        }
        return true
    }

    private fun hideProceed() {
        binding.btnProceed.visibility = View.GONE
        binding.btnCancel.setText(R.string.okay)
    }

    private fun showProceedLimitReached(recentProceeds: List<Long>) {
        hideProceed()
        val now = System.currentTimeMillis()
        val windowMs = config.proceedsTimeWindowMn * 60_000L
        val oldestProceed = recentProceeds.minOrNull() ?: now
        val endsAt = if (windowMs > Long.MAX_VALUE - oldestProceed) Long.MAX_VALUE else oldestProceed + windowMs
        binding.proceedSeconds.visibility = View.VISIBLE
        binding.proceedSeconds.text = getString(
            R.string.warning_proceed_limit_reached,
            config.allowedProceeds,
            config.proceedsTimeWindowMn,
            (endsAt - now + 59_999) / 60_000L
        )
    }

    private fun grabAttention() {
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
        }
        triggerRandomizedVibration(maxOf(3000L, (config.proceedDelayInSecs / 2) * 1000L))
    }

    /** The same app was blocked again while this warning was open, so its progress is kept. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val isSameWarning = !isConfirmOnly &&
            getIntent().getIntExtra("mode", 0) == intent.getIntExtra("mode", 0) &&
            listOf("result_id", "launch_package", "warning_config").all {
                getIntent().getStringExtra(it) == intent.getStringExtra(it)
            }
        if (isSameWarning) return
        startActivity(
            Intent(intent).setFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        )
    }

    /** Unlocks in a row without the user backing out. Strong cravings show up as long streaks. */
    private fun unlockStreak(): Int =
        getSharedPreferences(URGE_SURF_PREFS, Context.MODE_PRIVATE).getInt(KEY_UNLOCK_STREAK, 0)

    private fun recordUnlock() {
        getSharedPreferences(URGE_SURF_PREFS, Context.MODE_PRIVATE).edit {
            putInt(KEY_UNLOCK_STREAK, unlockStreak() + 1)
        }
    }

    private fun resetUnlockStreak() {
        getSharedPreferences(URGE_SURF_PREFS, Context.MODE_PRIVATE).edit {
            putInt(KEY_UNLOCK_STREAK, 0)
            putInt(KEY_RECENT_UNLOCKS, 0)
        }
    }

    /** Like the streak, but time away from blocked apps also clears it. */
    private fun recentUnlocks(): Int {
        val prefs = getSharedPreferences(URGE_SURF_PREFS, Context.MODE_PRIVATE)
        val timeAway = System.currentTimeMillis() - prefs.getLong(KEY_LAST_UNLOCK_ENDS_AT, 0L)
        return if (timeAway >= RECENT_UNLOCKS_RESET_MS) 0 else prefs.getInt(KEY_RECENT_UNLOCKS, 0)
    }

    private fun recordRecentUnlock(unlockMs: Long) {
        val count = recentUnlocks() + 1
        getSharedPreferences(URGE_SURF_PREFS, Context.MODE_PRIVATE).edit {
            putInt(KEY_RECENT_UNLOCKS, count)
            putLong(KEY_LAST_UNLOCK_ENDS_AT, System.currentTimeMillis() + unlockMs)
        }
    }

    // Always starts at the minimum, so every extra minute is one the user worked for.
    private fun showMinsPicker() {
        binding.minsPicker.setValue(binding.minsPicker.minValue)
        binding.minsPicker.setRecentUnlocks(recentUnlocks())
        binding.minsPicker.visibility = View.VISIBLE
    }

    private fun setupUrgeSurf(mode: Int) {
        val startUrgeSurf = View.OnClickListener {
            resetUnlockStreak()
            val blockedPackage = if (mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER) {
                intent.getStringExtra("launch_package") ?: ""
            } else {
                ""
            }
            try {
                // Leave the blocked app first so it is not waiting behind the exercise.
                startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                startActivity(
                    Intent(this, UrgeSurfActivity::class.java)
                        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(UrgeSurfActivity.EXTRA_PACKAGE_NAME, blockedPackage)
                )
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            }
            sendWarningScreenVisibility(false)
            finish()
        }
        binding.btnStruggling.setOnClickListener(startUrgeSurf)
        binding.btnStrugglingMain.setOnClickListener(startUrgeSurf)

        lifecycleScope.launch {
            try {
                val config = DataStoreManager(applicationContext).settings.first().urgeSurfConfig
                val isRepeated = config.isAutoOfferEnabled &&
                    unlockStreak() >= UrgeSurfConfig.AUTO_OFFER_UNLOCK_COUNT
                if (!config.isButtonEnabled && !isRepeated) return@launch
                animateLayoutChange()
                if (isRepeated) {
                    binding.btnStrugglingMain.visibility = View.VISIBLE
                    softenCancelButton()
                } else {
                    binding.btnStruggling.visibility = View.VISIBLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            }
        }
    }

    // Keeps a single filled button on the card, so the eye lands on the offer of help.
    private fun softenCancelButton() {
        binding.btnCancel.apply {
            backgroundTintList = ColorStateList.valueOf(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer)
            )
            setTextColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSecondaryContainer)
            )
        }
    }

    private fun showLostUnlockMethodOption(step: UnlockStep?) {
        // A wait still running belongs to a step that was just done another way.
        lostUnlockMethodTimer?.let { timer ->
            timer.cancel()
            lostUnlockMethodTimer = null
            lostUnlockMethodStep = null
        }
        binding.btnLostUnlockMethod.isEnabled = true
        binding.btnLostUnlockMethod.setText(R.string.warning_lost_unlock_method)
        binding.btnLostUnlockMethod.isVisible = isConfirmOnly && step?.canBeLost == true
        binding.btnLostUnlockMethod.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.warning_lost_unlock_method_title)
                .setMessage(R.string.warning_lost_unlock_method_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.warning_lost_unlock_method_confirm) { _, _ ->
                    if (step != null && step === currentStep) startLostUnlockMethodWait(step)
                }
                .show()
        }
    }

    private fun startLostUnlockMethodWait(
        step: UnlockStep,
        endsAt: Long = SystemClock.elapsedRealtime() + LOST_UNLOCK_METHOD_WAIT_MS
    ) {
        if (lostUnlockMethodTimer != null) return
        val now = SystemClock.elapsedRealtime()
        // That clock starts over when the phone restarts, which can only make a kept wait longer.
        lostUnlockMethodEndsAt = endsAt.coerceAtMost(now + LOST_UNLOCK_METHOD_WAIT_MS)
        lostUnlockMethodStep = step
        binding.btnLostUnlockMethod.isEnabled = false
        val timer = object : CountDownTimer((lostUnlockMethodEndsAt - now).coerceAtLeast(0L), 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val seconds = (millisUntilFinished + 999L) / 1000L
                binding.btnLostUnlockMethod.text = getString(
                    R.string.warning_lost_unlock_method_wait,
                    seconds / 60,
                    seconds % 60
                )
            }

            override fun onFinish() {
                lostUnlockMethodStep = null
                finishedSteps[step] = UNLOCK_TIME_ASKED
                saveProgress()
                leaveStep(step)
            }
        }
        // Set before it starts, since a wait that already ended finishes inside start().
        lostUnlockMethodTimer = timer
        timer.start()
    }

    private fun setActionReady(isReady: Boolean) {
        isActionReady = isReady
        val wasEnabled = binding.btnProceed.isEnabled
        binding.btnProceed.isEnabled = isReady && isFocusGoalVerified
        if (!wasEnabled && binding.btnProceed.isEnabled && binding.btnProceed.isVisible) {
            pulse(binding.btnProceed)
        }
    }

    private fun animateLayoutChange() {
        if (!binding.warningFrame.isLaidOut) return
        TransitionManager.beginDelayedTransition(
            binding.warningFrame,
            TransitionSet()
                .setOrdering(TransitionSet.ORDERING_TOGETHER)
                .addTransition(ChangeBounds())
                .addTransition(Fade())
                .setDuration(LAYOUT_TRANSITION_MS)
                .setInterpolator(EMPHASIZED_EASE)
        )
    }

    // The card rises in first, then the message settles in a beat later so it is what the eye lands on.
    private fun playEntranceAnimation() {
        val density = resources.displayMetrics.density
        binding.warningScrim.background?.mutate()?.let { scrim ->
            ValueAnimator.ofInt(0, 255).apply {
                duration = SCRIM_FADE_MS
                addUpdateListener { scrim.alpha = it.animatedValue as Int }
                start()
            }
        }
        binding.warningCard.apply {
            alpha = 0f
            translationY = 24f * density
            scaleX = 0.96f
            scaleY = 0.96f
            animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(CARD_ENTER_MS)
                .setInterpolator(EMPHASIZED_EASE)
                .start()
        }
        binding.warningMsg.apply {
            alpha = 0f
            translationY = 8f * density
            animate().alpha(1f).translationY(0f)
                .setStartDelay(MESSAGE_ENTER_DELAY_MS)
                .setDuration(MESSAGE_ENTER_MS)
                .setInterpolator(EMPHASIZED_EASE)
                .start()
        }
    }

    private fun startCountdown(durationMs: Long) {
        binding.countdownContainer.visibility = View.VISIBLE
        showCountdownSeconds(((durationMs + 999L) / 1000L).toInt())
        val bar = binding.countdownBar
        countdownAnimator = ValueAnimator.ofInt(bar.max, 0).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { bar.progress = it.animatedValue as Int }
            start()
        }
    }

    private fun showCountdownSeconds(seconds: Int) {
        binding.countdownValue.text = getString(R.string.warning_seconds_short, seconds)
        binding.countdownValue.contentDescription = getString(R.string.proceed_in, seconds)
    }

    // Uses its own animator so it never cancels the entrance fade on the same view.
    private fun pulse(view: View) {
        ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.96f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.96f, 1f)
        ).apply {
            duration = 350L
            interpolator = OvershootInterpolator(3f)
            start()
        }
    }

    internal fun shake(view: View) {
        val distance = resources.displayMetrics.density * 8f
        ObjectAnimator.ofFloat(
            view, View.TRANSLATION_X,
            0f, distance, -distance, distance * 0.6f, -distance * 0.6f, distance * 0.25f, 0f
        ).setDuration(400L).start()
    }

    internal fun slideIn(view: View) {
        view.alpha = 0f
        view.translationX = resources.displayMetrics.density * 24f
        view.animate().alpha(1f).translationX(0f)
            .setDuration(250L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun checkFocusGoal() {
        binding.focusGoalStatus.visibility = View.VISIBLE
        binding.focusGoalStatus.setText(R.string.warning_focus_goal_checking)

        lifecycleScope.launch {
            try {
                val now = System.currentTimeMillis()
                val dayStartCalendar = Calendar.getInstance().apply {
                    timeInMillis = now
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val dayStart = dayStartCalendar.timeInMillis
                val dayEnd = (dayStartCalendar.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_MONTH, 1)
                }.timeInMillis

                val (groupName, sessions) = withContext(Dispatchers.IO) {
                    val settings = DataStoreManager(applicationContext).settings.first()
                    val group = settings.manualFocusGroups.firstOrNull {
                        it.groupId == config.focusGoalGroupId
                    }
                    val matchingSessions = if (group == null) {
                        emptyList()
                    } else {
                        AppDatabase.getInstance(applicationContext)
                            .focusStatsDao()
                            .getSessionsOverlappingDay(group.groupId, dayStart, dayEnd)
                    }
                    group?.groupName to matchingSessions
                }

                if (groupName == null) {
                    restrictFocusGoal(getString(R.string.warning_focus_goal_unavailable))
                    return@launch
                }

                val focusedDuration = FocusGoalProgress.durationWithinDay(
                    sessions = sessions,
                    dayStart = dayStart,
                    dayEnd = dayEnd,
                    now = now
                )
                val requiredDuration = config.focusGoalRequiredMinutes
                    .coerceIn(MIN_FOCUS_GOAL_MINUTES, MAX_FOCUS_GOAL_MINUTES) * 60_000L
                animateLayoutChange()
                if (focusedDuration >= requiredDuration) {
                    isFocusGoalVerified = true
                    binding.focusGoalStatus.text = getString(
                        R.string.warning_focus_goal_complete,
                        groupName
                    )
                    setActionReady(isActionReady)
                } else {
                    val remainingMinutes =
                        (requiredDuration - focusedDuration + 59_999L) / 60_000L
                    restrictFocusGoal(
                        getString(
                            R.string.warning_focus_goal_not_met,
                            remainingMinutes,
                            groupName
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                restrictFocusGoal(getString(R.string.warning_focus_goal_check_failed))
            }
        }
    }

    private fun restrictFocusGoal(message: String) {
        animateLayoutChange()
        isFocusGoalMissed = true
        // Nothing can unlock now, so do not ask for a task that leads nowhere.
        currentStep?.let { step -> typedIn(step)?.let { drafts[step] = it } }
        currentStep?.hide()
        currentStep = null
        showLostUnlockMethodOption(null)
        binding.stackProgress.visibility = View.GONE
        binding.focusGoalStatus.text = message
        hideProceed()
    }

    override fun onPause() {
        super.onPause()
        steps.forEach { it.onPause() }
        // Every way the card goes away passes here: a tap outside it, another app, or Android itself.
        saveProgress()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (steps.isNotEmpty() && !isProgressUsed) {
            try {
                outState.putString(KEY_PROGRESS, progressJson().toString())
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            }
        }
        super.onSaveInstanceState(outState)
    }

    /** Saved after each task and each time the card goes away, so the user never has to start over. */
    internal fun saveProgress() {
        if (steps.isEmpty() || isProgressUsed) return
        try {
            progressStore.save(progressJson())
        } catch (e: Exception) {
            CrashLogger(applicationContext).logNonFatalError(e)
        }
    }

    private fun useUpProgress() {
        isProgressUsed = true
        try {
            progressStore.clear()
        } catch (e: Exception) {
            CrashLogger(applicationContext).logNonFatalError(e)
        }
    }

    // Steps are saved by their place in the stack, since the same task can be in it twice.
    private fun progressJson(): JSONObject {
        val finished = JSONArray()
        finishedSteps.forEach { (step, unlockMs) ->
            finished.put(JSONObject().put(KEY_STEP, steps.indexOf(step)).put(KEY_UNLOCK_MS, unlockMs))
        }
        val states = JSONArray()
        steps.forEach { step -> states.put(JSONObject().also(step::saveState)) }
        val typed = JSONObject()
        drafts.forEach { (step, draft) -> typed.put(steps.indexOf(step).toString(), draft) }
        currentStep?.let { step -> typedIn(step)?.let { typed.put(steps.indexOf(step).toString(), it) } }
        val progress = JSONObject()
            .put(KEY_FINISHED_STEPS, finished)
            .put(KEY_STEP_STATES, states)
            .put(KEY_DRAFTS, typed)
        lostUnlockMethodStep?.let { step ->
            progress.put(KEY_LOST_WAIT_STEP, steps.indexOf(step)).put(KEY_LOST_WAIT_ENDS_AT, lostUnlockMethodEndsAt)
        }
        return progress
    }

    private fun typedIn(step: UnlockStep): String? =
        step.takeIf { it !in finishedSteps }?.input?.text?.toString()?.takeIf { it.isNotEmpty() }

    /** Picks up after a restart of this screen, or after the user left it and the same warning came back. */
    private fun restoreProgress(savedState: Bundle?) {
        try {
            val saved = savedState?.getString(KEY_PROGRESS)?.let(::JSONObject) ?: progressStore.load() ?: return
            val states = saved.optJSONArray(KEY_STEP_STATES)
            steps.forEachIndexed { index, step ->
                val state = states?.optJSONObject(index) ?: return@forEachIndexed
                try {
                    step.restoreState(state)
                } catch (e: Exception) {
                    CrashLogger(applicationContext).logNonFatalError(e)
                }
            }
            val finished = saved.optJSONArray(KEY_FINISHED_STEPS) ?: JSONArray()
            for (i in 0 until finished.length()) {
                val entry = finished.optJSONObject(i) ?: continue
                val step = steps.getOrNull(entry.optInt(KEY_STEP, -1)) ?: continue
                if (step.stillCounts()) finishedSteps[step] = entry.optLong(KEY_UNLOCK_MS, UNLOCK_TIME_ASKED)
            }
            val typed = saved.optJSONObject(KEY_DRAFTS)
            typed?.keys()?.forEach { index ->
                val step = steps.getOrNull(index.toIntOrNull() ?: -1) ?: return@forEach
                if (step !in finishedSteps) drafts[step] = typed.getString(index)
            }
            lostUnlockMethodStep = steps.getOrNull(saved.optInt(KEY_LOST_WAIT_STEP, -1))
                ?.takeIf { it !in finishedSteps }
            lostUnlockMethodEndsAt = saved.optLong(KEY_LOST_WAIT_ENDS_AT)
        } catch (e: Exception) {
            CrashLogger(applicationContext).logNonFatalError(e)
        }
    }

    override fun onDestroy() {
        sendWarningScreenVisibility(false)
        super.onDestroy()
        steps.forEach { it.onDestroy() }
        proceedTimer?.cancel()
        countdownAnimator?.cancel()
        lostUnlockMethodTimer?.cancel()
        vibrator?.cancel()
    }

    private fun sendRefreshRequest(
        id: String,
        action: String,
        time: Int,
        onDelivered: (() -> Unit)? = null
    ) {
        val coveredGroups = intent.getStringArrayExtra(AppBlocker.EXTRA_COVERED_GROUPS)
        val intent = Intent(action).setPackage(packageName)
        intent.putExtra("result_id", id)
        intent.putExtra("selected_time", time * 60_000L)
        coveredGroups?.let { intent.putExtra(AppBlocker.EXTRA_COVERED_GROUPS, it) }
        if (onDelivered == null) {
            sendBroadcast(intent)
            return
        }

        sendOrderedBroadcast(
            intent,
            null,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    onDelivered()
                }
            },
            null,
            RESULT_OK,
            null,
            null
        )
    }

    private fun closeWarningScreen() {
        sendWarningScreenVisibility(false)
        finishWarning()
    }

    private fun cancelWarning() {
        resetUnlockStreak()
        finishWarning()
    }

    // Opened from inside Curbox, so only this screen closes.
    private fun finishWarning() {
        if (isConfirmOnly || isOpenedInApp) finish() else finishAffinity()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, R.anim.fade_out)
        }
    }

    // The system task animation would zoom the whole window in on top of the card's own entrance.
    private fun disableSystemTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, R.anim.fade_out)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun sendWarningScreenVisibility(isVisible: Boolean) {
        sendBroadcast(
            Intent(AppBlocker.INTENT_ACTION_WARNING_SCREEN_VISIBILITY)
                .setPackage(packageName)
                .putExtra(AppBlocker.EXTRA_WARNING_SCREEN_VISIBLE, isVisible)
        )
    }

    // Jagged rhythm prevents habituation and breaks the habit loop.
    private fun triggerRandomizedVibration(durationMillis: Long) {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        vibrator?.let { currentVibrator ->
            if (currentVibrator.hasVibrator()) {
                val patternList = mutableListOf<Long>()
                patternList.add(0L)

                var elapsedTime = 0L

                while (elapsedTime < durationMillis) {
                    val vibrateDuration = Random.nextLong(40, 250)
                    val pauseDuration = Random.nextLong(40, 150)

                    if (elapsedTime + vibrateDuration >= durationMillis) {
                        patternList.add(durationMillis - elapsedTime)
                        break
                    }
                    patternList.add(vibrateDuration)
                    elapsedTime += vibrateDuration

                    if (elapsedTime + pauseDuration >= durationMillis) {
                        patternList.add(durationMillis - elapsedTime)
                        break
                    }
                    patternList.add(pauseDuration)
                    elapsedTime += pauseDuration
                }

                val jaggedPattern = patternList.toLongArray()

                currentVibrator.vibrate(VibrationEffect.createWaveform(jaggedPattern, -1))
            }
        }
    }

    companion object {
        const val EXTRA_CONFIRM_ONLY = "confirm_only"
        /** Opened from Curbox's unlock button, so no blocked app waits behind it. */
        const val EXTRA_OPENED_IN_APP = "opened_in_app"
        private const val LOST_UNLOCK_METHOD_WAIT_MS = 5 * 60_000L
        /** Stands for "until the user leaves the app", which ends it sooner. */
        private const val ON_OPEN_UNLOCK_MINUTES = 1440
        private const val KEY_PROGRESS = "progress"
        private const val KEY_FINISHED_STEPS = "finished_steps"
        private const val KEY_STEP = "step"
        private const val KEY_UNLOCK_MS = "unlock_ms"
        private const val KEY_STEP_STATES = "step_states"
        private const val KEY_DRAFTS = "drafts"
        private const val KEY_LOST_WAIT_STEP = "lost_wait_step"
        private const val KEY_LOST_WAIT_ENDS_AT = "lost_wait_ends_at"
        private const val PROCEED_LIMIT_PREFS = "proceed_limits"
        private const val URGE_SURF_PREFS = "urge_surf"
        private const val KEY_UNLOCK_STREAK = "unlock_streak"
        private const val KEY_RECENT_UNLOCKS = "recent_unlocks"
        private const val KEY_LAST_UNLOCK_ENDS_AT = "last_unlock_ends_at"
        private const val RECENT_UNLOCKS_RESET_MS = 2 * 60 * 60_000L
        private const val MIN_FOCUS_GOAL_MINUTES = 15
        private const val MAX_FOCUS_GOAL_MINUTES = 24 * 60
        private const val SCRIM_FADE_MS = 220L
        private const val CARD_ENTER_MS = 420L
        private const val MESSAGE_ENTER_DELAY_MS = 140L
        private const val MESSAGE_ENTER_MS = 600L
        private const val LAYOUT_TRANSITION_MS = 320L
        private val EMPHASIZED_EASE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    }
}
