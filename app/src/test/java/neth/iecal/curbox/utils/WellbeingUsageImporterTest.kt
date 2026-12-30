package neth.iecal.curbox.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WellbeingUsageImporterTest {
    @Test
    fun recoveryRejectsFrameworkActivityResumes() {
        assertFalse(WellbeingUsageImporter.shouldProcessTimelineEvent(1, "android", true))
    }

    @Test
    fun historicalImportKeepsFrameworkActivityResumes() {
        assertTrue(WellbeingUsageImporter.shouldProcessTimelineEvent(1, "android", false))
    }

    @Test
    fun recoveryKeepsOrdinarySystemAppsAndBrowserActivities() {
        for (packageName in listOf("example.app", "com.android.settings", "com.android.chrome")) {
            for (eventType in listOf(1, 23)) {
                assertTrue(WellbeingUsageImporter.shouldProcessTimelineEvent(eventType, packageName, true))
            }
        }
    }

    @Test
    fun recoveryKeepsGlobalEventsRegardlessOfTheirPackage() {
        for (packageName in listOf("android", "com.android.systemui", null)) {
            for (eventType in listOf(15, 16, 17, 18, 26, 27)) {
                assertTrue(WellbeingUsageImporter.shouldProcessTimelineEvent(eventType, packageName, true))
            }
        }
    }
}