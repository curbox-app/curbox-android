package neth.iecal.curbox.data.models

/**
 * What versions up to 7 saved for the uninstall lock built into Curbox, which is gone now.
 * Only read once on update, so the lock can be undone. See OldUninstallLockMigration.
 */
data class OldUninstallLock(val isEnabled: Boolean = false)
