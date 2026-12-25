package neth.iecal.curbox.utils

import com.google.gson.Gson
import neth.iecal.curbox.data.models.ScheduledNotificationsConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledNotificationsRestrictionComparatorTest {

    @Test
    fun enablingAllowPriorityConversationsWhileActiveIsWeaker() {
        val old = ScheduledNotificationsConfig(isActive = true, allowPriorityConversations = false)
        val new = old.copy(allowPriorityConversations = true)
        assertFalse(RestrictionComparator.scheduledNotifications(old, new))
    }

    @Test
    fun disablingAllowPriorityConversationsWhileActiveIsStricter() {
        val old = ScheduledNotificationsConfig(isActive = true, allowPriorityConversations = true)
        val new = old.copy(allowPriorityConversations = false)
        assertTrue(RestrictionComparator.scheduledNotifications(old, new))
    }

    @Test
    fun unchangedAllowPriorityConversationsIsSameOrStricter() {
        val disabled = ScheduledNotificationsConfig(isActive = true, allowPriorityConversations = false)
        val enabled = ScheduledNotificationsConfig(isActive = true, allowPriorityConversations = true)
        assertTrue(RestrictionComparator.scheduledNotifications(disabled, disabled))
        assertTrue(RestrictionComparator.scheduledNotifications(enabled, enabled))
    }

    @Test
    fun enablingAllowPriorityConversationsWhileInactivePasses() {
        val old = ScheduledNotificationsConfig(isActive = false, allowPriorityConversations = false)
        val new = old.copy(allowPriorityConversations = true)
        assertTrue(RestrictionComparator.scheduledNotifications(old, new))
    }

    @Test
    fun legacyJsonWithoutAllowPriorityConversationsDefaultsToFalse() {
        val json = """{"isActive":true,"allowedApps":["org.thoughtcrime.securesms"],"deliveryMinutes":[540]}"""
        val config = Gson().fromJson(json, ScheduledNotificationsConfig::class.java)
        assertFalse(config.allowPriorityConversations)
        assertTrue(config.isActive)
    }
}
