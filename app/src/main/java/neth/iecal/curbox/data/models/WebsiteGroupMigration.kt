package neth.iecal.curbox.data.models

import com.google.gson.Gson

/**
 * Website groups used to live in [KeywordBlocker.keywordGroups]. They now live in
 * [Settings.blockedAppGroups] next to apps, so this moves any that are left over.
 * Safe to run more than once: a group already present in [Settings.blockedAppGroups] is skipped.
 */
fun Settings.moveKeywordGroupsIntoAppGroups(gson: Gson = Gson()): Settings {
    if (keywordBlockerConfig.keywordGroups.isEmpty()) return this
    val moved = keywordBlockerConfig.keywordGroupsAsAppGroups(gson)
    val appGroups = blockedAppGroups.upgradeLegacyAppGroupConfigs(gson)
    val existingIds = appGroups.map(AppGroup::id).toSet()
    return copy(
        blockedAppGroups = appGroups + moved.filter { it.id !in existingIds },
        keywordBlockerConfig = keywordBlockerConfig.copy(keywordGroups = emptyList())
    )
}

/** The keyword blocker's groups as app groups with no apps. */
fun KeywordBlocker.keywordGroupsAsAppGroups(gson: Gson = Gson()): List<AppGroup> =
    upgradeLegacyKeywordGroupConfigs(gson).keywordGroups.map { group ->
        // The old global switch turned every website group off, so keep those groups off.
        AppGroup(
            id = group.id,
            name = group.name,
            selectedKeywords = group.selectedKeywords,
            config = group.config,
            isActive = isActive && group.isActive,
            temporarilyDisabledUntilMs = if (isActive) group.temporarilyDisabledUntilMs else 0L,
            warningScreenConfig = group.warningScreenConfig.copy(isOnOpenConfig = false)
        )
    }
