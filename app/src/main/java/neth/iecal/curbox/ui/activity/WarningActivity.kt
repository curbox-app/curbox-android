package neth.iecal.curbox.ui.activity

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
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
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.TextView
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.transition.ChangeBounds
import androidx.transition.Fade
import androidx.transition.TransitionSet
import androidx.transition.TransitionManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.Constants
import neth.iecal.curbox.nfc.NfcUnlockUtils
import neth.iecal.curbox.R
import neth.iecal.curbox.api.ApiAuthStore
import neth.iecal.curbox.api.ApiRestrictionPolicy
import neth.iecal.curbox.api.ExternalUnlockAttempt
import neth.iecal.curbox.api.ExternalUnlockProviders
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.blockers.KeywordBlocker
import neth.iecal.curbox.blockers.ReelBlocker
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.models.ExternalUnlockCondition
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.databinding.DialogWarningOverlayBinding
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.FocusGoalProgress
import neth.iecal.curbox.utils.FriendUnlock
import neth.iecal.curbox.utils.TimeTools
import java.util.Calendar
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.anti_stimulants.MindfulMessage
import neth.iecal.curbox.data.models.UrgeSurfConfig
import neth.iecal.curbox.ui.PermissionDisclosure

class WarningActivity : AppCompatActivity() {

    private val externalAttempt = ExternalUnlockAttempt()
    private var externalWarningConfig: AppBlockerWarningScreenConfig? = null
    private var externalApproval = false
    private var externalCheckInProgress = false
    private var externalCondition: ExternalUnlockCondition? = null
    private val externalLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val condition = externalCondition
        val revision = ApiAuthStore.revision(this)
        val valid = externalAttempt.consume(
            runCatching { result.data?.getStringExtra(ExternalUnlockProviders.EXTRA_REQUEST_ID) }.getOrNull(),
            result.resultCode == RESULT_OK,
            SystemClock.elapsedRealtime(),
            revision
        )
        lifecycleScope.launch {
            try {
                if (valid && condition != null &&
                    externalWarningStillCurrent(condition) &&
                    revision == ApiAuthStore.revision(this@WarningActivity) &&
                    ExternalUnlockProviders.isAvailable(this@WarningActivity, condition)) {
                    externalApproval = true
                    if (binding.btnProceed.isEnabled) binding.btnProceed.performClick()
                    externalApproval = false
                } else {
                    Toast.makeText(this@WarningActivity, R.string.warning_external_denied, Toast.LENGTH_LONG).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
                Toast.makeText(this@WarningActivity, R.string.warning_external_unavailable, Toast.LENGTH_LONG).show()
            } finally {
                externalCheckInProgress = false
                externalApproval = false
            }
        }
    }

    private suspend fun externalWarningStillCurrent(condition: ExternalUnlockCondition): Boolean {
        if (!ExternalUnlockProviders.isRegistered(this, condition)) return false
        val settings = DataStoreManager(this).settings.first()
        val target = intent.getStringExtra("result_id") ?: return false
        val expected = externalWarningConfig ?: return false
        return ApiRestrictionPolicy.warningStillCurrent(settings, intent.getIntExtra("mode", 0), target, expected)
    }

