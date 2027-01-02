package neth.iecal.curbox.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTimeIntervalsTest {
    @Test
    fun shutdownTimeIsNotScreenTime() {
        val intervals = ScreenTimeIntervals(0L, 720_000L)
        intervals.onEvent(26, 0L)
        intervals.onEvent(27, 700_000L)
        intervals.finish()

        assertEquals(emptyList<ScreenTimeIntervals.Interval>(), intervals.clip(0L, 720_000L))
    }

    @Test
    fun onlyTheUnlockedPartOfAVisitCanBeRecovered() {
        val intervals = ScreenTimeIntervals(0L, 720_000L)
        intervals.onEvent(16, 10_000L)
        intervals.onEvent(17, 11_000L)
        intervals.onEvent(15, 700_000L)
        intervals.onEvent(18, 708_000L)
        intervals.finish()

        assertEquals(
            listOf(ScreenTimeIntervals.Interval(708_000L, 720_000L)),
            intervals.clip(10_000L, 720_000L)
        )
        assertFalse(intervals.contains(700_000L))
        assertTrue(intervals.contains(708_000L))
        assertFalse(intervals.contains(720_000L))
    }

    @Test
    fun startupWithoutAShutdownEventStillExcludesTheLockedScreen() {
        val intervals = ScreenTimeIntervals(0L, 120_000L)
        intervals.onEvent(27, 0L)
        intervals.onEvent(15, 60_000L)
        intervals.onEvent(18, 90_000L)
        intervals.finish()

        assertEquals(
            listOf(ScreenTimeIntervals.Interval(90_000L, 120_000L)),
            intervals.clip(0L, 120_000L)
        )
    }

    @Test
    fun screenOffWithoutAKeyguardEventDoesNotCount() {
        val intervals = ScreenTimeIntervals(0L, 100_000L)
        intervals.onEvent(16, 10_000L)
        intervals.onEvent(15, 90_000L)
        intervals.finish()

        assertEquals(
            listOf(
                ScreenTimeIntervals.Interval(5_000L, 10_000L),
                ScreenTimeIntervals.Interval(90_000L, 95_000L)
            ),
            intervals.clip(5_000L, 95_000L)
        )
    }

    @Test
    fun lookbackStateIsKeptWhenTheGapStartsLater() {
        val intervals = ScreenTimeIntervals(0L, 120_000L)
        intervals.onEvent(17, 10_000L)
        intervals.onEvent(17, 20_000L)
        intervals.onEvent(1, 30_000L)
        intervals.onEvent(18, 90_000L)
        intervals.finish()
        intervals.finish()

        assertEquals(emptyList<ScreenTimeIntervals.Interval>(), intervals.clip(30_000L, 90_000L))
        assertEquals(
            listOf(ScreenTimeIntervals.Interval(90_000L, 100_000L)),
            intervals.clip(30_000L, 100_000L)
        )
    }

    @Test
    fun normalVisitsKeepTheirTimeWithoutScreenTransitions() {
        val intervals = ScreenTimeIntervals(0L, 120_000L)
        intervals.onEvent(1, 20_000L)
        intervals.onEvent(23, 80_000L)
        intervals.finish()

        assertEquals(
            listOf(ScreenTimeIntervals.Interval(20_000L, 80_000L)),
            intervals.clip(20_000L, 80_000L)
        )
        assertEquals(emptyList<ScreenTimeIntervals.Interval>(), intervals.clip(80_000L, 20_000L))
        assertEquals(emptyList<ScreenTimeIntervals.Interval>(), intervals.clip(120_000L, 130_000L))
    }
}
