package com.knap43.journal.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer

/** The folder the user picked, through the system's document access. Every call may throw. */
class JournalFolder(context: Context, private val tree: Uri) {
    private val resolver = context.contentResolver
    val rootId: String = DocumentsContract.getTreeDocumentId(tree)

    data class Doc(val id: String, val name: String, val modified: Long, val size: Long, val isDirectory: Boolean) {
        /** Changes whenever the file is written. */
        val stamp: String get() = "$modified/$size"
    }

    fun displayName(): String = stat(rootId).name

    fun list(parentId: String = rootId): List<Doc> =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId))

    fun stat(id: String): Doc =
        query(uri(id)).firstOrNull() ?: throw FileNotFoundException("File is gone")

    /** Fails on text that isn't UTF-8, rather than mangling it. */
    fun readText(id: String): String {
        val bytes = resolver.openInputStream(uri(id))?.use { it.readBytes() } ?: throw IOException("Cannot read file")
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    fun writeText(id: String, text: String): Doc {
        val out = resolver.openOutputStream(uri(id), "wt") ?: throw IOException("Cannot write file")
        out.use { it.write(text.toByteArray()) }
        return stat(id)
    }

    fun copyIn(id: String, from: File) {
        val out = resolver.openOutputStream(uri(id), "wt") ?: throw IOException("Cannot write file")
        out.use { sink -> from.inputStream().use { it.copyTo(sink) } }
    }

    fun copyOut(id: String, to: File) {
        val part = File(to.parentFile, "${to.name}.part")
        val input = resolver.openInputStream(uri(id)) ?: throw IOException("Cannot read file")
        input.use { source -> part.outputStream().use { source.copyTo(it) } }
        if (!part.renameTo(to)) throw IOException("Cannot store photo")
    }

    fun create(parentId: String, name: String, mime: String): Doc {
        val made = DocumentsContract.createDocument(resolver, uri(parentId), mime, name)
            ?: throw IOException("Cannot create file")
        val doc = stat(DocumentsContract.getDocumentId(made))
        // Some providers add an extension of their own.
        return if (doc.name == name) doc else runCatching { rename(doc.id, name) }.getOrDefault(doc)
    }

    fun rename(id: String, name: String): Doc {
        val renamed = DocumentsContract.renameDocument(resolver, uri(id), name)
        return stat(renamed?.let(DocumentsContract::getDocumentId) ?: id)
    }

    fun delete(id: String) {
        if (!DocumentsContract.deleteDocument(resolver, uri(id))) throw IOException("Cannot delete file")
    }

    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun query(uri: Uri): List<Doc> {
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SIZE,
            Document.COLUMN_MIME_TYPE,
        )
        val cursor = resolver.query(uri, columns, null, null, null) ?: throw IOException("Cannot open the folder")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    add(
                        Doc(
                            id = it.getString(0),
                            name = it.getString(1).orEmpty(),
                            modified = it.getLong(2),
                            size = it.getLong(3),
                            isDirectory = it.getString(4) == Document.MIME_TYPE_DIR,
                        ),
                    )
                }
            }
        }
    }
}
