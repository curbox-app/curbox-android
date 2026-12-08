package neth.iecal.curbox.ui.fragments.main.usage

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/**
 * Puts one ready made view in a list, such as everything above the rows. The whole screen can then
 * be a single list, which only creates the rows in sight. A list inside a scroll view creates all.
 */
class FixedViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(view) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

    override fun getItemCount() = 1
}
