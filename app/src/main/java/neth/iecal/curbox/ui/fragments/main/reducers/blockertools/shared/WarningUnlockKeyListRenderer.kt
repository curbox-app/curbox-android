package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.view.Gravity
import android.widget.LinearLayout
import androidx.annotation.StringRes
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED

internal class WarningUnlockKeyListRenderer(
    private val fragment: Fragment,
    private val isOnEachOpenEnabled: () -> Boolean,
    private val isStacked: () -> Boolean
) {
    fun render(
        container: LinearLayout,
        keys: MutableMap<String, Long>,
        @StringRes labelRes: Int,
        refresh: () -> Unit
    ) {
        container.removeAllViews()
        if (keys.isEmpty()) {
            container.addView(TextView(fragment.requireContext()).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                text = fragment.getString(R.string.warning_unlock_none_saved)
                setPadding(0, 16, 0, 0)
            })
            return
        }
        keys.entries.forEachIndexed { index, (key, duration) ->
            val itemView = LinearLayout(fragment.requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                gravity = Gravity.CENTER_VERTICAL
                weightSum = 1f
            }
            val infoText = TextView(fragment.requireContext()).apply {
                val durationText = when {
                    isStacked() -> null
                    isOnEachOpenEnabled() ->
                        fragment.getString(R.string.warning_current_app_session)
                    duration == UNLOCK_TIME_ASKED -> fragment.getString(R.string.warning_unlock_dynamic_time)
                    else -> fragment.getString(R.string.warning_unlock_minutes, duration / 60_000)
                }
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                text = listOfNotNull(fragment.getString(labelRes, index + 1), durationText).joinToString(" · ")
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setPadding(4, 4, 4, 4)
            }
            val removeButton = MaterialButton(
                fragment.requireContext(),
                null,
                androidx.appcompat.R.attr.borderlessButtonStyle
            ).apply {
                text = fragment.getString(R.string.warning_unlock_remove)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    keys.remove(key)
                    refresh()
                }
            }
            itemView.addView(infoText)
            itemView.addView(removeButton)
            container.addView(itemView)
        }
    }
}
