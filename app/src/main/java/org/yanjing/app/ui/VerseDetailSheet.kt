@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.yanjing.app.ui

import org.yanjing.app.i18n.tr

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.yanjing.app.*
import org.yanjing.app.R
import org.yanjing.app.core.*
import kotlinx.coroutines.CancellationException

@Composable
fun VerseDetailSheet(detail: DetailState, state: AppState, model: AppViewModel,
                     save: (Verse, BibleVersion) -> Unit, copy: (Verse, BibleVersion) -> Unit,
                     onEdit: (Verse, BibleVersion) -> Unit, onRead: (VerseKey, BibleVersion) -> Unit) {
    var tab by remember(detail.key, detail.version) { mutableIntStateOf(0) }
    var across by remember(detail.key, detail.version) { mutableStateOf(false) }
    var related by remember(detail.key, detail.version, across) { mutableStateOf<List<SearchGroup>?>(null) }
    var completed by remember(detail.key, detail.version, across) { mutableStateOf(false) }
    var failed by remember(detail.key, detail.version, across) { mutableStateOf(false) }
    LaunchedEffect(detail.key, detail.version, tab, across) {
        if (tab == 2 && !completed) {
            try { related = model.related(detail, across) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            completed = true
        }
    }
    val context = LocalContext.current
    var image by remember { mutableStateOf<SharePassage?>(null) }
    ModalBottomSheet(onDismissRequest = model::closeDetail, sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(detail.key.reference, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = model::closeDetail) { Symbol(R.drawable.sym_close, tr(R.string.ui_ab752a7650)) }
            }
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(if (detail.version.isClassical) tr(R.string.ui_d30cd3b64f) else tr(R.string.ui_18f35c09c9)) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(tr(R.string.ui_6fc38ef360)) })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(tr(R.string.related_passages)) },
                    modifier = Modifier.testTag("detail.related"))
            }
            when {
                tab == 2 -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text(tr(R.string.offline_similarity), style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.testTag("detail.related.scope"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !across, onClick = { across = false }, label = { Text(tr(R.string.same_text)) })
                            FilterChip(selected = across, onClick = { across = true }, label = { Text(tr(R.string.across_texts)) },
                                modifier = Modifier.testTag("detail.related.across"))
                        }
                    }
                    when {
                        !completed -> item { CircularProgressIndicator() }
                        failed -> item { Text(tr(R.string.ui_cb3a0faf06)) }
                        related == null -> item { Text(tr(R.string.no_semantic_index)) }
                        related.orEmpty().isEmpty() -> item { Text(tr(R.string.no_related_passages)) }
                        else -> for (group in related.orEmpty()) {
                            item(key = group.version.id) {
                                Text(groupTitle(group.version) + " · " + tr(R.string.hit_count, group.total), style = MaterialTheme.typography.titleMedium)
                                CorpusSource(group.version)
                            }
                            items(group.hits.size, key = { "${group.version.id}/${group.hits[it].verse.key.encoded}" }) { index ->
                                val verse = group.hits[index].verse
                                val version = group.version
                                VerseCard(verse, version, state.saved.any { it.version == version && it.verse.key == verse.key }, state.fontSize,
                                    onOpen = { model.openDetail(verse, version) }, onSave = { save(verse, version) }, onCopy = { copy(verse, version) },
                                    extra = { TextButton(onClick = { onRead(verse.key, version) }) { Text(tr(R.string.ui_3012027875)) } },
                                    onShare = { shareVerse(context, verse, version) }, modifier = Modifier.testTag("detail.related.result"))
                            }
                        }
                    }
                }
                detail.loading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                detail.error != null -> EmptyState(R.drawable.sym_info, tr(R.string.ui_d1d044826a), detail.error)
                else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (tab == 0) {
                        item {
                            val verse = detail.comparisons[detail.version] ?: detail.context.firstOrNull { it.key == detail.key }
                            Column {
                                TextButton(onClick = { onRead(detail.key, detail.version) }, modifier = Modifier.testTag("detail.readChapter")) {
                                    Text(tr(if (detail.version.isClassical) R.string.ui_b6d0d028d7 else R.string.ui_3012027875))
                                }
                                if (verse != null) TextButton(onClick = { onEdit(verse, detail.version) }, modifier = Modifier.testTag("detail.editNote")) {
                                    Text(tr(R.string.edit_notes))
                                }
                            }
                        }
                        item { Text(if (detail.version.isClassical) tr(R.string.ui_bc8c5659e0) else tr(R.string.ui_ad84f54382), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(detail.version.peers.size, key = { detail.version.peers[it].id }) { i ->
                            val version = detail.version.peers[i]
                            val verse = detail.comparisons[version]
                            OutlinedCard {
                                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(version.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                                        if (verse != null) IconButton(onClick = { save(verse, version) }) {
                                            val saved = state.saved.any { it.verse.key == verse.key && it.version == version }
                                            Symbol(if (saved) R.drawable.sym_bookmark_filled else R.drawable.sym_bookmark, if (saved) tr(R.string.ui_6f04186a09, version.title) else tr(R.string.ui_6069913efc, version.title))
                                        }
                                    }
                                    if (verse != null && verse.key != detail.key) Text(tr(R.string.ui_c56e3871a7, verse.key.reference), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                                    SelectionContainer { Text(verse?.text ?: tr(R.string.ui_abb0fd4d63), style = verseTextStyle(version,state.fontSize), modifier = Modifier.fillMaxWidth().padding(end = 8.dp)) }
                                    if (!verse?.searchGloss.isNullOrEmpty()) {
                                        Text(tr(R.string.ui_116add13fa), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                                        Text(verse.searchGloss, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
                                    }
                                    CorpusSource(version)
                                    if (verse != null) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = { image = SharePassage(listOf(verse), version) }, modifier = Modifier.testTag("detail.image.${version.id}")) { Symbol(R.drawable.sym_image); Spacer(Modifier.width(8.dp)); Text(tr(R.string.share_image)) }
                                        TextButton(onClick = { shareVerse(context, verse, version) }) { Symbol(R.drawable.sym_share); Spacer(Modifier.width(8.dp)); Text(tr(R.string.ui_7e564575eb)) }
                                        TextButton(onClick = { copy(verse, version) }) { Symbol(R.drawable.sym_content_copy); Spacer(Modifier.width(8.dp)); Text(tr(R.string.ui_63d90d9773)) }
                                    }
                                }
                            }
                        }
                    } else {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(detail.version.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                TextButton(onClick = { onRead(detail.key, detail.version) }) { Text(if (detail.version.isClassical) tr(R.string.ui_b6d0d028d7) else tr(R.string.ui_3012027875)); Symbol(R.drawable.sym_arrow_forward) }
                            }
                        }
                        val verses = detail.context.filter { it.key.verse in (detail.key.verse - 3)..(detail.key.verse + 3) }
                        items(verses.size, key = { verses[it].key.encoded }) { i ->
                            val verse = verses[i]
                            val selected = verse.key == detail.key
                            Surface(shape = MaterialTheme.shapes.medium, color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(tr(R.string.ui_2a6bb329fb, verse.key.chapter, verse.key.verse, if (selected) tr(R.string.ui_073efc46ad) else ""), style = MaterialTheme.typography.labelLarge)
                                    SelectionContainer { Text(verse.text, style = verseTextStyle(detail.version,state.fontSize), modifier = Modifier.fillMaxWidth()) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    image?.let { ShareImageDialog(it) { image = null } }
}
