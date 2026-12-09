package neth.iecal.curbox.utils

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import neth.iecal.curbox.data.models.Settings
import java.io.BufferedInputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupManager(context: Context) {
    private val app = context.applicationContext
    private val dataStore = DataStoreManager(app)

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val bytes = SettingsBackupCodec.encode(dataStore.settings.first())
        val output = app.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Unable to open backup file")
        output.use { it.write(bytes) }
    }

    /** A zip with the usage history as CSV files, plus the settings backup when [includeSettings]. */
    suspend fun exportWithUsage(uri: Uri, includeSettings: Boolean) = withContext(Dispatchers.IO) {
        val output = app.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Unable to open backup file")
        ZipOutputStream(output.buffered()).use { zip ->
            if (includeSettings) {
                zip.putNextEntry(ZipEntry(SETTINGS_ENTRY))
                zip.write(SettingsBackupCodec.encode(dataStore.settings.first()))
                zip.closeEntry()
            }
            UsageArchive.exportCsv(app, zip)
        }
    }

    /** Restores the settings and the usage history in a backup, whichever of them it has. */
    suspend fun restore(uri: Uri) = withContext(Dispatchers.IO) {
        check(OnboardingState.canRestore(app)) { "Restore is only available during onboarding" }
        val input = app.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open backup file")
        val settings = input.buffered().use { stream ->
            if (isZip(stream)) restoreZip(stream) else SettingsBackupCodec.decode(stream)
        } ?: return@withContext
        dataStore.restoreSettingsDuringOnboarding(settings)
        if (settings.serviceProtectionConfig.isEnabled) {
            neth.iecal.curbox.services.ServiceWatchdogJob.schedule(app)
            ServiceProtectionManager.reinforceBackgroundExecution(app)
        }
    }

    private fun isZip(stream: BufferedInputStream): Boolean {
        stream.mark(4)
        val header = ByteArray(4)
        val read = stream.read(header)
        stream.reset()
        return read == 4 && header.contentEquals(byteArrayOf(0x50, 0x4b, 0x03, 0x04))
    }

    /**
     * Restores the usage history in the zip and returns its settings, if it has any. Settings
     * are only read here and saved by the caller, so a usage table that fails leaves them alone.
     */
    private suspend fun restoreZip(stream: BufferedInputStream): Settings? {
        val zip = ZipInputStream(stream)
        var settings: Settings? = null
        var hasUsage = false
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == SETTINGS_ENTRY) settings = SettingsBackupCodec.decode(zip)
            else if (UsageArchive.restoreCsv(app, entry.name, zip)) hasUsage = true
        }
        if (settings == null && !hasUsage) throw IOException("Backup has no settings or usage history")
        return settings
    }

    private companion object {
        const val SETTINGS_ENTRY = "settings.json"
    }
}