    private fun checkExternalRequirement(condition: ExternalUnlockCondition) {
        if (externalCheckInProgress) return
        externalCheckInProgress = true
        lifecycleScope.launch {
            try {
                if (!externalWarningStillCurrent(condition)) {
                    externalCheckInProgress = false
                    Toast.makeText(this@WarningActivity, R.string.warning_external_unavailable, Toast.LENGTH_LONG).show()
                    return@launch
                }
                val requestId = java.util.UUID.randomUUID().toString()
                externalAttempt.start(requestId, SystemClock.elapsedRealtime(), ApiAuthStore.revision(this@WarningActivity))
                externalLauncher.launch(ExternalUnlockProviders.checkIntent(condition, requestId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                externalAttempt.clear()
                externalCheckInProgress = false
                CrashLogger(applicationContext).logNonFatalError(e)
                Toast.makeText(this@WarningActivity, R.string.warning_external_unavailable, Toast.LENGTH_LONG).show()
            }
        }
    }

    private var proceedTimer: CountDownTimer? = null
    private var countdownAnimator: ValueAnimator? = null
    private var breathAnimator: ValueAnimator? = null
    private var isCancelable = true
    private var isProceedBlocked = false
    private var lastImeBottom = -1
    private var isTimeStepPending = false

    private var vibrator: Vibrator? = null

    private var isQrScanned = false
    private var isNfcScanned = false
    private var nfcReaderActive = false
    private var nfcTapDialog: AlertDialog? = null
    private var isFriendPhraseAccepted = false
    private var acceptedFriendPhrase: Long? = null
    private var scannedValidDuration = -1L
    private var adaptiveMathChallenge: AdaptiveMathChallenge? = null
    private var isAdaptiveMathComplete = false
    private var mathRetryTimer: CountDownTimer? = null
    private var mathRetryEndsAtMs = 0L
    private var isFocusGoalRequired = false
    private var isFocusGoalVerified = true
    private var isPrimaryUnlockActionReady = false
    private var isConfirmOnly = false
    private var isOpenedInApp = false
    private var isUnlockMethodLost = false
    private var lostUnlockMethodTimer: CountDownTimer? = null

    private lateinit var binding: DialogWarningOverlayBinding
    private val barcodeLauncher = registerForActivityResult(
        ScanContract()
    ) { result ->
        if (result.contents == null) {
            Toast.makeText(this@WarningActivity, R.string.warning_cancelled, Toast.LENGTH_LONG).show()
        } else {
            val warningScreenConfig = Gson().fromJson<AppBlockerWarningScreenConfig>(
                intent.getStringExtra("warning_config"),
                AppBlockerWarningScreenConfig::class.java
            )
            if (warningScreenConfig.qrKeys.containsKey(result.contents)) {
                isQrScanned = true
                scannedValidDuration = warningScreenConfig.qrKeys[result.contents] ?: -1L
                animateLayoutChange()
                
                setPrimaryUnlockActionReady(true)
                binding.btnProceed.setText(R.string.proceed)
                
                if (scannedValidDuration == -1L && canPickUnlockTime(warningScreenConfig)) {
                    showMinsPicker()
                } else {
                    binding.minsPicker.visibility = View.GONE
                }
            } else {
                 Toast.makeText(this@WarningActivity, R.string.warning_invalid_qr, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableSystemTransitions()
        mathRetryEndsAtMs = savedInstanceState?.getLong(KEY_MATH_RETRY_ENDS_AT_MS) ?: 0L
        sendWarningScreenVisibility(true)

        val mode = intent.getIntExtra("mode", 0)
        isConfirmOnly = intent.getBooleanExtra(EXTRA_CONFIRM_ONLY, false)
        isOpenedInApp = intent.getBooleanExtra(EXTRA_OPENED_IN_APP, false)

        val warningScreenConfig = Gson().fromJson<AppBlockerWarningScreenConfig>(
            intent.getStringExtra("warning_config"),
            AppBlockerWarningScreenConfig::class.java
        )

        externalCondition = warningScreenConfig.externalUnlockCondition
        externalWarningConfig = warningScreenConfig
        val targetId = intent.getStringExtra("result_id") ?: ""
        var isProceedLimitExceeded = false
        var timeUntilNextProceedMn = 0L
        var proceedsLeft = -1

        if (warningScreenConfig.proceedLimitEnabled && targetId.isNotEmpty()) {
            val limitPrefs = getSharedPreferences("proceed_limits", Context.MODE_PRIVATE)
            val historyString = limitPrefs.getString("proceeds_$targetId", "") ?: ""
            val history = historyString.split(",").mapNotNull { it.toLongOrNull() }.toMutableList()

            val nowTime = System.currentTimeMillis()
            val windowMillis = warningScreenConfig.proceedsTimeWindowMn * 60_000L
            val validHistory = history.filter { nowTime - it < windowMillis }

            if (validHistory.size >= warningScreenConfig.allowedProceeds) {
                isProceedLimitExceeded = true
                val oldestProceed = validHistory.minOrNull() ?: nowTime
                val expirationTime = if (windowMillis > Long.MAX_VALUE - oldestProceed) {
                    Long.MAX_VALUE
                } else {
                    oldestProceed + windowMillis
                }
                timeUntilNextProceedMn = (expirationTime - nowTime + 59_999) / 60_000L
            } else {
                proceedsLeft = warningScreenConfig.allowedProceeds - validHistory.size
            }
        }

        if (warningScreenConfig.vibrateAndIncBrightness) {
            val layoutParams = window.attributes
            layoutParams.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            window.attributes = layoutParams

            triggerRandomizedVibration(maxOf(3000L, (warningScreenConfig.proceedDelayInSecs / 2) * 1000L))
        }

        binding = DialogWarningOverlayBinding.inflate(layoutInflater)
        // "Never unlock" protects the blocked content, not the switch that turns the blocker off.
        val isProceedDisabled = warningScreenConfig.isProceedDisabled && !isConfirmOnly
        isFocusGoalRequired = warningScreenConfig.isFocusGoalRequirementEnabled
        isFocusGoalVerified = !isFocusGoalRequired
        if (isFocusGoalRequired &&
            !isProceedDisabled &&
            !isProceedLimitExceeded
        ) {
            setupFocusGoalRequirement(warningScreenConfig)
        }
        val isHomePressRequested = intent.getBooleanExtra("is_press_home", false)
        // Holds the fixed unlock length. Without a wait, the timer below shows the picker right away.
        binding.minsPicker.setValue(
            (warningScreenConfig.timeInterval / 60_000L)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        )
        isCancelable =
            mode != Constants.WARNING_SCREEN_MODE_APP_BLOCKER || isHomePressRequested ||
                isConfirmOnly || isOpenedInApp

        if (isProceedDisabled || isProceedLimitExceeded) {
            binding.btnProceed.visibility = View.GONE
            binding.btnCancel.setText(R.string.okay)
            if (isProceedLimitExceeded) {
                binding.proceedSeconds.visibility = View.VISIBLE
                binding.proceedSeconds.text = getString(R.string.warning_proceed_limit_reached, warningScreenConfig.allowedProceeds, warningScreenConfig.proceedsTimeWindowMn, timeUntilNextProceedMn)
            } else {
                binding.proceedSeconds.visibility = View.GONE
            }

        } else {
            if (proceedsLeft >= 0) {
                binding.proceedsLeft.visibility = View.VISIBLE
                binding.proceedsLeft.text = getString(R.string.warning_proceeds_left, proceedsLeft, warningScreenConfig.allowedProceeds)
            }
            val proceedDelayMs = warningScreenConfig.proceedDelayInSecs * 1000L
            if (proceedDelayMs > 0) startCountdown(proceedDelayMs)
            proceedTimer =
                object : CountDownTimer(proceedDelayMs, 1000) {
                    override fun onTick(millisUntilFinished: Long) {
                        showCountdownSeconds(((millisUntilFinished + 999L) / 1000L).toInt())
                    }

                    override fun onFinish() {
                        animateLayoutChange()
                        countdownAnimator?.cancel()
                        binding.countdownContainer.visibility = View.GONE
                        stopBreathing()
                        binding.btnProceed.let { button ->
                            val canChooseTime = canPickUnlockTime(warningScreenConfig) &&
                                !warningScreenConfig.isQrUnlockRequirementEnabled &&
                                !warningScreenConfig.isNfcUnlockRequirementEnabled &&
                                !warningScreenConfig.isFriendUnlockRequirementEnabled &&
                                warningScreenConfig.isDynamicIntervalSettingAllowed
                            // A challenge gets the user's full attention first. The time is picked on its own step after.
                            isTimeStepPending = canChooseTime && (
                                warningScreenConfig.isIntentRequirementEnabled ||
                                    warningScreenConfig.isTypingRequirementEnabled ||
                                    warningScreenConfig.isAdaptiveMathRequirementEnabled
                                )
                            if (canChooseTime && !isTimeStepPending) {
                                showMinsPicker()
                            }

                            if (warningScreenConfig.isIntentRequirementEnabled) {
                                binding.intentInputLayout.visibility = View.VISIBLE
                                setPrimaryUnlockActionReady(false)
                                button.setText(challengeDoneLabel())

                                val minLength = warningScreenConfig.minIntentLength.coerceAtLeast(1)
                                fun updateIntentInputState(length: Int) {
                                    setPrimaryUnlockActionReady(length >= minLength)
                                    binding.intentInputLayout.helperText = if (length < minLength) {
                                        resources.getQuantityString(
                                            R.plurals.warning_intent_chars_needed,
                                            minLength,
                                            minLength,
                                            minLength - length
                                        )
                                    } else {
                                        null
                                    }
                                }
                                binding.intentInputEdit.doAfterTextChanged { s ->
                                    updateIntentInputState(s?.toString()?.trim()?.length ?: 0)
                                }
                                updateIntentInputState(binding.intentInputEdit.text.toString().trim().length)
                            } else if (warningScreenConfig.isTypingRequirementEnabled) {
                                // Text pasted while configuring the challenge may contain CRLF
                                // line endings, while Android keyboards insert LF. Treat them as
                                // the same so visually identical multiline text can be unlocked.
                                val requiredSentence = warningScreenConfig.typingSentence
                                    .replace("\r\n", "\n")
                                    .replace('\r', '\n')
                                binding.typingTargetSentence.visibility = View.VISIBLE
                                binding.typingTargetSentence.text =
                                    getString(R.string.warning_typing_quote, requiredSentence)
                                binding.typingInputLayout.visibility = View.VISIBLE
                                setPrimaryUnlockActionReady(false)
                                button.setText(challengeDoneLabel())

                                val mismatchColor = MaterialColors.getColor(
                                    binding.typingInputEdit,
                                    com.google.android.material.R.attr.colorError
                                )
                                binding.typingInputEdit.doAfterTextChanged { s ->
                                    val entered = s ?: return@doAfterTextChanged
                                    entered.getSpans(
                                        0,
                                        entered.length,
                                        ForegroundColorSpan::class.java
                                    ).forEach(entered::removeSpan)

                                    entered.indices.forEach { index ->
                                        if (
                                            index >= requiredSentence.length ||
                                            entered[index] != requiredSentence[index]
                                        ) {
                                            entered.setSpan(
                                                ForegroundColorSpan(mismatchColor),
                                                index,
                                                index + 1,
                                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                            )
                                        }
                                    }
                                    setPrimaryUnlockActionReady(
                                        entered.toString() == requiredSentence
                                    )
                                }
                            } else if (warningScreenConfig.isAdaptiveMathRequirementEnabled) {
                                setupAdaptiveMathChallenge(
                                    warningScreenConfig.adaptiveMathQuestionCount,
                                    warningScreenConfig.adaptiveMathStartingLevel
                                )
                            } else if (warningScreenConfig.isQrUnlockRequirementEnabled && !isQrScanned) {
                                button.text = getString(R.string.warning_scan_qr_code)
                                setPrimaryUnlockActionReady(true)
                                showLostUnlockMethodOption(warningScreenConfig)
                            } else if (warningScreenConfig.isNfcUnlockRequirementEnabled && !isNfcScanned) {
                                button.text = getString(R.string.warning_scan_nfc_tag)
                                setPrimaryUnlockActionReady(true)
                                showLostUnlockMethodOption(warningScreenConfig)
                            } else if (warningScreenConfig.isFriendUnlockRequirementEnabled &&
                                !isFriendPhraseAccepted
                            ) {
                                setupFriendPhrase(warningScreenConfig)
                                showLostUnlockMethodOption(warningScreenConfig)
                            } else if (warningScreenConfig.externalUnlockCondition != null) {
                                button.setText(R.string.warning_external_check)
                                setPrimaryUnlockActionReady(true)
                                showLostUnlockMethodOption(warningScreenConfig)
                            } else {
                                button.setText(R.string.proceed)
                                setPrimaryUnlockActionReady(true)
                            }
                        }
                        binding.proceedSeconds.visibility = View.GONE
                        if (!isProceedBlocked) binding.btnProceed.visibility = View.VISIBLE
                    }
                }.start()
        }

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
        binding.warningFrame.setOnClickListener { if (isCancelable) cancelWarning() }
        onBackPressedDispatcher.addCallback(this) { if (isCancelable) cancelWarning() }

        val warningMessage = warningScreenConfig.message.randomOrNull()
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
            if (isFocusGoalRequired &&
                !isFocusGoalVerified
            ) {
                return@setOnClickListener
            }

            if (warningScreenConfig.isAdaptiveMathRequirementEnabled &&
                !isAdaptiveMathComplete
            ) {
                submitAdaptiveMathAnswer()
                return@setOnClickListener
            }

            if (isTimeStepPending) {
                showTimeStep(warningScreenConfig)
                return@setOnClickListener
            }

            if (warningScreenConfig.isQrUnlockRequirementEnabled && !isQrScanned) {
                val options = ScanOptions()
                options.setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                options.setPrompt(getString(R.string.warning_scan_qr_code_prompt))
                options.setCameraId(0) // Use a specific camera of the device
                options.setBeepEnabled(false)
                options.setBarcodeImageEnabled(true)
                options.setCaptureActivity(neth.iecal.curbox.ui.activity.PortraitCaptureActivity::class.java)
                PermissionDisclosure.CAMERA_SCAN.showIfNeeded(this) { barcodeLauncher.launch(options) }
                return@setOnClickListener
            }

            if (warningScreenConfig.isNfcUnlockRequirementEnabled && !isNfcScanned) {
                startNfcUnlockScan(warningScreenConfig)
                return@setOnClickListener
            }

            if (warningScreenConfig.isFriendUnlockRequirementEnabled && !isFriendPhraseAccepted) {
                submitFriendPhrase(warningScreenConfig)
                return@setOnClickListener
            }

            warningScreenConfig.externalUnlockCondition?.let { condition ->
                if (!externalApproval && !isUnlockMethodLost) {
                    checkExternalRequirement(condition)
                    return@setOnClickListener
                }
                externalApproval = false
            }

            if (warningScreenConfig.proceedLimitEnabled && targetId.isNotEmpty()) {
                val limitPrefs = getSharedPreferences("proceed_limits", Context.MODE_PRIVATE)
                val historyString = limitPrefs.getString("proceeds_$targetId", "") ?: ""
                val history = historyString.split(",").mapNotNull { it.toLongOrNull() }.toMutableList()
                val nowTime = System.currentTimeMillis()
                val windowMillis = warningScreenConfig.proceedsTimeWindowMn * 60_000L
                val validHistory = history.filter { nowTime - it < windowMillis }.toMutableList()
                
                if (validHistory.size >= warningScreenConfig.allowedProceeds) {
                    binding.btnProceed.isEnabled = false
                    return@setOnClickListener
                }
                validHistory.add(nowTime)
                limitPrefs.edit { putString("proceeds_$targetId", validHistory.joinToString(",")) }
            }

            if (warningScreenConfig.isIntentRequirementEnabled) {
                val intentText = binding.intentInputEdit.text.toString().trim()
                if (intentText.length < warningScreenConfig.minIntentLength.coerceAtLeast(1)) {
                    return@setOnClickListener
                }
            }

            if (warningScreenConfig.isIntentRequirementEnabled && !isConfirmOnly) {
                val intentText = binding.intentInputEdit.text.toString().trim()
                val pkg = if (mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER) {
                    intent.getStringExtra("launch_package") ?: targetId
                } else {
                    targetId
                }
                val time = binding.minsPicker.getValue() * 60_000L
                
                CoroutineScope(Dispatchers.IO).launch {
                    val log = neth.iecal.curbox.data.db.IntentLogEntity(
                        timestamp = System.currentTimeMillis(),
                        packageName = pkg,
                        intentText = intentText,
                        unlockedDurationMs = time
                    )
                    neth.iecal.curbox.data.db.AppDatabase.getInstance(this@WarningActivity).intentLogDao().insert(log)
                }

                val broadcastIntent = Intent(MindfulMessage.ADD_NEW_INTENT)
                broadcastIntent.putExtra("package_name", pkg)
                broadcastIntent.putExtra("intent_text", intentText)
                broadcastIntent.putExtra("duration_ms", time)
                sendBroadcast(broadcastIntent)
            }

            acceptedFriendPhrase?.let { FriendUnlock.markUsed(this, it) }
            recordUnlock()
            if (!isConfirmOnly) {
                recordRecentUnlock(
                    when {
                        warningScreenConfig.isOnOpenConfig -> 0L
                        scannedValidDuration != -1L -> scannedValidDuration
                        else -> binding.minsPicker.getValue() * 60_000L
                    }
                )
            }

            if (isConfirmOnly) {
                setResult(RESULT_OK)
                closeWarningScreen()
                return@setOnClickListener
            }

            if (mode == Constants.WARNING_SCREEN_MODE_VIEW_BLOCKER) {
                intent.getStringExtra("result_id")
                    ?.let { it1 ->
                        sendRefreshRequest(
                            it1,
                            ReelBlocker.INTENT_ACTION_REFRESH_REEL_BLOCKER_COOLDOWN,
                            unlockMinutes()
                        )
                    }
            }

            // Tells the unlock sheet to show the next group's warning, if another one blocks too.
            if (isOpenedInApp) setResult(RESULT_OK)

            if (mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER && isOpenedInApp) {
                intent.getStringExtra("result_id")?.let { groupId ->
                    sendRefreshRequest(groupId, AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN, unlockMinutes())
                }
                closeWarningScreen()
                return@setOnClickListener
            }

            if (mode == Constants.WARNING_SCREEN_MODE_APP_BLOCKER) {
                intent.getStringExtra("result_id")
                    ?.let { it1 ->
                        // The friend's time is a promise to them, so it also ends an "on each open" unlock.
                        val finalTime = if (warningScreenConfig.isOnOpenConfig && acceptedFriendPhrase == null) {
                            1440
                        } else {
                            unlockMinutes()
                        }
                        binding.btnProceed.isEnabled = false
                        sendRefreshRequest(
                            it1,
                            AppBlocker.INTENT_ACTION_REFRESH_APP_BLOCKER_COOLDOWN,
                            finalTime,
                            onDelivered = {
                                try {
                                    val launchPackage = intent.getStringExtra("launch_package") ?: it1
                                    packageManager.getLaunchIntentForPackage(launchPackage)
                                        ?.let(::startActivity)
                                } finally {
                                    closeWarningScreen()
                                }
                            }
                        )
                        return@setOnClickListener
                    }
            }

            if (mode == Constants.WARNING_SCREEN_MODE_KEYWORD_BLOCKER) {
                intent.getStringExtra("result_id")
                    ?.let { it1 ->
                        sendRefreshRequest(
                            it1,
                            KeywordBlocker.INTENT_ACTION_REFRESH_KEYWORD_BLOCKER_COOLDOWN,
                            unlockMinutes()
                        )
                    }
            }

            closeWarningScreen()
        }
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
        binding.btnStruggling.setOnClickListener {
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

        lifecycleScope.launch {
            try {
                val config = DataStoreManager(applicationContext).settings.first().urgeSurfConfig
                val isRepeated = config.isAutoOfferEnabled &&
                    unlockStreak() >= UrgeSurfConfig.AUTO_OFFER_UNLOCK_COUNT
                if (!config.isButtonEnabled && !isRepeated) return@launch
                animateLayoutChange()
                binding.urgeSurfOffer.visibility = if (isRepeated) View.VISIBLE else View.GONE
                binding.btnStruggling.visibility = View.VISIBLE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            }
        }
    }

    /** Codes, tags, and a friend's phrase can bring their own time. Otherwise the picker holds it. */
    private fun unlockMinutes(): Int =
        if (scannedValidDuration != -1L) (scannedValidDuration / 60_000L).toInt()
        else binding.minsPicker.getValue()

    private fun setupFriendPhrase(config: AppBlockerWarningScreenConfig) {
        binding.friendPhraseLayout.visibility = View.VISIBLE
        binding.btnAskFriend.visibility = View.VISIBLE
        binding.btnAskFriend.setOnClickListener { askFriend(config) }
        binding.btnProceed.setText(R.string.warning_friend_check)
        fun updateReadiness() = setPrimaryUnlockActionReady(
            FriendUnlock.wordsIn(binding.friendPhraseEdit.text.toString()).size == FriendUnlock.WORD_COUNT
        )
        binding.friendPhraseEdit.doAfterTextChanged {
            binding.friendPhraseLayout.error = null
            if (!isFriendPhraseAccepted) updateReadiness()
        }
        binding.friendPhraseEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && binding.btnProceed.isEnabled) {
                binding.btnProceed.performClick()
                true
            } else {
                false
            }
        }
        updateReadiness()
    }

    private fun submitFriendPhrase(config: AppBlockerWarningScreenConfig) {
        val result = FriendUnlock.check(
            this,
            config.friendUnlockKey,
            binding.friendPhraseEdit.text.toString()
        )
        if (result is FriendUnlock.Result.Valid && result.turnsBlockOff == isConfirmOnly) {
            acceptFriendPhrase(config, result)
            return
        }
        binding.friendPhraseLayout.error = getString(
            when (result) {
                is FriendUnlock.Result.Valid ->
                    if (isConfirmOnly) R.string.warning_friend_not_for_turning_off
                    else R.string.warning_friend_only_for_turning_off
                FriendUnlock.Result.Expired -> R.string.warning_friend_expired
                FriendUnlock.Result.Used -> R.string.warning_friend_used
                FriendUnlock.Result.Wrong -> R.string.warning_friend_wrong
            }
        )
        shake(binding.friendPhraseLayout)
    }

    private fun acceptFriendPhrase(
        config: AppBlockerWarningScreenConfig,
        result: FriendUnlock.Result.Valid
    ) {
        acceptedFriendPhrase = result.phrase
        finishFriendStep()
        binding.btnLostUnlockMethod.visibility = View.GONE
        binding.btnProceed.setText(R.string.proceed)
        if (result.turnsBlockOff) return

        scannedValidDuration = result.unlockMs
        val endsOnLeaving = config.isOnOpenConfig &&
            intent.getIntExtra("mode", 0) == Constants.WARNING_SCREEN_MODE_APP_BLOCKER
        binding.friendPhraseAccepted.text = getString(
            if (endsOnLeaving) R.string.warning_friend_accepted_until_leaving
            else R.string.warning_friend_accepted,
            TimeTools.formatTime(result.unlockMs, showSeconds = false)
        )
        binding.friendPhraseAccepted.visibility = View.VISIBLE
    }

    private fun finishFriendStep() {
        isFriendPhraseAccepted = true
        WindowInsetsControllerCompat(window, binding.friendPhraseEdit).hide(WindowInsetsCompat.Type.ime())
        animateLayoutChange()
        binding.friendPhraseLayout.visibility = View.GONE
        binding.btnAskFriend.visibility = View.GONE
    }

    private fun askFriend(config: AppBlockerWarningScreenConfig) {
        val url = FriendUnlock.askUrl(config.friendUnlockKey)
        val message = if (isConfirmOnly) {
            getString(R.string.warning_friend_ask_turn_off_message, url)
        } else {
            val appName = intent.getStringExtra("launch_package")?.let { packageName ->
                runCatching {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0))
                }.getOrNull()
            } ?: getString(R.string.warning_friend_blocked_app)
            getString(R.string.warning_friend_ask_message, appName, url)
        }
        val share = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, message)
        startActivity(Intent.createChooser(share, null))
    }

