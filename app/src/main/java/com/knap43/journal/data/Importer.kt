package com.knap43.journal.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Reads a zip made by [Exporter] back in. Entries that are already here are skipped. */
class Importer(
    private val context: Context,
    private val dao: JournalDao,
    private val attachmentsDir: File,
) {
    data class Result(val added: Int, val skipped: Int)

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun importZip(source: Uri): Result = withContext(Dispatchers.IO) {
        val copy = File.createTempFile("import", ".zip", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(source) ?: error("Cannot open the file")
            input.use { from -> copy.outputStream().use { from.copyTo(it) } }
            ZipFile(copy).use { read(it) }
        } finally {
            copy.delete()
        }
    }

    private suspend fun read(zip: ZipFile): Result {
        val dump = zip.getEntry("journal.json") ?: error("This isn’t a journal export")
        val text = zip.getInputStream(dump).use { it.readBytes().decodeToString() }
        // Everything is parsed before anything is added, so a damaged file changes nothing.
        val entries = json.decodeFromString<ExportFile>(text).entries.map { it to it.toEntry() }

        val present = dao.all().mapTo(HashSet()) { key(it.entry) }
        var added = 0
        for ((exported, entry) in entries) {
            if (!present.add(key(entry))) continue
            val photos = exported.attachments.mapNotNull { path ->
                val name = path.removePrefix("attachments/").takeIf(::isSafeFileName) ?: return@mapNotNull null
                val target = File(attachmentsDir, name)
                val packed = zip.getEntry(path)
                if (!target.exists()) {
                    if (packed == null) return@mapNotNull null
                    zip.getInputStream(packed).use { from -> target.outputStream().use { from.copyTo(it) } }
                }
                name
            }
            dao.insertWithPhotos(
                entry,
                photos.mapIndexed { i, name ->
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                    Attachment(entryId = 0, fileName = name, mimeType = mime ?: "image/jpeg", position = i)
                },
            )
            added++
        }
        return Result(added, entries.size - added)
    }

    private fun ExportEntry.toEntry() = Entry(
        date = LocalDate.parse(date),
        title = title,
        body = body,
        createdAt = Instant.parse(createdAt).toEpochMilli(),
        updatedAt = Instant.parse(updatedAt).toEpochMilli(),
    )

    private fun key(e: Entry) = listOf(e.date, e.createdAt, e.title.trim(), e.body.trimEnd())
}
