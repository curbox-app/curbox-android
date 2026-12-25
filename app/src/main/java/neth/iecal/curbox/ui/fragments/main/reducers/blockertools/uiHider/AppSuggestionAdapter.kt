package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Filter
import android.widget.TextView

data class AppSuggestion(val name: String, val packageName: String) {
    /** What lands in the field when it is picked. */
    override fun toString() = packageName
}

/** Finds apps by any part of their name, so nobody has to know a package name. */
class AppSuggestionAdapter(context: Context, private val apps: List<AppSuggestion>) :
    ArrayAdapter<AppSuggestion>(context, android.R.layout.simple_list_item_2, ArrayList(apps)) {

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView
            ?: LayoutInflater.from(context).inflate(android.R.layout.simple_list_item_2, parent, false)
        val app = getItem(position)
        view.findViewById<TextView>(android.R.id.text1).text = app?.name
        view.findViewById<TextView>(android.R.id.text2).text = app?.packageName
        return view
    }

    private val filter = object : Filter() {
        override fun performFiltering(typed: CharSequence?): FilterResults {
            val query = typed?.toString()?.trim().orEmpty()
            val found = apps.filter {
                it.name.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
            }
            return FilterResults().apply { values = found; count = found.size }
        }

        override fun publishResults(typed: CharSequence?, results: FilterResults?) {
            clear()
            addAll((results?.values as? List<*>).orEmpty().filterIsInstance<AppSuggestion>())
        }
    }

    override fun getFilter(): Filter = filter
}