    private fun setupAdaptiveMathChallenge(questionCount: Int, startingLevel: Int) {
        val challenge = AdaptiveMathChallenge(
            requiredAnswers = questionCount.coerceIn(
                MIN_ADAPTIVE_MATH_QUESTIONS,
                MAX_ADAPTIVE_MATH_QUESTIONS
            ),
            startingDifficulty = startingLevel.coerceIn(
                MIN_ADAPTIVE_MATH_LEVEL,
                MAX_ADAPTIVE_MATH_LEVEL
            )
        )
        adaptiveMathChallenge = challenge
        binding.mathProgress.visibility = View.VISIBLE
        binding.mathProblem.visibility = View.VISIBLE
        binding.mathInputLayout.visibility = View.VISIBLE
        setPrimaryUnlockActionReady(true)
        binding.btnProceed.setText(R.string.warning_math_check_answer)
        binding.mathInputEdit.doAfterTextChanged {
            binding.mathInputLayout.error = null
        }
        binding.mathInputEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                binding.btnProceed.performClick()
                true
            } else {
                false
            }
        }
        showAdaptiveMathProblem(challenge)
        if (isMathRetryWaiting()) startMathRetryCountdown()
    }

    private fun submitAdaptiveMathAnswer() {
        if (isMathRetryWaiting()) return
        val challenge = adaptiveMathChallenge ?: return
        val answer = binding.mathInputEdit.text
            ?.toString()
            ?.trim()
            ?.replace(',', '.')
            ?.toBigDecimalOrNull()
        if (answer == null) {
            binding.mathInputLayout.error = getString(R.string.warning_math_answer_required)
            shake(binding.mathInputLayout)
            return
        }

        val result = challenge.submit(answer)
        if (result.isComplete) {
            animateLayoutChange()
            isAdaptiveMathComplete = true
            binding.mathProblem.visibility = View.GONE
            binding.mathInputLayout.visibility = View.GONE
            binding.mathProgress.text = getString(
                R.string.warning_math_progress,
                result.solvedCount,
                challenge.requiredAnswers
            )
            binding.btnProceed.setText(challengeDoneLabel())
            return
        }

        binding.mathInputEdit.text?.clear()
        if (!result.wasCorrect) {
            binding.mathInputLayout.error = getString(R.string.warning_math_incorrect)
            shake(binding.mathInputLayout)
            mathRetryEndsAtMs = SystemClock.elapsedRealtime() + MATH_RETRY_DELAY_MS
            startMathRetryCountdown()
        }
        showAdaptiveMathProblem(challenge)
        slideIn(binding.mathProblem)
    }

    private fun isMathRetryWaiting(): Boolean = SystemClock.elapsedRealtime() < mathRetryEndsAtMs

    private fun startMathRetryCountdown() {
        mathRetryTimer?.cancel()
        val remainingMs = (mathRetryEndsAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        setPrimaryUnlockActionReady(false)
        showMathRetryRemaining(remainingMs)
        mathRetryTimer = object : CountDownTimer(remainingMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                showMathRetryRemaining(millisUntilFinished)
            }

            override fun onFinish() {
                mathRetryEndsAtMs = 0L
                mathRetryTimer = null
                binding.btnProceed.setText(R.string.warning_math_check_answer)
                setPrimaryUnlockActionReady(true)
            }
        }.start()
    }

    private fun showMathRetryRemaining(remainingMs: Long) {
        val seconds = ((remainingMs + 999L) / 1000L).toInt()
        binding.btnProceed.text = resources.getQuantityString(
            R.plurals.warning_math_retry_in,
            seconds,
            seconds
        )
    }

    private fun showAdaptiveMathProblem(challenge: AdaptiveMathChallenge) {
        binding.mathProgress.text = getString(
            R.string.warning_math_progress,
            challenge.solvedCount,
            challenge.requiredAnswers
        )
        binding.mathProblem.text = challenge.currentProblem.expression
    }

    private fun showLostUnlockMethodOption(config: AppBlockerWarningScreenConfig) {
        if (!isConfirmOnly) return
        animateLayoutChange()
        binding.btnLostUnlockMethod.visibility = View.VISIBLE
        binding.btnLostUnlockMethod.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.warning_lost_unlock_method_title)
                .setMessage(R.string.warning_lost_unlock_method_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.warning_lost_unlock_method_confirm) { _, _ ->
                    startLostUnlockMethodWait(config)
                }
                .show()
        }
    }

    private fun startLostUnlockMethodWait(config: AppBlockerWarningScreenConfig) {
        if (lostUnlockMethodTimer != null) return
        binding.btnLostUnlockMethod.isEnabled = false
        lostUnlockMethodTimer = object : CountDownTimer(LOST_UNLOCK_METHOD_WAIT_MS, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val seconds = (millisUntilFinished + 999L) / 1000L
                binding.btnLostUnlockMethod.text = getString(
                    R.string.warning_lost_unlock_method_wait,
                    seconds / 60,
                    seconds % 60
                )
            }

            override fun onFinish() {
                lostUnlockMethodTimer = null
                skipLostUnlockMethods(config)
            }
        }.start()
    }

    private fun skipLostUnlockMethods(config: AppBlockerWarningScreenConfig) {
        isUnlockMethodLost = true
        isQrScanned = true
        isNfcScanned = true
        scannedValidDuration = -1L
        stopNfcUnlockScan()
        if (config.isFriendUnlockRequirementEnabled) finishFriendStep()
        animateLayoutChange()
        binding.btnLostUnlockMethod.visibility = View.GONE
        binding.btnProceed.setText(R.string.proceed)
        if (canPickUnlockTime(config) && config.isDynamicIntervalSettingAllowed) {
            showMinsPicker()
        }
        setPrimaryUnlockActionReady(true)
    }

    private fun setPrimaryUnlockActionReady(isReady: Boolean) {
        isPrimaryUnlockActionReady = isReady
        val wasEnabled = binding.btnProceed.isEnabled
        binding.btnProceed.isEnabled = isReady &&
            !isMathRetryWaiting() &&
            (!isFocusGoalRequired || isFocusGoalVerified)
        if (!wasEnabled && binding.btnProceed.isEnabled && binding.btnProceed.isVisible) {
            pulse(binding.btnProceed)
        }
    }

    private fun challengeDoneLabel(): Int =
        if (isTimeStepPending) R.string.common_continue else R.string.proceed

    private fun showTimeStep(config: AppBlockerWarningScreenConfig) {
        isTimeStepPending = false
        currentFocus?.let { focused ->
            WindowInsetsControllerCompat(window, focused).hide(WindowInsetsCompat.Type.ime())
            focused.clearFocus()
        }
        animateLayoutChange()
        binding.intentInputLayout.visibility = View.GONE
        binding.typingTargetSentence.visibility = View.GONE
        binding.typingInputLayout.visibility = View.GONE
        binding.mathProgress.visibility = View.GONE
        if (config.isIntentRequirementEnabled) {
            binding.intentEcho.text = getString(
                R.string.warning_typing_quote,
                binding.intentInputEdit.text.toString().trim()
            )
            binding.intentEcho.visibility = View.VISIBLE
        }
        binding.timeStepTitle.visibility = View.VISIBLE
        showMinsPicker()
        binding.btnProceed.setText(R.string.proceed)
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
        if (durationMs >= MIN_BREATHING_DELAY_MS) startBreathing()
    }

    private fun showCountdownSeconds(seconds: Int) {
        binding.countdownValue.text = getString(R.string.warning_seconds_short, seconds)
        binding.countdownValue.contentDescription = getString(R.string.proceed_in, seconds)
    }

    // A slow paced circle gives the wait a purpose: one calm breath in, one breath out.
    private fun startBreathing() {
        binding.breathCircle.visibility = View.VISIBLE
        binding.breathCaption.visibility = View.VISIBLE
        binding.breathCaption.setText(R.string.warning_breathe_in)
        var isBreathingIn = true
        breathAnimator = ValueAnimator.ofFloat(1f, BREATH_SCALE).apply {
            duration = BREATH_HALF_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val scale = it.animatedValue as Float
                binding.breathCircle.scaleX = scale
                binding.breathCircle.scaleY = scale
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationRepeat(animation: Animator) {
                    isBreathingIn = !isBreathingIn
                    crossfadeText(
                        binding.breathCaption,
                        if (isBreathingIn) R.string.warning_breathe_in else R.string.warning_breathe_out
                    )
                }
            })
            start()
        }
    }

    private fun stopBreathing() {
        breathAnimator?.cancel()
        breathAnimator = null
        binding.breathCircle.visibility = View.GONE
        binding.breathCaption.visibility = View.GONE
    }

    private fun crossfadeText(view: TextView, textRes: Int) {
        view.animate().alpha(0f).setDuration(180L).withEndAction {
            view.setText(textRes)
            view.animate().alpha(1f).setDuration(320L).start()
        }.start()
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

    private fun shake(view: View) {
        val distance = resources.displayMetrics.density * 8f
        ObjectAnimator.ofFloat(
            view, View.TRANSLATION_X,
            0f, distance, -distance, distance * 0.6f, -distance * 0.6f, distance * 0.25f, 0f
        ).setDuration(400L).start()
    }

    private fun slideIn(view: View) {
        view.alpha = 0f
        view.translationX = resources.displayMetrics.density * 24f
        view.animate().alpha(1f).translationX(0f)
            .setDuration(250L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun setupFocusGoalRequirement(config: AppBlockerWarningScreenConfig) {
        binding.focusGoalStatus.visibility = View.VISIBLE
        binding.focusGoalStatus.setText(R.string.warning_focus_goal_checking)
        setPrimaryUnlockActionReady(isPrimaryUnlockActionReady)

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
                    setPrimaryUnlockActionReady(isPrimaryUnlockActionReady)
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
        isProceedBlocked = true
        binding.focusGoalStatus.text = message
        binding.btnProceed.visibility = View.GONE
        binding.btnCancel.setText(R.string.okay)
    }

    private fun startNfcUnlockScan(warningScreenConfig: AppBlockerWarningScreenConfig) {
        if (!NfcUnlockUtils.isNfcReady(this)) {
            Toast.makeText(this, R.string.nfc_unavailable, Toast.LENGTH_LONG).show()
            return
        }

        val enabled = NfcUnlockUtils.enableReader(this) { tag ->
            if (isNfcScanned) return@enableReader
            NfcUnlockUtils.feedback(this)
            val match = NfcUnlockUtils.keysFromTag(tag)
                .firstOrNull { warningScreenConfig.nfcKeys.containsKey(it) }
            if (match != null) {
                isNfcScanned = true
                scannedValidDuration = warningScreenConfig.nfcKeys[match] ?: -1L
                animateLayoutChange()
                setPrimaryUnlockActionReady(true)
                binding.btnProceed.setText(R.string.proceed)
                if (scannedValidDuration == -1L && canPickUnlockTime(warningScreenConfig)) {
                    showMinsPicker()
                } else {
                    binding.minsPicker.visibility = View.GONE
                }
                // Keep reader mode on while this screen is up. Disabling it
                // while the card is still against the phone lets Android
                // dispatch the same tag again and show its toast.
                nfcTapDialog?.dismiss()
                nfcTapDialog = null
            } else {
                Toast.makeText(this, R.string.warning_invalid_nfc, Toast.LENGTH_LONG).show()
            }
        }
        if (!enabled) {
            Toast.makeText(this, R.string.nfc_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        nfcReaderActive = true

        nfcTapDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nfc_tap_title)
            .setMessage(R.string.nfc_tap_message)
            .setNegativeButton(R.string.cancel) { _, _ -> stopNfcUnlockScan() }
            .setOnDismissListener { if (!isNfcScanned) stopNfcUnlockScan() }
            .show()
    }

    private fun stopNfcUnlockScan() {
        if (nfcReaderActive) {
            NfcUnlockUtils.disableReader(this)
            nfcReaderActive = false
        }
        nfcTapDialog?.dismiss()
        nfcTapDialog = null
    }

    override fun onPause() {
        super.onPause()
        stopNfcUnlockScan()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(KEY_MATH_RETRY_ENDS_AT_MS, mathRetryEndsAtMs)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        externalAttempt.clear()
        sendWarningScreenVisibility(false)
        super.onDestroy()
        stopNfcUnlockScan()
        proceedTimer?.cancel()
        countdownAnimator?.cancel()
        mathRetryTimer?.cancel()
        lostUnlockMethodTimer?.cancel()
        vibrator?.cancel()
        breathAnimator?.cancel()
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

    // Turning a blocker off has no unlock length to choose.
    private fun canPickUnlockTime(config: AppBlockerWarningScreenConfig): Boolean =
        !config.isOnOpenConfig && !isConfirmOnly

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
        private const val KEY_MATH_RETRY_ENDS_AT_MS = "math_retry_ends_at_ms"
        private const val URGE_SURF_PREFS = "urge_surf"
        private const val KEY_UNLOCK_STREAK = "unlock_streak"
        private const val KEY_RECENT_UNLOCKS = "recent_unlocks"
        private const val KEY_LAST_UNLOCK_ENDS_AT = "last_unlock_ends_at"
        private const val RECENT_UNLOCKS_RESET_MS = 2 * 60 * 60_000L
        private const val MATH_RETRY_DELAY_MS = 15_000L
        private const val MIN_ADAPTIVE_MATH_QUESTIONS = 1
        private const val MAX_ADAPTIVE_MATH_QUESTIONS = 10
        private const val MIN_ADAPTIVE_MATH_LEVEL = 1
        private const val MAX_ADAPTIVE_MATH_LEVEL = 10
        private const val MIN_FOCUS_GOAL_MINUTES = 15
        private const val MAX_FOCUS_GOAL_MINUTES = 24 * 60
        private const val SCRIM_FADE_MS = 220L
        private const val CARD_ENTER_MS = 420L
        private const val MESSAGE_ENTER_DELAY_MS = 140L
        private const val MESSAGE_ENTER_MS = 600L
        private const val LAYOUT_TRANSITION_MS = 320L
        private const val MIN_BREATHING_DELAY_MS = 4_000L
        private const val BREATH_HALF_CYCLE_MS = 4_000L
        private const val BREATH_SCALE = 1.5f
        private val EMPHASIZED_EASE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    }
}
