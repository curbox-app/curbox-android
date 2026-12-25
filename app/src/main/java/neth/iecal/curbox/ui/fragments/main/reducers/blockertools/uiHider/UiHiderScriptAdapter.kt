package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.databinding.ItemUiHiderScriptBinding

class UiHiderScriptAdapter(
    private val onClick: (UiHiderScriptItem) -> Unit,
    private val onToggle: (UiHiderScriptItem, Boolean) -> Unit
) : ListAdapter<UiHiderScriptItem, UiHiderScriptAdapter.ViewHolder>(DiffCallback) {

    inner class ViewHolder(val binding: ItemUiHiderScriptBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemUiHiderScriptBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val script = item.script
        holder.binding.run {
            tvScriptTitle.text = script.label.ifBlank { item.subtitle }
            tvScriptSubtitle.text = item.subtitle
            // Without an app to show, the row falls back to a quiet script icon.
            iconApp.setImageDrawable(item.icon)
            iconScript.isVisible = item.icon == null

            switchScriptEnabled.setOnCheckedChangeListener(null)
            switchScriptEnabled.isChecked = script.isEnabled
            switchScriptEnabled.setOnCheckedChangeListener { button, checked ->
                if (checked == script.isEnabled) return@setOnCheckedChangeListener
                // Shows what works right now, so it only moves once the change is live.
                button.isChecked = script.isEnabled
                onToggle(item, checked)
            }

            root.setOnClickListener { onClick(item) }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<UiHiderScriptItem>() {
        override fun areItemsTheSame(oldItem: UiHiderScriptItem, newItem: UiHiderScriptItem) =
            oldItem.script.id == newItem.script.id

        override fun areContentsTheSame(oldItem: UiHiderScriptItem, newItem: UiHiderScriptItem) =
            oldItem == newItem
    }
}
