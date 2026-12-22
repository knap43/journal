package com.knap43.journal

import android.app.Application
import com.knap43.journal.data.Exporter
import com.knap43.journal.data.FolderSync
import com.knap43.journal.data.Importer
import com.knap43.journal.data.JournalDatabase
import com.knap43.journal.data.JournalRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class JournalApp : Application() {
    /** Outlives any screen, so a save started on the way out always finishes. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val dao by lazy { JournalDatabase.create(this).dao() }
    private val attachmentsDir by lazy { File(filesDir, "attachments").apply { mkdirs() } }

    val folder by lazy { FolderSync(this, dao, attachmentsDir, appScope) }
    val repository by lazy { JournalRepository(this, dao, attachmentsDir, folder) }
    val importer by lazy { Importer(this, dao, attachmentsDir) }
    val exporter by lazy { Exporter(this, repository) }
}
