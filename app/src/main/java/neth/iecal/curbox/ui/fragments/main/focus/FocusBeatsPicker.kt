package neth.iecal.curbox.ui.fragments.main.focus

import android.graphics.drawable.Animatable
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isVisible
import com.google.android.material.tabs.TabLayout
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.ItemFocusBeatBinding
import neth.iecal.curbox.databinding.ViewFocusBeatsPickerBinding
import neth.iecal.curbox.services.FocusBeatsService
import neth.iecal.curbox.services.FocusBeatsStyle

/**
 * The focus beats switch and sounds, shared by the setup sheet and the focus screen's music button. Each
 * change is saved and played right away, so the user hears every sound while picking.
 *
 * The sounds are split into a few moods, so only a handful show at once. Until the user asks for them, only
 * the one picked now shows, unless [startOpen]. [resize] runs a change that may make the picker taller or
 * shorter, so the screen can animate it.
 */
class FocusBeatsPicker(
    private val binding: ViewFocusBeatsPickerBinding,
    private val viewModel: FocusViewModel,
    startOpen: Boolean,
    private val resize: (change: () -> Unit) -> Unit
) {
    private enum class Mood(@StringRes val label: Int) {
        BEATS(R.string.focus_beats_mood_beats),
        CALM(R.string.focus_beats_mood_calm),
        DREAMY(R.string.focus_beats_mood_dreamy),
        NATURE(R.string.focus_beats_mood_nature)
    }

    private val inflater = LayoutInflater.from(binding.root.context)
    private val lists = HashMap<Mood, LinearLayout>()
    private val rows = HashMap<FocusBeatsStyle, ItemFocusBeatBinding>()
    private var open = startOpen

    init {
        binding.switchBeats.isChecked = viewModel.focusBeatsEnabled.value
        // TalkBack says what the tap does, since the arrow alone does not.
        ViewCompat.replaceAccessibilityAction(
            binding.beatsCurrent.root, AccessibilityActionCompat.ACTION_CLICK,
            binding.root.context.getString(R.string.focus_beats_change), null
        )
        binding.beatsCurrent.root.setOnClickListener {
            resize {
                open = true
                update()
            }
        }
        update()

        binding.beatsRow.setOnClickListener { binding.switchBeats.toggle() }
        binding.switchBeats.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setFocusBeats(isChecked)
            resize {
                // Turning beats on is the moment to pick a sound.
                if (isChecked) open = true
                update()
            }
        }
    }

    private fun update() {
        val on = binding.switchBeats.isChecked
        if (on && open && rows.isEmpty()) addSounds()
        binding.beatsSummary.isVisible = !on
        binding.beatsChoices.isVisible = on && open
        binding.beatsCurrent.root.isVisible = on && !open
        showPicked()
    }

    private fun addSounds() {
        val picked = moodOf(viewModel.focusBeatsStyle)
        for (mood in Mood.values()) {
            val list = LinearLayout(binding.root.context).apply { orientation = LinearLayout.VERTICAL }
            lists[mood] = list
            binding.beatsLists.addView(list)
            binding.beatsMoods.addTab(binding.beatsMoods.newTab().setText(mood.label).setTag(mood), mood == picked)
        }
        for (style in FocusBeatsStyle.values()) {
            val list = lists.getValue(moodOf(style))
            val row = ItemFocusBeatBinding.inflate(inflater, list, true)
            rows[style] = row
            fill(row, style)
            row.beatEnd.setImageResource(R.drawable.ic_beats_playing)
            row.root.setOnClickListener { pick(style) }
        }
        showMood(picked)
        binding.beatsMoods.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val mood = tab.tag as Mood
                showMood(mood)
                lists.getValue(mood).apply {
                    alpha = 0f
                    animate().alpha(1f).setDuration(MOOD_FADE_MS)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    // The other moods still take up room, so the picker does not jump when the mood changes.
    private fun showMood(shown: Mood) {
        for ((mood, list) in lists) list.visibility = if (mood == shown) View.VISIBLE else View.INVISIBLE
    }

    private fun pick(style: FocusBeatsStyle) {
        if (style == viewModel.focusBeatsStyle) return
        binding.root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        viewModel.setFocusBeats(binding.switchBeats.isChecked, style)
        resize { showPicked() }
    }

    private fun showPicked() {
        val picked = viewModel.focusBeatsStyle
        for ((style, row) in rows) {
            val isPicked = style == picked
            row.root.isSelected = isPicked
            row.beatHint.isVisible = isPicked
            row.beatEnd.visibility = if (isPicked) View.VISIBLE else View.INVISIBLE
            (row.beatEnd.drawable as? Animatable)?.let { if (isPicked) it.start() else it.stop() }
        }
        binding.beatsCurrent.apply {
            fill(this, picked)
            root.isSelected = true
            beatHint.isVisible = true
            beatEnd.setImageResource(R.drawable.ic_chevron_down)
            beatEnd.visibility = View.VISIBLE
        }
    }

    private fun fill(row: ItemFocusBeatBinding, style: FocusBeatsStyle) {
        row.beatIcon.setImageResource(FocusBeatsService.iconOf(style))
        row.beatName.setText(FocusBeatsService.labelOf(style))
        row.beatHint.setText(FocusBeatsService.hintOf(style))
    }

    private fun moodOf(style: FocusBeatsStyle): Mood = when (style) {
        FocusBeatsStyle.SOFT_BEATS, FocusBeatsStyle.UPBEAT, FocusBeatsStyle.NIGHT_DRIVE, FocusBeatsStyle.JAZZ -> Mood.BEATS
        FocusBeatsStyle.GUITAR, FocusBeatsStyle.SOFT_PIANO, FocusBeatsStyle.CALM_DRIFT, FocusBeatsStyle.BROWN_NOISE -> Mood.CALM
        FocusBeatsStyle.DEEP_SPACE, FocusBeatsStyle.CHOIR, FocusBeatsStyle.NORTHERN_LIGHTS,
        FocusBeatsStyle.SINGING_BOWLS, FocusBeatsStyle.UNDERWATER -> Mood.DREAMY
        FocusBeatsStyle.RAIN, FocusBeatsStyle.OCEAN, FocusBeatsStyle.FOREST, FocusBeatsStyle.FIREPLACE -> Mood.NATURE
    }

    private companion object {
        const val MOOD_FADE_MS = 180L
    }
}
