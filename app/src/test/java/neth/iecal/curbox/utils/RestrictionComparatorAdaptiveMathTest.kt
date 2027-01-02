package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionComparatorAdaptiveMathTest {
    private val base = AppBlockerWarningScreenConfig()

    private fun math(setup: UnlockTaskSetup = UnlockTaskSetup(UnlockTask.MATH)) =
        base.copy(unlockTasks = listOf(setup))

    @Test
    fun enablingAdaptiveMathIsStricter() {
        assertTrue(
            RestrictionComparator.warningConfig(
                base,
                math()
            )
        )
    }

    @Test
    fun disablingAdaptiveMathIsWeaker() {
        val old = math()

        assertFalse(
            RestrictionComparator.warningConfig(
                old,
                old.copy(unlockTasks = emptyList())
            )
        )
    }

    @Test
    fun increasingQuestionCountIsStricter() {
        val old = math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathQuestionCount = 3))

        assertTrue(
            RestrictionComparator.warningConfig(
                old,
                math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathQuestionCount = 5))
            )
        )
    }

    @Test
    fun decreasingQuestionCountIsWeaker() {
        val old = math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathQuestionCount = 5))

        assertFalse(
            RestrictionComparator.warningConfig(
                old,
                math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathQuestionCount = 3))
            )
        )
    }

    @Test
    fun increasingStartingLevelIsStricter() {
        val old = math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathStartingLevel = 2))

        assertTrue(
            RestrictionComparator.warningConfig(
                old,
                math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathStartingLevel = 4))
            )
        )
    }

    @Test
    fun decreasingStartingLevelIsWeaker() {
        val old = math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathStartingLevel = 4))

        assertFalse(
            RestrictionComparator.warningConfig(
                old,
                math(UnlockTaskSetup(UnlockTask.MATH, adaptiveMathStartingLevel = 2))
            )
        )
    }
}
