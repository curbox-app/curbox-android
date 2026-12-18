package neth.iecal.curbox.ui.fragments.main.reducers.analytics

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.BlockEventEntity
import neth.iecal.curbox.data.db.BlockedAppCount
import java.util.Calendar

class BlockLogViewModel(application: Application) : AndroidViewModel(application) {

    enum class Range(val days: Int?) { TODAY(1), WEEK(7), MONTH(30), ALL_TIME(null) }

    data class State(
        val count: Int,
        val topApps: List<BlockedAppCount>,
        val events: List<BlockEventEntity>
    )

    private val dao = AppDatabase.getInstance(application).blockEventDao()
    private val range = MutableStateFlow(Range.WEEK)
    val selectedRange: StateFlow<Range> = range

    /** Null until the first read, so the empty message does not flash before the log loads. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<State?> = range.flatMapLatest { range ->
        val since = startOf(range)
        combine(
            dao.countSince(since),
            dao.topAppsSince(since, TOP_APPS),
            dao.getSince(since, MAX_EVENTS),
            ::State
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setRange(range: Range) {
        this.range.value = range
    }

    fun clearLog() {
        viewModelScope.launch { dao.deleteAll() }
    }

    /** Midnight at the start of the range, counting today as its last day. */
    private fun startOf(range: Range): Long {
        val days = range.days ?: return 0L
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -(days - 1))
        }.timeInMillis
    }

    companion object {
        private const val TOP_APPS = 3
        // The count above the list still covers every attempt in the range.
        private const val MAX_EVENTS = 500
    }
}
