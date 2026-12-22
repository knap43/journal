package com.knap43.journal.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the entries and the Markdown files of the chosen folder the same, whichever side changed.
 *
 * The files are the journal; the database is what the app reads them through. Every entry remembers
 * its file, that file's stamp and a hash of its text: a new stamp calls for a look, and a new hash
 * means an edit from outside. When both sides changed, both versions are kept. Nothing is ever removed because the folder could not be read.
 */
class FolderSync(
    private val context: Context,
    private val dao: JournalDao,
    private val attachmentsDir: File,
    private val scope: CoroutineScope,
) {
    data class Status(val folder: String? = null, val problem: String? = null)

    private class Problem(message: String) : Exception(message)

    private val prefs = context.getSharedPreferences("folder", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    private val _status = MutableStateFlow(Status(folder = prefs.getString(KEY_NAME, null)))
    val status: StateFlow<Status> = _status.asStateFlow()

    private val tree: Uri? get() = prefs.getString(KEY_TREE, null)?.toUri()

    fun request(): Job = scope.launch { sync() }

    /** Starts keeping the journal in [uri]. Files already there become entries. */
    fun choose(uri: Uri): Job = scope.launch {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                context.contentResolver.takePersistableUriPermission(uri, ACCESS)
                val old = tree
                if (old != uri) {
                    dao.unlinkAll()
                    prefs.edit(commit = true) {
                        clear()
                        putString(KEY_TREE, uri.toString())
                    }
                    old?.let(::release)
                }
            }
        }
        sync()
    }

    /** Leaves the files where they are; the entries stay in the app. */
    fun disconnect(): Job = scope.launch {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val old = tree
                dao.unlinkAll()
                prefs.edit(commit = true) { clear() }
                old?.let(::release)
            }
            _status.value = Status()
        }
    }

    private fun release(uri: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, ACCESS) }
    }

    // Deletions made in the app are noted before they happen, so a file can't bring its entry back.
    fun noteDeletedFile(name: String) = note(KEY_DELETED_FILES, name)
    fun noteDeletedPhoto(name: String) = note(KEY_DELETED_PHOTOS, name)

    @Synchronized
    private fun note(key: String, name: String) {
        if (tree != null) prefs.edit(commit = true) { putStringSet(key, noted(key) + name) }
    }

    @Synchronized
    private fun forget(key: String, name: String) =
        prefs.edit(commit = true) { putStringSet(key, noted(key) - name) }

    private fun noted(key: String): Set<String> = prefs.getStringSet(key, null).orEmpty().toSet()

    private suspend fun sync() = mutex.withLock {
        val uri = tree ?: return@withLock
        _status.value = withContext(Dispatchers.IO) {
            try {
                val folder = JournalFolder(context, uri)
                val name = folder.displayName()
                prefs.edit { putString(KEY_NAME, name) }
                var pass = Pass(folder)
                var skipped = pass.run()
                if (pass.overtaken) {
                    pass = Pass(folder)
                    skipped = pass.run()
                }
                Status(name, if (skipped == 0) null else "Files left alone because they couldn’t be read or written: $skipped")
            } catch (e: Exception) {
                Log.w(TAG, "Sync failed: ${e.javaClass.simpleName}")
                val reason = (e as? Problem)?.message ?: "Can’t reach the folder. Your entries are safe in the app."
                Status(prefs.getString(KEY_NAME, null) ?: "Journal folder", reason)
            }
        }
    }

    /** One run over the folder. */
    private inner class Pass(private val folder: JournalFolder) {
        private val everything = folder.list()
        private val files = everything.filter { !it.isDirectory && isEntryFile(it.name) }.associateByTo(linkedMapOf()) { it.name }
        private val taken = everything.mapTo(HashSet()) { it.name.lowercase() }
        private var photosId: String? =
            everything.firstOrNull { it.isDirectory && it.name == EntryFile.PHOTOS_DIR }?.id
        private val photos: MutableMap<String, String> by lazy {
            photosId?.let { id -> folder.list(id).associateTo(HashMap()) { it.name to it.id } } ?: HashMap()
        }
        private var skipped = 0

        /** A file changed during the run, which takes another one to sort out. */
        var overtaken = false
            private set

        suspend fun run(): Int {
            val before = dao.all()
            if (files.isEmpty() && before.any { it.entry.fileName != null }) {
                throw Problem("The folder has no entries in it. Nothing was removed from the app.")
            }
            deleteNoted()

            // Entries without a file of their own, which a file nobody owns may turn out to be.
            val loose = before.filter { it.entry.fileName == null }.toMutableList()
            val vanished = mutableListOf<EntryWithAttachments>()
            for (item in before) {
                val entry = item.entry
                val doc = files[entry.fileName ?: continue]
                when {
                    doc == null && entry.pending -> { dao.unlink(entry.id); loose += item }
                    doc == null -> vanished += item
                    doc.stamp == entry.fileStamp -> files.remove(doc.name)
                    // Changed on both sides: the file becomes an entry of its own, this one gets a new file.
                    entry.pending -> attempt {
                        val same = runCatching { hash(folder.readText(doc.id)) == entry.fileHash }
                            .onFailure { files.remove(doc.name) }.getOrThrow()
                        if (same) {
                            files.remove(doc.name)
                            dao.link(entry.id, doc.name, doc.stamp, entry.fileHash.orEmpty())
                        } else {
                            dao.unlink(entry.id)
                            loose += item
                        }
                    }
                    else -> { files.remove(doc.name); attempt { readInto(item, doc) } }
                }
            }

            val deleted = noted(KEY_DELETED_FILES)
            for (doc in files.values) if (doc.name !in deleted) attempt { adopt(doc, loose, vanished) }

            for (item in vanished) {
                if (dao.deleteIfUnchanged(item.entry.id, item.entry.updatedAt) > 0) dropLocal(item.attachments.map { it.fileName })
            }
            for (item in dao.all()) if (item.entry.pending) attempt { write(item) }
            return skipped
        }

        private inline fun attempt(block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                Log.w(TAG, "Skipped a file: ${e.javaClass.simpleName}")
                skipped++
            }
        }

        private suspend fun deleteNoted() {
            for (name in noted(KEY_DELETED_FILES)) attempt {
                files[name]?.let { folder.delete(it.id) }
                files.remove(name)
                forget(KEY_DELETED_FILES, name)
            }
            for (name in noted(KEY_DELETED_PHOTOS)) attempt {
                if (dao.photoUses(name) == 0) photos.remove(name)?.let(folder::delete)
                forget(KEY_DELETED_PHOTOS, name)
            }
        }

        /** Null while the file has nothing in it, as when another app is halfway through saving. */
        private fun read(doc: JournalFolder.Doc): Pair<EntryFile, String>? {
            if (doc.size > MAX_BYTES) throw Problem("File is too large")
            val text = folder.readText(doc.id)
            return EntryFile.parse(text).takeUnless { it.isBlank }?.let { it to hash(text) }
        }

        private suspend fun readInto(item: EntryWithAttachments, doc: JournalFolder.Doc) {
            val (file, hash) = read(doc) ?: return
            val old = item.entry
            if (file.matches(item) && file.extra == old.extra) {
                dao.link(old.id, doc.name, doc.stamp, hash)
                return
            }
            val applied = dao.applyOutsideEdit(
                old.copy(
                    date = file.date ?: old.date,
                    title = file.title,
                    body = file.body,
                    extra = file.extra,
                    fileName = doc.name,
                    fileStamp = doc.stamp,
                    fileHash = hash,
                    updatedAt = maxOf(System.currentTimeMillis(), old.updatedAt + 1),
                ),
                expectedUpdatedAt = old.updatedAt,
                photos = attachments(file),
            )
            if (applied) {
                fetch(file)
                dropLocal(item.attachments.map { it.fileName } - file.photos.toSet())
            }
        }

        private suspend fun adopt(
            doc: JournalFolder.Doc,
            loose: MutableList<EntryWithAttachments>,
            vanished: MutableList<EntryWithAttachments>,
        ) {
            val (file, hash) = read(doc) ?: return
            for (candidates in listOf(vanished, loose)) {
                val same = candidates.firstOrNull { file.matches(it) } ?: continue
                candidates.remove(same)
                dao.link(same.entry.id, doc.name, doc.stamp, hash)
                if (file.extra == same.entry.extra) dao.markWritten(same.entry.id, same.entry.updatedAt)
                fetch(file)
                return
            }
            val modified = doc.modified.takeIf { it > 0 } ?: System.currentTimeMillis()
            dao.insertWithPhotos(
                Entry(
                    date = file.date ?: dateFromName(doc.name)
                        ?: Instant.ofEpochMilli(modified).atZone(ZoneId.systemDefault()).toLocalDate(),
                    title = file.title,
                    body = file.body,
                    createdAt = file.created?.toEpochMilli() ?: modified,
                    updatedAt = modified,
                    fileName = doc.name,
                    fileStamp = doc.stamp,
                    fileHash = hash,
                    pending = false,
                    extra = file.extra,
                ),
                attachments(file),
            )
            fetch(file)
        }

        private suspend fun write(item: EntryWithAttachments) {
            val entry = dao.get(item.entry.id)?.entry ?: return
            var doc: JournalFolder.Doc? = null
            val linked = entry.fileName
            if (linked != null) {
                val known = folder.list().firstOrNull { it.name == linked }
                // Changed since it was last read: never write over that.
                if (known == null || hash(folder.readText(known.id)) != entry.fileHash) {
                    if (known != null) dao.unlink(entry.id)
                    overtaken = true
                    return
                }
                doc = known
                val day = dateFromName(linked)
                if (day != null && day != entry.date) {
                    doc = runCatching { folder.rename(known.id, freeName(entry.date)) }.getOrDefault(known)
                }
            }
            for (photo in item.orderedAttachments) putPhoto(photo)

            val target = doc ?: folder.create(folder.rootId, freeName(entry.date), "text/markdown")
            val text = EntryFile(
                date = entry.date,
                title = entry.title,
                created = Instant.ofEpochMilli(entry.createdAt),
                extra = entry.extra,
                body = entry.body,
                photos = item.orderedAttachments.map { it.fileName },
            ).format()
            val written = folder.writeText(target.id, text)
            if (dao.link(entry.id, written.name, written.stamp, hash(text)) == 0) {
                folder.delete(written.id) // deleted in the app meanwhile
            } else {
                dao.markWritten(entry.id, entry.updatedAt)
            }
        }

        private fun putPhoto(photo: Attachment) {
            val local = File(attachmentsDir, photo.fileName)
            if (photo.fileName in photos || !local.exists()) return
            val dir = photosId
                ?: folder.create(folder.rootId, EntryFile.PHOTOS_DIR, android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
                    .id.also { photosId = it }
            val made = folder.create(dir, photo.fileName, photo.mimeType)
            folder.copyIn(made.id, local)
            photos[made.name] = made.id
        }

        /** Copies photos named in a file into the app, which shows them from there. */
        private fun fetch(file: EntryFile) {
            for (name in file.photos) {
                val local = File(attachmentsDir, name)
                val id = photos[name]
                if (id != null && !local.exists()) attempt { folder.copyOut(id, local) }
            }
        }

        private fun freeName(date: LocalDate): String {
            val name = generateSequence(1) { it + 1 }
                .map { if (it == 1) "$date.md" else "$date-$it.md" }
                .first { it !in taken }
            taken += name
            return name
        }
    }

    private suspend fun dropLocal(names: Collection<String>) {
        for (name in names) if (dao.photoUses(name) == 0) File(attachmentsDir, name).delete()
    }

    private fun attachments(file: EntryFile) = file.photos.mapIndexed { i, name ->
        val extension = name.substringAfterLast('.', "").lowercase()
        Attachment(
            entryId = 0,
            fileName = name,
            mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "image/jpeg",
            position = i,
        )
    }

    private fun EntryFile.matches(item: EntryWithAttachments): Boolean =
        (date == null || date == item.entry.date) &&
            title == item.entry.title.trim() &&
            body == item.entry.body.trimEnd() &&
            photos == item.orderedAttachments.map { it.fileName }

    private companion object {
        const val TAG = "FolderSync"
        const val KEY_TREE = "tree"
        const val KEY_NAME = "name"
        const val KEY_DELETED_FILES = "deleted_files"
        const val KEY_DELETED_PHOTOS = "deleted_photos"
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Well under what a database row can be read back at. */
        const val MAX_BYTES = 500_000L

        private val DATED = Regex("""^(\d{4}-\d{2}-\d{2})(-\d+)?\.md$""")

        fun hash(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun isEntryFile(name: String) = name.endsWith(".md", ignoreCase = true) && !name.startsWith('.')

        fun dateFromName(name: String): LocalDate? =
            DATED.find(name)?.let { runCatching { LocalDate.parse(it.groupValues[1]) }.getOrNull() }
    }
}
