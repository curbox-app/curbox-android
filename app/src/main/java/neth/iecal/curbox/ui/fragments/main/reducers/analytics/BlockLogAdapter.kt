package neth.iecal.curbox.ui.fragments.main.reducers.analytics

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.R
import neth.iecal.curbox.data.db.BlockEventEntity
import neth.iecal.curbox.databinding.ItemBlockEventBinding
import neth.iecal.curbox.databinding.ItemBlockLogDayBinding
import java.util.Calendar

class BlockLogAdapter(private val apps: AppInfoCache) :
    ListAdapter<BlockLogAdapter.Row, RecyclerView.ViewHolder>(Diff) {

    sealed class Row {
        data class Day(val dayStart: Long) : Row()
        data class Event(val event: BlockEventEntity) : Row()
    }

    /** Lists [events], newest first, under a heading for each day. */
    fun submitEvents(events: List<BlockEventEntity>) {
        val rows = ArrayList<Row>(events.size + 8)
        var lastDay = Long.MIN_VALUE
        for (event in events) {
            val day = startOfDay(event.timestamp)
            if (day != lastDay) {
                rows += Row.Day(day)
                lastDay = day
            }
            rows += Row.Event(event)
        }
        submitList(rows)
    }

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is Row.Day -> TYPE_DAY
        is Row.Event -> TYPE_EVENT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_DAY) {
            DayHolder(ItemBlockLogDayBinding.inflate(inflater, parent, false))
        } else {
            EventHolder(ItemBlockEventBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Day -> (holder as DayHolder).binding.day.text = dayLabel(holder.itemView.context, row.dayStart)
            is Row.Event -> bindEvent((holder as EventHolder).binding, row.event)
        }
    }

    private fun bindEvent(binding: ItemBlockEventBinding, event: BlockEventEntity) {
        val context = binding.root.context
        binding.appName.text = apps.label(event.packageName)
        binding.appIcon.setImageDrawable(apps.icon(event.packageName))
        binding.reason.text = reason(context, event)
        binding.time.text = DateFormat.getTimeFormat(context).format(event.timestamp)
    }

    private class DayHolder(val binding: ItemBlockLogDayBinding) : RecyclerView.ViewHolder(binding.root)
    private class EventHolder(val binding: ItemBlockEventBinding) : RecyclerView.ViewHolder(binding.root)

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
            oldItem is Row.Day && newItem is Row.Day -> oldItem.dayStart == newItem.dayStart
            oldItem is Row.Event && newItem is Row.Event -> oldItem.event.id == newItem.event.id
            else -> false
        }

        override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
    }

    companion object {
        private const val TYPE_DAY = 0
        private const val TYPE_EVENT = 1

        fun reason(context: Context, event: BlockEventEntity): String {
            val detail = event.detail.takeIf { it.isNotBlank() }
            return when (event.source) {
                BlockEventEntity.SOURCE_APP_GROUP ->
                    detail?.let { context.getString(R.string.block_log_reason_group, it) }
                        ?: context.getString(R.string.block_log_reason_group_unnamed)
                BlockEventEntity.SOURCE_FOCUS ->
                    detail?.let { context.getString(R.string.block_log_reason_focus_named, it) }
                        ?: context.getString(R.string.block_log_reason_focus)
                BlockEventEntity.SOURCE_WEBSITE ->
                    detail?.let { context.getString(R.string.block_log_reason_website, it) }
                        ?: context.getString(R.string.block_log_reason_website_unnamed)
                BlockEventEntity.SOURCE_SHORT_VIDEO -> context.getString(R.string.block_log_reason_short_video)
                else -> context.getString(R.string.block_log_reason_unknown)
            }
        }

        private fun startOfDay(timestamp: Long): Long = Calendar.getInstance().apply {
            timeInMillis = timestamp
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        private fun dayLabel(context: Context, dayStart: Long): String {
            val today = startOfDay(System.currentTimeMillis())
            val yesterday = Calendar.getInstance().apply {
                timeInMillis = today
                add(Calendar.DAY_OF_YEAR, -1)
            }.timeInMillis
            return when (dayStart) {
                today -> context.getString(R.string.block_log_today)
                yesterday -> context.getString(R.string.block_log_yesterday)
                else -> DateUtils.formatDateTime(
                    context,
                    dayStart,
                    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
                )
            }
        }
    }
}

/** App names and icons, loaded once per app while the screen is open. */
class AppInfoCache(context: Context) {
    private val packageManager = context.applicationContext.packageManager
    private val labels = HashMap<String, CharSequence>()
    private val icons = HashMap<String, Drawable>()

    fun label(packageName: String): CharSequence = labels.getOrPut(packageName) {
        try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0))
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    /** Falls back to Android's plain icon for an app uninstalled since. */
    fun icon(packageName: String): Drawable = icons.getOrPut(packageName) {
        try {
            packageManager.getApplicationIcon(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            packageManager.defaultActivityIcon
        }
    }
}
