package com.knap43.journal.ui.timeline

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.knap43.journal.data.FolderSync

/** Chooses the folder in which the entries live as files. */
@Composable
fun FolderDialog(folder: FolderSync, onDismiss: () -> Unit) {
    val status by folder.status.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) folder.choose(uri)
    }
    val name = status.folder

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Journal folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (name == null) {
                    Text("Keep each entry as a Markdown file that other apps can open and edit. Changes go both ways, deletions included.")
                    Text("Choose a folder just for the journal: every .md file in it becomes an entry, and other apps with access to your files can read it.")
                } else {
                    Text("Entries are kept in “$name”. Edits made there appear when you open the journal.")
                    status.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { pick.launch(null) }) { Text(if (name == null) "Choose folder" else "Change folder") }
        },
        dismissButton = {
            if (name == null) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            } else {
                TextButton(onClick = { folder.disconnect() }) { Text("Stop using it") }
            }
        },
    )
}
