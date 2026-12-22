package com.knap43.journal.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

@Dao
abstract class JournalDao {

    @Transaction
    @Query("SELECT * FROM entries ORDER BY date DESC, createdAt DESC")
    abstract fun observeAll(): Flow<List<EntryWithAttachments>>

    /** [pattern] must already be a LIKE pattern, escaped with '\'. */
    @Transaction
    @Query(
        """
        SELECT * FROM entries
        WHERE title LIKE :pattern ESCAPE '\' OR body LIKE :pattern ESCAPE '\'
        ORDER BY date DESC, createdAt DESC
        """,
    )
    abstract fun search(pattern: String): Flow<List<EntryWithAttachments>>

    @Transaction
    @Query("SELECT * FROM entries WHERE id = :id")
    abstract suspend fun get(id: Long): EntryWithAttachments?

    @Transaction
    @Query("SELECT * FROM entries ORDER BY date ASC, createdAt ASC")
    abstract suspend fun all(): List<EntryWithAttachments>

    @Insert
    abstract suspend fun insert(entry: Entry): Long

    @Query("SELECT * FROM entries WHERE id = :id")
    abstract fun observeOne(id: Long): Flow<Entry?>

    /** Saves an edit made in the app, unless the entry is no longer the version it was made to. */
    @Query(
        """
        UPDATE entries SET date = :date, title = :title, body = :body, updatedAt = :now, pending = 1
        WHERE id = :id AND updatedAt = :expectedUpdatedAt
        """,
    )
    abstract suspend fun saveText(id: Long, date: LocalDate, title: String, body: String, now: Long, expectedUpdatedAt: Long): Int

    /** Notes a change to the entry's photos. */
    @Query("UPDATE entries SET updatedAt = MAX(updatedAt + 1, :now), pending = 1 WHERE id = :id")
    abstract suspend fun touch(id: Long, now: Long)

    // --- Journal folder ---

    @Query("UPDATE entries SET fileName = :fileName, fileStamp = :fileStamp, fileHash = :fileHash WHERE id = :id")
    abstract suspend fun link(id: Long, fileName: String, fileStamp: String, fileHash: String): Int

    @Query("UPDATE entries SET pending = 0 WHERE id = :id AND updatedAt = :updatedAt")
    abstract suspend fun markWritten(id: Long, updatedAt: Long)

    @Query("UPDATE entries SET fileName = NULL, fileStamp = NULL, fileHash = NULL, pending = 1 WHERE id = :id")
    abstract suspend fun unlink(id: Long)

    @Query("UPDATE entries SET fileName = NULL, fileStamp = NULL, fileHash = NULL, pending = 1")
    abstract suspend fun unlinkAll()

    @Query("DELETE FROM entries WHERE id = :id AND updatedAt = :updatedAt AND pending = 0")
    abstract suspend fun deleteIfUnchanged(id: Long, updatedAt: Long): Int

    /** How many places still show the photo. */
    @Query(
        """
        SELECT (SELECT COUNT(*) FROM attachments WHERE fileName = :fileName)
             + (SELECT COUNT(*) FROM entries WHERE instr(body, :fileName) > 0)
        """,
    )
    abstract suspend fun photoUses(fileName: String): Int

    @Update
    protected abstract suspend fun replace(entry: Entry)

    @Query("DELETE FROM attachments WHERE entryId = :entryId")
    protected abstract suspend fun deletePhotos(entryId: Long)

    @Transaction
    open suspend fun insertWithPhotos(entry: Entry, photos: List<Attachment>): Long {
        val id = insert(entry)
        photos.forEach { insert(it.copy(id = 0, entryId = id)) }
        return id
    }

    /** False if the entry changed in the app since [expectedUpdatedAt]; it is then left as it is. */
    @Transaction
    open suspend fun applyOutsideEdit(entry: Entry, expectedUpdatedAt: Long, photos: List<Attachment>): Boolean {
        val current = get(entry.id)?.entry ?: return false
        if (current.updatedAt != expectedUpdatedAt || current.pending) return false
        replace(entry)
        deletePhotos(entry.id)
        photos.forEach { insert(it.copy(id = 0, entryId = entry.id)) }
        return true
    }

    @Query("DELETE FROM entries WHERE id = :id")
    abstract suspend fun deleteEntry(id: Long)

    @Insert
    abstract suspend fun insert(attachment: Attachment): Long

    @Delete
    abstract suspend fun delete(attachment: Attachment)

    @Query("SELECT COALESCE(MAX(position), -1) FROM attachments WHERE entryId = :entryId")
    abstract suspend fun maxPosition(entryId: Long): Int
}
