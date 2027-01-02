package neth.iecal.curbox.ui.activity.unlockstep

import android.content.Intent
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.utils.FriendUnlock
import org.json.JSONObject

/** The user types a phrase from their friend, who also picked how long the unlock lasts. */
internal class FriendStep(setup: UnlockTaskSetup, screen: WarningActivity) : UnlockStep(setup, screen) {
    override val canBeLost = true
    override val input: EditText get() = binding.friendPhraseEdit

    private var acceptedPhrase: Long? = null
    /** The phrase this step took unlocked something else while the card was closed. */
    private var isPhraseSpent = false
    private var watcher: TextWatcher? = null

    override fun show() {
        binding.friendPhraseLayout.isVisible = true
        binding.btnAskFriend.isVisible = true
        binding.btnAskFriend.setOnClickListener { askFriend() }
        binding.btnProceed.setText(R.string.warning_friend_check)
        binding.friendPhraseEdit.removeTextChangedListener(watcher)
        watcher = binding.friendPhraseEdit.doAfterTextChanged {
            binding.friendPhraseLayout.error = null
            updateReadiness()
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

    override fun hide() {
        binding.friendPhraseEdit.removeTextChangedListener(watcher)
        binding.friendPhraseEdit.text?.clear()
        binding.friendPhraseLayout.error = null
        binding.friendPhraseLayout.isVisible = false
        binding.btnAskFriend.isVisible = false
    }

    private fun updateReadiness() = setReady(
        FriendUnlock.wordsIn(binding.friendPhraseEdit.text.toString()).size == FriendUnlock.WORD_COUNT
    )

    override fun submit() {
        val result = FriendUnlock.check(
            screen, setup.friendUnlockKey, binding.friendPhraseEdit.text.toString()
        )
        // Two friend tasks can share a friend, and one phrase is one yes.
        val isTaken = result is FriendUnlock.Result.Valid &&
            screen.steps.any { it is FriendStep && it.acceptedPhrase == result.phrase }
        if (result is FriendUnlock.Result.Valid && !isTaken && result.turnsBlockOff == screen.isConfirmOnly) {
            acceptedPhrase = result.phrase
            finish(if (result.turnsBlockOff) UNLOCK_TIME_ASKED else result.unlockMs)
            return
        }
        binding.friendPhraseLayout.error = screen.getString(
            when (result) {
                is FriendUnlock.Result.Valid -> when {
                    isTaken -> R.string.warning_friend_used
                    screen.isConfirmOnly -> R.string.warning_friend_not_for_turning_off
                    else -> R.string.warning_friend_only_for_turning_off
                }
                FriendUnlock.Result.Expired -> R.string.warning_friend_expired
                FriendUnlock.Result.Used -> R.string.warning_friend_used
                FriendUnlock.Result.Wrong -> R.string.warning_friend_wrong
            }
        )
        screen.shake(binding.friendPhraseLayout)
    }

    private fun askFriend() {
        val url = FriendUnlock.askUrl(setup.friendUnlockKey)
        val message = if (screen.isConfirmOnly) {
            screen.getString(R.string.warning_friend_ask_turn_off_message, url)
        } else {
            val appName = screen.intent.getStringExtra("launch_package")?.let { packageName ->
                runCatching {
                    val packageManager = screen.packageManager
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0))
                }.getOrNull()
            } ?: screen.getString(R.string.warning_friend_blocked_app)
            screen.getString(R.string.warning_friend_ask_message, appName, url)
        }
        val share = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, message)
        screen.startActivity(Intent.createChooser(share, null))
    }

    /** A phrase only counts as used once it unlocked something, so leaving halfway does not waste it. */
    override fun onUnlock() {
        acceptedPhrase?.let { FriendUnlock.markUsed(screen, it) }
    }

    override fun stillCounts() = !isPhraseSpent

    override fun saveState(state: JSONObject) {
        acceptedPhrase?.let { state.put(KEY_ACCEPTED_PHRASE, it) }
    }

    override fun restoreState(state: JSONObject) {
        if (!state.has(KEY_ACCEPTED_PHRASE)) return
        val phrase = state.getLong(KEY_ACCEPTED_PHRASE)
        // One phrase is one yes, so a phrase another warning used since no longer counts here.
        if (FriendUnlock.isUsed(screen, phrase)) isPhraseSpent = true else acceptedPhrase = phrase
    }

    private companion object {
        const val KEY_ACCEPTED_PHRASE = "accepted_friend_phrase"
    }
}
