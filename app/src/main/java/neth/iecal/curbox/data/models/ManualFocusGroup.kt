package neth.iecal.curbox.data.models

import java.util.UUID

data class ManualFocusGroup(
    val groupId: String = UUID.randomUUID().toString(),
    val groupName: String = "",
    val packages: HashSet<String> = hashSetOf(),
    val keywords: HashSet<String> = hashSetOf(),
    val blockMode: FocusBlockMode = FocusBlockMode.BLOCK_SELECTED,
    val exitable: Boolean = true,
    val autoTurnOnDnd: Boolean = false,
    // Grayscale groups and UI hider rules that are turned on while this group's session runs.
    val grayscaleGroupIds: HashSet<String> = hashSetOf(),
    val uiHiderScriptIds: HashSet<String> = hashSetOf()
){
    override fun toString(): String {
        val mode = if(blockMode == FocusBlockMode.BLOCK_SELECTED) "included" else "excluded"
        return if (keywords.isNotEmpty()) {
            "$groupName (${packages.size} apps, ${keywords.size} websites $mode)"
        } else {
            "$groupName (${packages.size} $mode apps)"
        }
    }

}

/** True while a session needs this group. A Pomodoro needs it until its last round is over. */
fun Settings.isFocusGroupInUse(groupId: String): Boolean {
    val (activeId, endTimeInMillis) = activeManualFocusGroupId
    return activeId == groupId &&
        (activePomodoroState.isActive || endTimeInMillis > System.currentTimeMillis())
}

/** The focus group whose session is running now, or null when none runs or a Pomodoro break is on. */
fun Settings.runningFocusGroup(): ManualFocusGroup? {
    val (groupId, endTimeInMillis) = activeManualFocusGroupId
    if (groupId == null || endTimeInMillis <= System.currentTimeMillis()) return null
    if (activePomodoroState.isActive && activePomodoroState.phase == PomodoroPhase.BREAK) return null
    return manualFocusGroups.find { it.groupId == groupId }
}
