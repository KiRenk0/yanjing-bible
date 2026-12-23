@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.yanjing.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import org.yanjing.app.AppState
import org.yanjing.app.AppViewModel
import org.yanjing.app.R
import org.yanjing.app.core.*
import org.yanjing.app.i18n.I18n
import org.yanjing.app.i18n.tr

private val DailyScope.title: String get() = when (this) {
    DailyScope.ALL -> tr(R.string.all_texts)
    DailyScope.BIBLE -> Scripture.BIBLE.title
    DailyScope.QURAN -> Scripture.QURAN.title
    DailyScope.CONFUCIAN -> Scripture.ANALECTS.title
    DailyScope.BUDDHIST -> Scripture.BUDDHISM.title
    DailyScope.TAOIST -> Scripture.TAOISM.title
}

@Composable
internal fun DailyCard(state: AppState, model: AppViewModel, save: (Verse, BibleVersion) -> Unit) {
    // The app may stay open past midnight, or the preferred translation may have changed.
    LifecycleResumeEffect(state.version) { model.refreshDaily(); onPauseOrDispose { } }
    val (version, verse) = state.daily ?: return
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("daily")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.daily_passage), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Box {
                TextButton(onClick = { choosing = true }, modifier = Modifier.testTag("daily.scope")) { Text(state.dailyScope.title); Symbol(R.drawable.sym_expand_more) }
                DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                    for (scope in DailyScope.entries) DropdownMenuItem(text = { Text(scope.title) }, onClick = { choosing = false; model.dailyScope(scope) })
                }
            }
        }
        VerseCard(verse, version, state.saved.any { it.version == version && it.verse.key == verse.key }, state.fontSize,
            onOpen = { model.openDetail(verse, version) }, onSave = { save(verse, version) }, onCopy = { copyVerse(context, verse, version) },
            extra = { TextButton(onClick = { image = true }, modifier = Modifier.testTag("daily.image")) { Symbol(R.drawable.sym_image); Spacer(Modifier.width(8.dp)); Text(tr(R.string.share_image)) } })
    }
    if (image) ShareImageDialog(SharePassage(listOf(verse), version)) { image = false }
}

