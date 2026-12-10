package neth.iecal.curbox.ui.fragments.main.usage

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.ads.AdSlotView

/**
 * Puts one ready made view in a list, such as everything above the rows. The whole screen can then
 * be a single list, which only creates the rows in sight. A list inside a scroll view creates all.
 */
class FixedViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(view) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

    override fun getItemCount() = 1

    companion object {
        /** A banner as the first row of a list, so it is on screen when the list opens and far from its floating button. */
        fun adSlot(context: Context) = FixedViewAdapter(AdSlotView(context).apply {
            // The banner is sized to the slot's width, which a list row only gets when asked for.
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
    }
}
