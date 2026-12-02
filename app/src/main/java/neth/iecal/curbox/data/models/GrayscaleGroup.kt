package neth.iecal.curbox.data.models

import java.util.UUID

data class GrayscaleGroup(
val groupId: String = UUID.randomUUID().toString(),
val groupName: String = "",
val packages: HashSet<String> = hashSetOf(),
var timeConfig: AppTimeConfig = AppTimeConfig(),
var isActive: Boolean = true,
// When true, packages lists the apps that keep their colors and every other app turns gray.
val excludeSelectedApps: Boolean = false
) {
    override fun toString(): String {
        return "$groupName (${packages.size} apps)"
    }
}