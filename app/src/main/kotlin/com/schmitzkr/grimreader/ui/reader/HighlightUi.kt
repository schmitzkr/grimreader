package com.schmitzkr.grimreader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schmitzkr.grimreader.core.model.Highlight
import com.schmitzkr.grimreader.ui.components.EmptyState

/** What can be done with the text selected in the page. */
@Composable
fun SelectionBar(busy: Boolean, onHighlight: () -> Unit, onNote: () -> Unit, modifier: Modifier = Modifier) {
    ReaderBar(modifier) {
        TextButton(onClick = onHighlight, enabled = !busy) { Text("Highlight") }
        TextButton(onClick = onNote, enabled = !busy) { Text("Add note") }
    }
}

/**
 * One highlight's text and an editable note. [onDelete] is null for a draft, which is not
 * saved yet. Stays open with [error] when a change fails, and cannot be closed while one is
 * under way: closing would look like a cancel, but the change would still go through.
 * [position] (the CFI) ties what was typed to this highlight.
 */
@Composable
fun HighlightDialog(
    title: String,
    text: String,
    position: String,
    initialNote: String,
    busy: Boolean,
    error: String?,
    onSave: (String) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var note by rememberSaveable(position) { mutableStateOf(initialNote) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note") },
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(note) }, enabled = !busy) { Text("Save") } },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(
                        onClick = onDelete,
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Delete") }
                }
                TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
            }
        },
    )
}

/** Every highlight in the book: tap to go there, or the pencil to change it. */
@Composable
fun HighlightList(highlights: List<Highlight>, onOpen: (Highlight) -> Unit, onEdit: (Highlight) -> Unit) {
    Text("Highlights", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(24.dp, 8.dp))
    if (highlights.isEmpty()) {
        EmptyState("No highlights yet. Press and hold text in the book to select it.", Modifier.height(200.dp))
        return
    }
    LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        items(highlights, key = { it.id }) { h ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(h) }.padding(start = 24.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(h.text, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    h.note?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    h.chapterTitle?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = { onEdit(h) }) { Icon(Icons.Rounded.Edit, "Edit highlight") }
            }
        }
    }
}
