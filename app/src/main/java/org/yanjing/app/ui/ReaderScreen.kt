@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.yanjing.app.ui

import org.yanjing.app.i18n.tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.yanjing.app.*
import org.yanjing.app.R
import org.yanjing.app.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
fun ReaderScreen(state: AppState, model: AppViewModel) {
    var picker by remember { mutableStateOf(false) }
    var parallelPicker by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val context = LocalContext.current
    val speech by model.speech.state.collectAsState()
    var selection by remember(state.version, state.readerBook, state.readerChapter) { mutableStateOf(emptySet<VerseKey>()) }
    var image by remember { mutableStateOf<SharePassage?>(null) }
    BackHandler(selection.isNotEmpty()) { selection = emptySet() }
    LaunchedEffect(state.readerJump, state.loading, state.chapter) {
        if (!state.loading && state.chapter.isNotEmpty()) {
            val (verse, requested) = model.readerStart()
            val target = state.chapter.indexOfFirst { it.key.verse == verse }
            when {
                target < 0 -> scroll.scrollToItem(0)
                requested -> scroll.animateScrollToItem(target + 1)
                else -> scroll.scrollToItem(target + 1)
            }
            // Item 0 is the chapter heading. Record the first visible verse once scrolling settles.
            snapshotFlow { scroll.firstVisibleItemIndex }.collectLatest { index ->
                delay(300)
                model.readerPosition(state.chapter.getOrNull(index - 1)?.key?.verse)
            }
        }
    }
    LaunchedEffect(speech.current) {
        val index = state.chapter.indexOfFirst { "${state.version.id}/${it.key.encoded}" == speech.current }
        if (index >= 0 && scroll.layoutInfo.visibleItemsInfo.none { it.index == index + 1 }) scroll.animateScrollToItem(index + 1)
    }
    fun speakFrom(first: Int) = model.speech.speak(
        state.chapter.drop(first).map { SpeechItem("${state.version.id}/${it.key.encoded}", it.text) }, SpeechController.locale(state.version))
    fun open(chapter: ChapterRef) = model.read(chapter.book, chapter.chapter)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { state.previousChapter?.let(::open) }, enabled = !state.loading && state.previousChapter != null) { Symbol(R.drawable.sym_arrow_back, if (state.version.isClassical) tr(R.string.ui_5e50d51846) else tr(R.string.ui_393f2a5120)) }
            FilledTonalButton(onClick = { picker = true }, modifier = Modifier.weight(1f), enabled = !state.loading) {
                Text(readerChapterTitle(state))
                Spacer(Modifier.width(8.dp)); Symbol(R.drawable.sym_expand_more)
            }
            IconButton(onClick = { if (speech.active) model.speech.stop() else speakFrom((scroll.firstVisibleItemIndex - 1).coerceAtLeast(0)) },
                enabled = !state.loading && state.chapter.isNotEmpty(), modifier = Modifier.testTag("reader.speak")) {
                Symbol(if (speech.active) R.drawable.sym_stop else R.drawable.sym_volume, tr(if (speech.active) R.string.speech_stop else R.string.speech_start))
            }
            IconButton(onClick = { state.nextChapter?.let(::open) }, enabled = !state.loading && state.nextChapter != null) { Symbol(R.drawable.sym_arrow_forward, if (state.version.isClassical) tr(R.string.ui_673ee5a5a4) else tr(R.string.ui_9443994bc3)) }
        }
        if (!state.version.isClassical) Box(Modifier.padding(horizontal = 16.dp)) {
            TextButton(onClick = { parallelPicker = true }, modifier = Modifier.testTag("reader.parallel")) {
                Text(tr(R.string.parallel_version) + " · " + (state.parallelVersion?.title ?: tr(R.string.parallel_off)))
            }
            DropdownMenu(parallelPicker, onDismissRequest = { parallelPicker = false }) {
                DropdownMenuItem(text = { Text(tr(R.string.parallel_off)) }, onClick = { model.parallelVersion(null); parallelPicker = false })
                for (peer in state.version.peers.filter { it != state.version }) DropdownMenuItem(
                    text = { Text(peer.title) }, onClick = { model.parallelVersion(peer); parallelPicker = false })
            }
        }
        speech.message?.let { message ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(message), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = model.speech::clearMessage) { Symbol(R.drawable.sym_close, tr(R.string.ui_ab752a7650)) }
            }
        }
        if (state.loading) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else if (state.error != null) EmptyState(R.drawable.sym_info, tr(R.string.ui_573afa897f), state.error, action = { Button(onClick = { model.loadVersion(state.version) }) { Text(tr(R.string.ui_b8784c8dd5)) } })
        else LazyColumn(state = scroll, modifier = Modifier.weight(1f).testTag("reader.list"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Text(state.version.title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
                Text(if(state.version.isAnalects) tr(R.string.ui_c8886dc3da, Analects.chapterName(state.readerChapter)) else if(state.version.isQuran) tr(R.string.ui_d8fe21c999, state.readerChapter) else readerChapterTitle(state), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
                CorpusSource(state.version)
                state.parallelVersion?.let { CorpusSource(it) }
                if (state.version.isRtl) Quran.chapterPrelude(state.readerChapter)?.let { prelude ->
                    Text(prelude, style = verseTextStyle(state.version,state.fontSize), textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
                }
            }
            items(state.chapter.size, key = { state.chapter[it].key.encoded }) { i ->
                val verse = state.chapter[i]
                val saved = state.saved.any { it.verse.key == verse.key && it.version == state.version }
                val highlighted = state.readerHighlight == verse.key.verse
                val chosen = verse.key in selection
                val mark = state.highlights["${state.version.id}/${verse.key.encoded}"]
                fun toggle() { selection = if (chosen) selection - verse.key else selection + verse.key }
                Surface(shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.testTag(if (highlighted) "reader.highlight" else "reader.verse.${verse.key.encoded}")
                        .semantics { selected = chosen }
                        .combinedClickable(onLongClickLabel = tr(R.string.select_verses), onLongClick = ::toggle, onClick = {
                            if (selection.isNotEmpty()) toggle()
                            else { if (!highlighted) model.clearHighlight(); model.openDetail(verse) }
                        }),
                    color = when {
                        chosen -> MaterialTheme.colorScheme.tertiaryContainer
                        speech.current == "${state.version.id}/${verse.key.encoded}" -> MaterialTheme.colorScheme.surfaceContainerHighest
                        highlighted -> MaterialTheme.colorScheme.primaryContainer
                        mark != null -> Color(mark.argb).copy(alpha = 0.32f).compositeOver(MaterialTheme.colorScheme.surface)
                        saved -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surface
                    }) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(verse.key.verse.toString(), style = MaterialTheme.typography.labelMedium, color = if (chosen) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.primary, modifier = Modifier.widthIn(min = 20.dp).padding(top = 5.dp))
                            Text(verse.text, style = verseTextStyle(state.version,state.fontSize,1.8f), modifier = Modifier.weight(1f))
                        }
                        val peer = state.parallelVersion
                        val aligned = state.parallel
                        if (peer != null && aligned != null) {
                            val matches = aligned[verse.key].orEmpty()
                            if (matches.isEmpty()) Text(tr(R.string.parallel_missing), style = MaterialTheme.typography.bodySmall)
                            for (match in matches) {
                                Text(match.key.reference, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(match.text, style = verseTextStyle(peer, state.fontSize), textAlign = if (peer.isRtl) TextAlign.Right else TextAlign.Start,
                                    modifier = Modifier.fillMaxWidth().testTag("reader.parallel.${match.key.encoded}"))
                            }
                        }
                    }
                }
            }
            item {
                state.nextChapter?.let { next ->
                    OutlinedButton(onClick = { open(next) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("reader.continue")) {
                        Text(tr(R.string.continue_reading, readerChapterTitle(state, next)))
                    }
                }
                Text((if (state.version.isClassical) tr(R.string.ui_ca8b90f98d) else tr(R.string.ui_29d3c74283)) + tr(R.string.select_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
            }
        }
        if (selection.isNotEmpty() && !state.loading) {
            val verses = state.chapter.filter { it.key in selection }
            SelectionActions(verses, state, clear = { selection = emptySet() },
                highlight = { model.highlight(verses, state.version, it); selection = emptySet() },
                copy = { copyPassage(context, verses, state.version); selection = emptySet() },
                share = { sharePassage(context, verses, state.version) },
                image = { image = SharePassage(verses, state.version) },
                save = { model.saveRange(verses, state.version); selection = emptySet() },
                speak = {
                    model.speech.speak(verses.map { SpeechItem("${state.version.id}/${it.key.encoded}", it.text) }, SpeechController.locale(state.version))
                    selection = emptySet()
                })
        }
    }
    image?.let { ShareImageDialog(it) { image = null } }
    if (picker) {
        if (state.version.isAnalects) AnalectsChapterPicker(state.readerChapter, { picker = false }) { model.read(Analects.BOOK,it) }
        else if(state.version.isClassical) ClassicChapterPicker(Classics.forVersion(state.version)!!,state.readerChapter,{picker=false}) { model.read(state.version.defaultBook,it) }
        else if (state.version.isQuran) QuranChapterPicker(state.readerChapter, { picker = false }) { model.read(Quran.BOOK,it) }
        else ChapterPicker(state, { picker = false }, model::read)
    }
}

private fun readerChapterTitle(state: AppState, target: ChapterRef = ChapterRef(state.readerBook, state.readerChapter)): String = when {
    state.version.isClassical -> Classics.forVersion(state.version)!!.chapterTitle(target.chapter)
    state.version.isQuran -> Quran.chapterTitle(target.chapter)
    state.version==BibleVersion.VULGATE -> tr(R.string.ui_a8b275439c, Vulgate.bookName(target.book), target.chapter)
    else -> tr(R.string.ui_94f19500d5, org.yanjing.app.i18n.I18n.bookName(target.book), target.chapter)
}

@Composable
private fun SelectionActions(verses: List<Verse>, state: AppState, clear: () -> Unit, highlight: (HighlightColor?) -> Unit,
                             copy: () -> Unit, share: () -> Unit, image: () -> Unit, save: () -> Unit, speak: () -> Unit) {
    if (verses.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, modifier = Modifier.testTag("reader.selection")) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(passageReference(verses.map { it.key }), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = clear) { Symbol(R.drawable.sym_close, tr(R.string.select_clear)) }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                for (color in HighlightColor.entries) {
                    val label = tr(R.string.highlight_color, tr(when (color) {
                        HighlightColor.YELLOW -> R.string.color_yellow; HighlightColor.GREEN -> R.string.color_green
                        HighlightColor.BLUE -> R.string.color_blue; HighlightColor.PINK -> R.string.color_pink
                    }))
                    IconButton(onClick = { highlight(color) }, modifier = Modifier.testTag("highlight.${color.id}").semantics { contentDescription = label }) {
                        Box(Modifier.size(24.dp).background(Color(color.argb), CircleShape))
                    }
                }
                if (verses.any { "${state.version.id}/${it.key.encoded}" in state.highlights }) IconButton(onClick = { highlight(null) }, modifier = Modifier.testTag("highlight.none")) {
                    Symbol(R.drawable.sym_color_reset, tr(R.string.highlight_remove))
                }
                IconButton(onClick = copy, modifier = Modifier.testTag("selection.copy")) { Symbol(R.drawable.sym_content_copy, tr(R.string.ui_63d90d9773)) }
                IconButton(onClick = save, modifier = Modifier.testTag("selection.save")) { Symbol(R.drawable.sym_bookmark, tr(R.string.save_passage_range)) }
                IconButton(onClick = share) { Symbol(R.drawable.sym_share, tr(R.string.ui_7e564575eb)) }
                IconButton(onClick = image, modifier = Modifier.testTag("selection.image")) { Symbol(R.drawable.sym_image, tr(R.string.share_image)) }
                IconButton(onClick = speak) { Symbol(R.drawable.sym_volume, tr(R.string.speech_start)) }
            }
        }
    }
}

