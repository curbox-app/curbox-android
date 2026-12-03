package neth.iecal.curbox.ui.fragments.main.reducers.blockertools

import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.databinding.AppBlockerUsageLimitItemBinding

data class UsageDayItem(
    val name: String,
    var hours: Int,
    var minutes: Int
)

class UsageSettingsAdapter(
    private val items: List<UsageDayItem>
) : RecyclerView.Adapter<UsageSettingsAdapter.ViewHolder>() {

    class ViewHolder(val binding: AppBlockerUsageLimitItemBinding) : RecyclerView.ViewHolder(binding.root) {
        var hoursWatcher: TextWatcher? = null
        var minutesWatcher: TextWatcher? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = AppBlockerUsageLimitItemBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val binding = holder.binding

        holder.hoursWatcher?.let { binding.hoursInput.removeTextChangedListener(it) }
        holder.minutesWatcher?.let { binding.minutesInput.removeTextChangedListener(it) }

        binding.dayNameText.text = item.name
        binding.hoursInput.setText(item.hours.toString())
        binding.minutesInput.setText(item.minutes.toString())

        holder.hoursWatcher = binding.hoursInput.doAfterTextChanged { s ->
            item.hours = s?.toString()?.toIntOrNull() ?: 0
        }

        holder.minutesWatcher = binding.minutesInput.doAfterTextChanged { s ->
            item.minutes = s?.toString()?.toIntOrNull() ?: 0
        }
    }

    override fun getItemCount() = items.size
}