@Composable
private fun rememberCatalog(model: AppViewModel): ReadingCatalog? {
    var catalog by remember { mutableStateOf<ReadingCatalog?>(null) }
    LaunchedEffect(model) {
        catalog = try { model.readingCatalog() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    return catalog
}

@Composable
internal fun ThemeChips(model: AppViewModel, open: (String) -> Unit) {
    val catalog = rememberCatalog(model) ?: return
    val language = I18n.tag(LocalContext.current)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(tr(R.string.browse_themes), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (theme in catalog.themes) AssistChip(onClick = { open(theme.id) }, label = { Text(theme.title.resolve(language)) }, modifier = Modifier.testTag("theme.${theme.id}"))
        }
    }
}

@Composable
internal fun ThemeScreen(id: String, state: AppState, model: AppViewModel, save: (Verse, BibleVersion) -> Unit,
                         copy: (Verse, BibleVersion) -> Unit, back: () -> Unit) {
    val catalog = rememberCatalog(model)
    val theme = catalog?.themes?.firstOrNull { it.id == id }
    var groups by remember(id) { mutableStateOf<List<Pair<BibleVersion, List<Verse>>>?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(theme) {
        if (theme != null) try { groups = model.passages(theme.keys) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("theme.list")) {
        item {
            TextButton(onClick = back) { Symbol(R.drawable.sym_arrow_back); Spacer(Modifier.width(8.dp)); Text(tr(R.string.browse_themes)) }
            Text(theme?.title?.resolve(I18n.tag(context)).orEmpty(), style = MaterialTheme.typography.headlineMedium)
            Text(tr(R.string.theme_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
        val loaded = groups
        when {
            failed -> item { Text(tr(R.string.ui_cb3a0faf06)) }
            loaded == null -> item { CircularProgressIndicator() }
            else -> for ((version, verses) in loaded) {
                item(key = version.id) {
                    Text(groupTitle(version), style = MaterialTheme.typography.titleMedium)
                    CorpusSource(version)
                }
                items(verses, key = { "${version.id}/${it.key.encoded}" }) { verse ->
                    VerseCard(verse, version, state.saved.any { it.version == version && it.verse.key == verse.key }, state.fontSize,
                        onOpen = { model.openDetail(verse, version) }, onSave = { save(verse, version) }, onCopy = { copy(verse, version) },
                        onShare = { shareVerse(context, verse, version) })
                }
            }
        }
    }
}

private fun segmentTitle(segment: PlanSegment): String {
    val book = I18n.bookName(segment.book)
    val whole = segment.firstVerse == 1
    return when {
        segment.firstChapter == segment.lastChapter && whole -> "$book ${segment.firstChapter}"
        segment.firstChapter == segment.lastChapter -> "$book ${segment.firstChapter}:${segment.firstVerse}-${segment.lastVerse}"
        whole -> "$book ${segment.firstChapter}-${segment.lastChapter}"
        else -> "$book ${segment.firstChapter}:${segment.firstVerse}-${segment.lastChapter}:${segment.lastVerse}"
    }
}

/** Plans split by verse always show verse numbers, so a day never looks longer than it is. */
private fun dayTitle(plan: ReadingPlan, day: Int): String = plan.days[day - 1].joinToString(" · ") { segment ->
    val next = plan.days.getOrNull(day)?.first()
    val splits = next != null && next.book == segment.book && next.firstVerse != 1 && next.firstChapter == segment.lastChapter
    if (splits && segment.firstVerse == 1) "${I18n.bookName(segment.book)} ${segment.firstChapter}:1-${segment.lastChapter}:${segment.lastVerse}"
    else segmentTitle(segment)
}

@Composable
internal fun PlansScreen(model: AppViewModel, back: () -> Unit, open: (VerseKey, BibleVersion) -> Unit) {
    val state by model.state.collectAsState()
    val catalog = rememberCatalog(model)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var reset by remember { mutableStateOf(false) }
    val language = I18n.tag(LocalContext.current)
    val plan = catalog?.plans?.firstOrNull { it.id == selected }
    fun start(key: VerseKey) = model.planVersion(key).let { (version, actual) -> open(actual, version) }
    androidx.activity.compose.BackHandler(selected != null) { selected = null }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("plans.list")) {
        item {
            TextButton(onClick = { if (selected != null) selected = null else back() }, modifier = Modifier.testTag("plans.back")) {
                Symbol(R.drawable.sym_arrow_back); Spacer(Modifier.width(8.dp)); Text(tr(if (selected != null) R.string.reading_plans else R.string.devotions_title))
            }
        }
        if (catalog == null) item { CircularProgressIndicator() }
        else if (plan == null) {
            item { Text(tr(R.string.reading_plans), style = MaterialTheme.typography.headlineMedium); Text(tr(R.string.reading_plans_hint), modifier = Modifier.padding(top = 8.dp)) }
            items(catalog.plans, key = { it.id }) { entry ->
                val done = state.planProgress[entry.id].orEmpty()
                OutlinedCard(onClick = { selected = entry.id }, modifier = Modifier.fillMaxWidth().testTag("plan.${entry.id}")) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(entry.title.resolve(language), style = MaterialTheme.typography.titleMedium)
                        Text(tr(R.string.plan_progress, done.size, entry.days.size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (done.isNotEmpty()) LinearProgressIndicator(progress = { done.size.toFloat() / entry.days.size }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        } else {
            val done = state.planProgress[plan.id].orEmpty()
            val next = plan.nextDay(done)
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(plan.title.resolve(language), style = MaterialTheme.typography.headlineSmall)
                        Text(tr(R.string.plan_progress, done.size, plan.days.size))
                        LinearProgressIndicator(progress = { done.size.toFloat() / plan.days.size }, modifier = Modifier.fillMaxWidth(),
                            color = LocalContentColor.current, trackColor = LocalContentColor.current.copy(alpha = 0.3f))
                        if (next == null) Text(tr(R.string.plan_finished)) else {
                            Text(tr(R.string.plan_day, next) + " · " + dayTitle(plan, next), style = MaterialTheme.typography.titleMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { start(plan.days[next - 1].first().start) }, modifier = Modifier.testTag("plan.read")) { Text(tr(R.string.plan_read)) }
                                OutlinedButton(onClick = { model.planDay(plan, next, true) }, colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalContentColor.current), modifier = Modifier.testTag("plan.done")) { Text(tr(R.string.plan_mark_done)) }
                            }
                        }
                    }
                }
            }
            items(plan.days.size, key = { it }) { index ->
                val day = index + 1
                val label = tr(R.string.plan_day, day)
                ListItem(leadingContent = { Checkbox(checked = day in done, onCheckedChange = { model.planDay(plan, day, it) }, modifier = Modifier.semantics { contentDescription = label }) },
                    onClick = { start(plan.days[index].first().start) }, supportingContent = { Text(dayTitle(plan, day)) }, content = { Text(label) })
            }
            if (done.isNotEmpty()) item { TextButton(onClick = { reset = true }) { Text(tr(R.string.plan_reset)) } }
        }
    }
    if (reset && plan != null) AlertDialog(onDismissRequest = { reset = false }, title = { Text(tr(R.string.plan_reset)) }, text = { Text(tr(R.string.plan_reset_hint)) },
        confirmButton = { TextButton(onClick = { model.resetPlan(plan); reset = false }) { Text(tr(R.string.plan_reset)) } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text(tr(R.string.ui_2cd0f3be87)) } })
}
