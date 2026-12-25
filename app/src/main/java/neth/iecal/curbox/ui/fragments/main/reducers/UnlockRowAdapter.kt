package neth.iecal.curbox.ui.fragments.main.reducers

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.ItemUnlockHeaderBinding
import neth.iecal.curbox.databinding.ItemUnlockRowBinding

/** Lists what can be unlocked, under a heading for each part. Icons load in [scope] as rows show. */
class UnlockRowAdapter(
    private val scope: CoroutineScope,
    private val onTap: (key: String) -> Unit,
    private val onLock: (key: String) -> Unit
) : ListAdapter<UnlockRowAdapter.Row, RecyclerView.ViewHolder>(Diff) {

    sealed class Row {
        data class Header(@StringRes val title: Int) : Row()

        data class Item(
            val key: String,
            /** The app whose icon to show. Null for websites, which show a globe. */
            val packageName: String?,
            val name: String,
            val status: String,
            val canTap: Boolean,
            /** True for something unlocked, which can be locked again before its time is up. */
            val canLock: Boolean
        ) : Row()
    }

    private val icons = HashMap<String, Drawable>()

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is Row.Header -> TYPE_HEADER
        is Row.Item -> TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemUnlockHeaderBinding.inflate(inflater, parent, false))
        } else {
            ItemHolder(ItemUnlockRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Header -> (holder as HeaderHolder).binding.title.setText(row.title)
            is Row.Item -> bindItem(holder as ItemHolder, row)
        }
    }

    private fun bindItem(holder: ItemHolder, row: Row.Item) {
        val binding = holder.binding
        binding.tvName.text = row.name
        binding.tvStatus.text = row.status
        binding.root.alpha = if (row.canTap || row.canLock) 1f else 0.6f
        binding.root.setOnClickListener { onTap(row.key) }
        binding.root.isClickable = row.canTap
        binding.root.isFocusable = row.canTap
        binding.ivOpen.isVisible = row.canTap && !row.canLock
        binding.btnLock.isVisible = row.canLock
        binding.btnLock.contentDescription =
            binding.root.context.getString(R.string.unlock_lock_again_desc, row.name)
        binding.btnLock.setOnClickListener { onLock(row.key) }
        bindIcon(holder, row.packageName)
    }

    private fun bindIcon(holder: ItemHolder, packageName: String?) {
        val view = holder.binding.ivIcon
        holder.iconJob?.cancel()
        // Drawn smaller than an app icon, which fills its whole square.
        val padding = if (packageName == null) (8 * view.resources.displayMetrics.density).toInt() else 0
        view.setPadding(padding, padding, padding, padding)
        ImageViewCompat.setImageTintList(view, if (packageName == null) globeTint(view) else null)
        if (packageName == null) {
            view.setImageResource(R.drawable.baseline_public_24)
            return
        }
        val icon = icons[packageName]
        view.setImageDrawable(icon)
        if (icon != null) return
        val packageManager = view.context.applicationContext.packageManager
        holder.iconJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    packageManager.getApplicationIcon(packageName)
                } catch (_: PackageManager.NameNotFoundException) {
                    packageManager.defaultActivityIcon
                }
            }
            icons[packageName] = loaded
            view.setImageDrawable(loaded)
        }
    }

    private fun globeTint(view: ImageView) =
        ColorStateList.valueOf(MaterialColors.getColor(view, MaterialR.attr.colorOnSurfaceVariant))

    private class HeaderHolder(val binding: ItemUnlockHeaderBinding) : RecyclerView.ViewHolder(binding.root)

    private class ItemHolder(val binding: ItemUnlockRowBinding) : RecyclerView.ViewHolder(binding.root) {
        var iconJob: Job? = null
    }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
            oldItem is Row.Header && newItem is Row.Header -> oldItem.title == newItem.title
            oldItem is Row.Item && newItem is Row.Item -> oldItem.key == newItem.key
            else -> false
        }

        override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ITEM = 1
    }
}
