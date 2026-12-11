package neth.iecal.curbox.utils

import android.content.Context
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.WebsiteListRef
import java.io.File
import java.io.IOException
import java.lang.ref.SoftReference
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Website lists imported from files. A group keeps only a [WebsiteListRef] in settings and the
 * websites stay in a file here. Settings are copied for every waiting change, screen, and save,
 * so a list of hundreds of thousands of websites kept there ran Curbox out of memory.
 *
 * A file is named after a hash of its websites, so it never changes once written. Every process
 * can cache it, and the same list imported twice is stored once.
 */
object WebsiteLists {
    /** Groups saved before lists existed get their entries moved to a list above this many. */
    const val MAX_TYPED_ENTRIES = 1_000

    private const val DIR = "website_lists"
    // An import is saved here before its group is. This keeps it until the group is saved too.
    private const val UNUSED_FILE_MIN_AGE_MS = 24 * 60 * 60_000L
    private val ID = Regex("[0-9a-f]{64}")

    private val compiled = ConcurrentHashMap<String, SoftReference<CompiledKeywords>>()

    fun save(context: Context, name: String, websites: Collection<String>): WebsiteListRef {
        val dir = dir(context).apply { mkdirs() }
        val digest = MessageDigest.getInstance("SHA-256")
        val temp = File.createTempFile("import", ".tmp", dir)
        try {
            DigestOutputStream(temp.outputStream().buffered(), digest).bufferedWriter().use { writer ->
                KeywordFileCodec.writeKeywords(writer, websites)
            }
            val id = digest.digest().joinToString("") { "%02x".format(it) }
            val file = File(dir, "$id.txt")
            if (file.exists()) {
                // Marks it as new again, so cleanup leaves it for the group being edited.
                file.setLastModified(System.currentTimeMillis())
            } else if (!temp.renameTo(file)) {
                throw IOException("Unable to save website list")
            }
            return WebsiteListRef(id = id, name = name, count = websites.size)
        } finally {
            temp.delete()
        }
    }

    fun read(context: Context, id: String): List<String> =
        file(context, id)?.takeIf(File::exists)?.readLines().orEmpty()

    /** A group's typed websites and keywords, together with its imported lists. */
    fun compile(context: Context, group: AppGroup): CompiledKeywords =
        KeywordMatcher.compileKeywords(group.selectedKeywords)
            .withLists(group.websiteLists.map { compiledList(context, it.id) })

    private fun compiledList(context: Context, id: String): CompiledKeywords {
        compiled[id]?.get()?.let { return it }
        // Blockers often ask for the same list at once. Compiling it twice would double its memory.
        synchronized(compiled) {
            compiled[id]?.get()?.let { return it }
            val file = file(context, id)?.takeIf(File::exists) ?: return CompiledKeywords.EMPTY
            return try {
                file.useLines { KeywordMatcher.compileKeywords(it.asIterable()) }
                    .also { compiled[id] = SoftReference(it) }
            } catch (e: IOException) {
                // The blockers call this, and a list that cannot be read must not stop them.
                CrashLogger(context).logNonFatalError(e)
                CompiledKeywords.EMPTY
            }
        }
    }

    /** Moves a group's entries into a list when there are too many to keep in settings. */
    fun moveLargeTypedList(context: Context, group: AppGroup): AppGroup {
        if (group.selectedKeywords.size <= MAX_TYPED_ENTRIES) return group
        val list = save(context, context.getString(R.string.website_list_moved_name), group.selectedKeywords)
        return group.copy(selectedKeywords = emptyList(), websiteLists = group.websiteLists + list)
    }

    /**
     * Saves the lists [groups] use from a backup's [websites], keyed by list ID, and points each
     * group at the saved copy. A list missing from [websites] is left out, since its websites are
     * gone. Older backups kept every website in settings, so those move into a list too.
     */
    fun restore(context: Context, groups: List<AppGroup>, websites: Map<String, List<String>>): List<AppGroup> {
        val saved = mutableMapOf<String, WebsiteListRef>()
        return groups.map { group ->
            group.copy(websiteLists = group.websiteLists.mapNotNull { list ->
                val entries = websites[list.id] ?: return@mapNotNull null
                val stored = saved.getOrPut(list.id) { save(context, list.name, entries) }
                list.copy(id = stored.id, count = stored.count)
            })
        }.map { moveLargeTypedList(context, it) }
    }

    /** Deletes list files no group uses in [usedIds], leaving any saved in the last day. */
    fun deleteUnused(context: Context, usedIds: Set<String>) {
        val oldest = System.currentTimeMillis() - UNUSED_FILE_MIN_AGE_MS
        dir(context).listFiles()?.forEach { file ->
            if (file.nameWithoutExtension !in usedIds && file.lastModified() < oldest) file.delete()
        }
    }

    private fun dir(context: Context) = File(context.filesDir, DIR)

    // IDs come from settings and backups, so only a real hash may name a file.
    private fun file(context: Context, id: String): File? =
        if (ID.matches(id)) File(dir(context), "$id.txt") else null
}
