package com.knap43.journal.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.UUID

class JournalRepository(
    private val context: Context,
    private val dao: JournalDao,
    val attachmentsDir: File,
    private val folder: FolderSync,
) {

    fun fileOf(attachment: Attachment): File = File(attachmentsDir, attachment.fileName)

    fun observe(query: String): Flow<List<EntryWithAttachments>> {
        val q = query.trim()
        if (q.isEmpty()) return dao.observeAll()
        val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return dao.search("%$escaped%")
    }

    suspend fun get(id: Long): EntryWithAttachments? = dao.get(id)

    suspend fun all(): List<EntryWithAttachments> = dao.all()

    suspend fun create(date: LocalDate, title: String, body: String): Long {
        val now = System.currentTimeMillis()
        return dao.insert(Entry(date = date, title = title, body = body, createdAt = now, updatedAt = now))
    }

    fun observeOne(id: Long): Flow<Entry?> = dao.observeOne(id)

    /**
     * Saves [next], an edit of [base], and returns the entry as stored. If [base] has meanwhile
     * been changed or removed through its file, the edit becomes an entry of its own instead, so
     * neither version is lost.
     */
    suspend fun save(base: Entry, next: Entry): Entry {
        val now = maxOf(System.currentTimeMillis(), base.updatedAt + 1)
        if (dao.saveText(base.id, next.date, next.title, next.body, now, base.updatedAt) > 0) {
            return next.copy(updatedAt = now, pending = true)
        }
        val separate = next.copy(id = 0, updatedAt = now, fileName = null, fileStamp = null, fileHash = null, pending = true)
        val photos = dao.get(base.id)?.attachments.orEmpty()
        return separate.copy(id = dao.insertWithPhotos(separate, photos))
    }

    suspend fun delete(id: Long) {
        val existing = dao.get(id) ?: return
        withContext(Dispatchers.IO) {
            existing.entry.fileName?.let(folder::noteDeletedFile)
            dao.deleteEntry(id)
            existing.attachments.forEach { discard(it) }
        }
    }

    /** Copies the picked content into private storage, so the journal never depends on the gallery. */
    suspend fun addAttachment(entryId: Long, uri: Uri): Attachment? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "image/jpeg"
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
        val name = "${UUID.randomUUID()}.$ext"
        val target = File(attachmentsDir, name)
        val copied = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            } != null
        }.getOrDefault(false)
        if (!copied) {
            target.delete()
            return@withContext null
        }
        val attachment = Attachment(
            entryId = entryId,
            fileName = name,
            mimeType = mime,
            position = dao.maxPosition(entryId) + 1,
        )
        val id = dao.insert(attachment)
        dao.touch(entryId, System.currentTimeMillis())
        attachment.copy(id = id)
    }

    suspend fun removeAttachment(attachment: Attachment) {
        dao.delete(attachment)
        dao.touch(attachment.entryId, System.currentTimeMillis())
        withContext(Dispatchers.IO) { discard(attachment) }
    }

    /** Deletes a photo's files, unless another entry shows it too. */
    private suspend fun discard(attachment: Attachment) {
        if (dao.photoUses(attachment.fileName) > 0) return
        folder.noteDeletedPhoto(attachment.fileName)
        fileOf(attachment).delete()
    }
}
