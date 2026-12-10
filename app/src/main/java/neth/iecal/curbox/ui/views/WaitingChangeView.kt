package neth.iecal.curbox.ui.views

import android.content.Context
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.databinding.ViewWaitingChangeBinding
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.SettingsChangeDelayUtils
import neth.iecal.curbox.utils.WaitingChange

/**
 * Sits next to a rule whose weaker change is still waiting. It says that the rule keeps working,
 * what will change and when, and lets the user take the change back.
 */
class WaitingChangeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : MaterialCardView(context, attrs) {

    private val binding = ViewWaitingChangeBinding.inflate(LayoutInflater.from(context), this)
    private var change: WaitingChange? = null
    private val tick = Runnable { renderText() }

    init {
        isVisible = false
    }

    /** Follows the waiting change of a whole settings field for as long as [owner] lives. */
    fun bindTo(owner: LifecycleOwner, field: GatedSettingsField) {
        val dataStore = DataStoreManager(context)
        val text = WaitingChangeText(context)
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                dataStore.liveAndRequested
                    .map { settings ->
                        val waiting = settings.waitingChange(field)
                        waiting to if (waiting == null) emptyList() else text.details(field, settings)
                    }
                    .flowOn(Dispatchers.Default)
                    .distinctUntilChanged()
                    .collect { (waiting, details) ->
                        val container = parent as? ViewGroup
                        if (container?.isLaidOut == true && isVisible != (waiting != null)) {
                            TransitionManager.beginDelayedTransition(container, AutoTransition().setDuration(200))
                        }
                        show(waiting, details) {
                            owner.lifecycleScope.launch { dataStore.cancelPendingSettingsChange(field.name) }
                        }
                    }
            }
        }
    }

    fun show(waiting: WaitingChange?, details: List<String>, onUndo: () -> Unit) {
        change = waiting
        isVisible = waiting != null
        if (waiting == null) {
            removeCallbacks(tick)
            return
        }
        binding.textWaitingDetails.isVisible = details.isNotEmpty()
        binding.textWaitingDetails.text = details.joinToString("\n")
        binding.btnUndoWaiting.setText(
            when (waiting.effect) {
                WaitingChange.Effect.TURN_OFF -> R.string.waiting_keep_on
                WaitingChange.Effect.DELETE -> R.string.waiting_keep
                WaitingChange.Effect.EDIT -> R.string.waiting_undo
            }
        )
        binding.btnUndoWaiting.setOnClickListener { onUndo() }
        renderText()
    }

    private fun renderText() {
        removeCallbacks(tick)
        val waiting = change ?: return
        if (waiting.heldByLock) {
            // Only unlocking starts it, so there is no countdown to show.
            binding.textWaiting.setText(
                when (waiting.effect) {
                    WaitingChange.Effect.TURN_OFF -> R.string.waiting_turn_off_lock
                    WaitingChange.Effect.DELETE -> R.string.waiting_delete_lock
                    WaitingChange.Effect.EDIT -> R.string.waiting_edit_lock
                }
            )
            return
        }
        val remaining = waiting.remainingMs()
        binding.textWaiting.text = context.getString(
            when (waiting.effect) {
                WaitingChange.Effect.TURN_OFF -> R.string.waiting_turn_off
                WaitingChange.Effect.DELETE -> R.string.waiting_delete
                WaitingChange.Effect.EDIT -> R.string.waiting_edit
            },
            SettingsChangeDelayUtils.formatWait(remaining)
        )
        if (!isAttachedToWindow) return
        if (remaining > 0L) {
            // The text only changes when a whole minute has passed.
            postDelayed(tick, (remaining - 1L) % 60_000L + 1L)
        } else {
            SettingsChangeDelayUtils.applyDuePendingChangesAsync(context)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        renderText()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
