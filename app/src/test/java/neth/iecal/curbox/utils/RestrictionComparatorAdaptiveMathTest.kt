package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.UnlockTask
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionComparatorAdaptiveMathTest {
    private val base = AppBlockerWarningScreenConfig()

    @Test
    fun enablingAdaptiveMathIsStricter() {
        assertTrue(
            RestrictionComparator.warningConfig(
                base,
                base.copy(unlockTasks = listOf(UnlockTask.MATH))
            )
        )
    }

    @Test
    fun disablingAdaptiveMathIsWeaker() {
        val old = base.copy(unlockTasks = listOf(UnlockTask.MATH))

        assertFalse(
            RestrictionComparator.warningConfig(
                old,
                old.copy(unlockTasks = emptyList())
            )
        )
    }

    @Test
    fun increasingQuestionCountIsStricter() {
        val old = base.copy(
            unlockTasks = listOf(UnlockTask.MATH),
            adaptiveMathQuestionCount = 3
        )

        assertTrue(
            RestrictionComparator.warningConfig(
                old,
                old.copy(adaptiveMathQuestionCount = 5)
            )
        )
    }

    @Test
    fun decreasingQuestionCountIsWeaker() {
        val old = base.copy(
            unlockTasks = listOf(UnlockTask.MATH),
            adaptiveMathQuestionCount = 5
        )

        assertFalse(
            RestrictionComparator.warningConfig(
                old,
                old.copy(adaptiveMathQuestionCount = 3)
            )
        )
    }

    @Test
    fun increasingStartingLevelIsStricter() {
        val old = base.copy(
            unlockTasks = listOf(UnlockTask.MATH),
            adaptiveMathStartingLevel = 2
        )

        assertTrue(
            RestrictionComparator.warningConfig(
                old,
                old.copy(adaptiveMathStartingLevel = 4)
            )
        )
    }

    @Test
    fun decreasingStartingLevelIsWeaker() {
        val old = base.copy(
            unlockTasks = listOf(UnlockTask.MATH),
            adaptiveMathStartingLevel = 4
        )

        assertFalse(
            RestrictionComparator.warningConfig(
                old,
                old.copy(adaptiveMathStartingLevel = 2)
            )
        )
    }
}