@Composable
private fun ClassicChapterPicker(work: ClassicWork,current: Int,dismiss: () -> Unit,select: (Int) -> Unit) {
    AlertDialog(onDismissRequest=dismiss,title={Text(tr(R.string.ui_bd541337af, work.title))},text={
        LazyColumn(Modifier.heightIn(max=440.dp)) {
            items(work.names.size) { i -> ListItem(onClick={select(i+1);dismiss()},content={Text(work.chapterTitle(i+1))},
                supportingContent={Text(tr(R.string.ui_3efc94a541, work.verseCounts[i]))},trailingContent={if(current==i+1)Symbol(R.drawable.sym_check)}) }
        }
    },confirmButton={TextButton(onClick=dismiss){Text(tr(R.string.ui_2cd0f3be87))}})
}

@Composable
private fun AnalectsChapterPicker(current: Int, dismiss: () -> Unit, select: (Int) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr(R.string.ui_99c63124e6)) }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(Analects.names.size, key = { it }) { i ->
                ListItem(onClick = { select(i + 1); dismiss() },
                    content = { Text(Analects.chapterTitle(i + 1)) }, supportingContent = { Text(tr(R.string.ui_222425afab, Analects.verseCounts[i])) },
                    trailingContent = { if (current == i + 1) Symbol(R.drawable.sym_check) })
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(tr(R.string.ui_2cd0f3be87)) } })
}

