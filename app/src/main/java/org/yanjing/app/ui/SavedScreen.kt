@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.yanjing.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.yanjing.app.AppState
import org.yanjing.app.AppViewModel
import org.yanjing.app.R
import org.yanjing.app.core.*
import org.yanjing.app.data.BackupPreview
import org.yanjing.app.data.SavedBackup
import org.yanjing.app.data.SavedVerse
import org.yanjing.app.i18n.tr

@Composable
internal fun SavedScreen(state: AppState, model: AppViewModel, save: (Verse, BibleVersion) -> Unit,
                         copy: (Verse, BibleVersion) -> Unit, edit: (SavedVerse) -> Unit) {
    var scripture by rememberSaveable { mutableStateOf<Scripture?>(null) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val tags = remember(state.saved) { state.saved.flatMap { it.tags }.distinct().sorted() }
    LaunchedEffect(tags) { tag?.let { if (it !in tags) tag = null } }
    val filtered = remember(state.saved, scripture, tag, query) { model.filteredSaved(scripture, tag, query) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { BackupActions(state.saved, model, state.savedReady, state.highlights) }
        if (state.saved.isNotEmpty()) {
            item {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(tr(R.string.saved_filter)) }, modifier = Modifier.fillMaxWidth().testTag("saved.filter"))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = scripture == null, onClick = { scripture = null }, label = { Text(tr(R.string.all_texts)) })
                    for (tradition in Scripture.entries) FilterChip(selected = scripture == tradition,
                        onClick = { scripture = tradition }, label = { Text(tradition.title) })
                }
                if (tags.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = tag == null, onClick = { tag = null }, label = { Text(tr(R.string.any_tag)) })
                    for (value in tags) FilterChip(selected = tag == value, onClick = { tag = value }, label = { Text(value) })
                }
                Text(tr(R.string.ui_7c998110df, filtered.size), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (filtered.isEmpty()) item {
            if (state.saved.isEmpty()) EmptyState(R.drawable.sym_bookmark, tr(R.string.ui_550c1bce78), tr(R.string.ui_66104bccc5))
            else Text(tr(R.string.saved_no_matches))
        }
        items(filtered, key = { it.id }) { item ->
            VerseCard(item.verse, item.version, true, state.fontSize,
                onOpen = { model.openDetail(item.verse, item.version) }, onSave = { save(item.verse, item.version) },
                onCopy = { copy(item.verse, item.version) }, extra = {
                    if (item.note.isNotBlank()) Text(item.note, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("saved.note.preview"))
                    if (item.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (value in item.tags) AssistChip(onClick = { tag = value }, label = { Text(value) })
                    }
                    TextButton(onClick = { edit(item) }, modifier = Modifier.testTag("saved.edit")) { Text(tr(R.string.edit_notes)) }
                })
        }
    }
}

@Composable
internal fun NoteEditor(item: SavedVerse, dismiss: () -> Unit, save: (String, List<String>) -> Unit) {
    var note by rememberSaveable(item.id) { mutableStateOf(item.note) }
    var tags by rememberSaveable(item.id) { mutableStateOf(item.tags.joinToString(", ")) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(item.verse.key.reference, style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(note, { note = SavedBackup.note(it) }, label = { Text(tr(R.string.passage_note)) },
            minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth().testTag("note.text"))
        OutlinedTextField(tags, { tags = it }, label = { Text(tr(R.string.passage_tags)) },
            supportingText = { Text(tr(R.string.tag_hint)) }, modifier = Modifier.fillMaxWidth().testTag("note.tags"))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = dismiss) { Text(tr(R.string.ui_2cd0f3be87)) }
            Button(onClick = { save(note, tags.split(',', '，', '、')) }, modifier = Modifier.testTag("note.save")) {
                Text(tr(R.string.ui_c0b3fbff51))
            }
        }
    }
}

@Composable
internal fun BackupActions(saved: List<SavedVerse>, model: AppViewModel, enabled: Boolean, highlights: Map<String, HighlightColor>) {
    var expanded by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<BackupPreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    fun write(uri: android.net.Uri, markdown: Boolean) {
        busy = true
        message = null
        val snapshot = saved
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val bytes = if (markdown) SavedBackup.markdown(snapshot, ::versionCredit) else SavedBackup.json(snapshot, highlights = highlights)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.backup_write_error }
            finally { busy = false }
        }
    }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let { write(it, false) } }
    val markdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri -> uri?.let { write(it, true) } }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            message = null
            scope.launch {
                try {
                    preview = withContext(Dispatchers.IO) { requireNotNull(resolver.openInputStream(uri)).use { model.previewBackup(it) } }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = R.string.backup_error }
                finally { busy = false }
            }
        }
    }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled && !busy, modifier = Modifier.testTag("saved.backup")) { Text(tr(R.string.backup_tools)) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(tr(R.string.backup_export)) }, onClick = { expanded = false; json.launch("yanjing-backup.json") })
            DropdownMenuItem(text = { Text(tr(R.string.notes_export)) }, onClick = { expanded = false; markdown.launch("yanjing-notes.md") })
            DropdownMenuItem(text = { Text(tr(R.string.backup_import)) }, onClick = { expanded = false; importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) })
        }
    }
    message?.let { Text(tr(it), style = MaterialTheme.typography.bodyMedium) }
    preview?.let { proposed ->
        val (added, updated, ignored) = proposed.summary(saved)
        AlertDialog(onDismissRequest = { preview = null }, title = { Text(tr(R.string.backup_confirm)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr(R.string.backup_summary, added, updated, ignored))
                if (proposed.highlights.isNotEmpty()) Text(tr(R.string.backup_highlights, proposed.highlights.size))
                Text(tr(R.string.backup_merge_rule))
            } },
            confirmButton = { TextButton(onClick = { model.mergeBackup(proposed); preview = null; message = R.string.backup_done }) { Text(tr(R.string.backup_confirm)) } },
            dismissButton = { TextButton(onClick = { preview = null }) { Text(tr(R.string.ui_2cd0f3be87)) } })
    }
}
