package neth.iecal.curbox.ui.activity.unlockstep

import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.ui.activity.WarningActivity

/** The user copies a sentence by hand. */
internal class TypingStep(screen: WarningActivity) : UnlockStep(UnlockTask.TYPING, screen) {
    override val unlocksWhenLast = true

    // Text pasted while configuring the challenge may contain CRLF line endings, while Android
    // keyboards insert LF. Treat them as the same so visually identical multiline text can be unlocked.
    private val sentence = config.typingSentence.replace("\r\n", "\n").replace('\r', '\n')
    private val isCopied get() = binding.typingInputEdit.text.toString() == sentence

    override fun show() {
        binding.typingTargetSentence.text = screen.getString(R.string.warning_typing_quote, sentence)
        binding.typingTargetSentence.isVisible = true
        binding.typingInputLayout.isVisible = true
        binding.btnProceed.setText(screen.continueLabel())
        binding.typingInputEdit.doAfterTextChanged { entered ->
            entered?.let(::markMistakes)
            setReady(isCopied)
        }
        setReady(isCopied)
    }

    override fun hide() {
        binding.typingTargetSentence.isVisible = false
        binding.typingInputLayout.isVisible = false
    }

    override fun submit() {
        if (isCopied) finish()
    }

    private fun markMistakes(entered: Editable) {
        val mistakeColor = MaterialColors.getColor(
            binding.typingInputEdit, com.google.android.material.R.attr.colorError
        )
        entered.getSpans(0, entered.length, ForegroundColorSpan::class.java).forEach(entered::removeSpan)
        entered.indices.forEach { index ->
            if (entered[index] != sentence.getOrNull(index)) {
                entered.setSpan(
                    ForegroundColorSpan(mistakeColor), index, index + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }
}