@Composable
private fun QuranChapterPicker(current: Int, dismiss: () -> Unit, select: (Int) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr(R.string.ui_9b4d803f44)) }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(114, key = { it }) { i ->
                ListItem(onClick = { select(i + 1); dismiss() },
                    content = { Text(Quran.chapterTitle(i + 1)) }, supportingContent = { Text(tr(R.string.ui_4c1e9455db, Quran.verseCounts[i])) },
                    trailingContent = { if (current == i + 1) Symbol(R.drawable.sym_check) })
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(tr(R.string.ui_2cd0f3be87)) } })
}

@Composable
private fun ChapterPicker(state: AppState, dismiss: () -> Unit, select: (Int, Int) -> Unit) {
    var book by remember { mutableIntStateOf(state.readerBook) }
    val latin=state.version==BibleVersion.VULGATE
    var section by remember { mutableIntStateOf(if ((latin && book<147)||(!latin&&book<40)) 0 else 1) }
    // Canonical chapter counts, used only for the picker. The reader checks the actual local corpus.
    val chapterCounts = listOf(50,40,27,36,34,24,21,4,31,24,22,25,29,36,10,13,10,42,150,31,12,8,66,52,5,48,12,14,3,9,1,4,7,3,3,3,2,14,4,28,16,24,21,28,16,16,13,6,6,4,4,5,3,6,4,3,1,13,5,5,3,5,1,1,1,22)
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr(R.string.ui_1a138c26f1)) },
        text = {
            Column(Modifier.heightIn(max = 500.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(tr(R.string.ui_f9c7acfecb), tr(R.string.ui_a18281e062)).forEachIndexed { i, label -> SegmentedButton(selected = section == i, onClick = { section = i }, shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) } }
                }
                Row(Modifier.padding(top = 12.dp).heightIn(max = 380.dp)) {
                    val books = if(latin) { if(section==0)(101..146).toList() else(147..173).toList() } else if (section == 0) (1..39).toList() else (40..66).toList()
                    LazyColumn(Modifier.weight(1.2f)) {
                        items(books.size) { i ->
                            val b = books[i]
                            Surface(onClick = { book = b }, shape = MaterialTheme.shapes.medium,
                                color = if (book == b) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Text(if(latin)Vulgate.bookName(b) else org.yanjing.app.i18n.I18n.bookName(b), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp))
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    LazyColumn(Modifier.weight(1f)) {
                        item { Text(if(latin)Vulgate.bookName(book) else Books.shortNames[book - 1], style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(12.dp)) }
                        items(if(latin)Vulgate.chapterCount(book) else chapterCounts[book - 1]) { i ->
                            Surface(onClick = { select(book, i + 1); dismiss() }, shape = MaterialTheme.shapes.medium) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(tr(R.string.ui_e0bb0e98a0, i + 1), modifier = Modifier.weight(1f))
                                    if (book == state.readerBook && i + 1 == state.readerChapter) Symbol(R.drawable.sym_check)
                                }
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text(tr(R.string.ui_2cd0f3be87)) } })
}
