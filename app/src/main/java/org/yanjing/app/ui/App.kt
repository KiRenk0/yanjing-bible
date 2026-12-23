@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.yanjing.app.ui

import org.yanjing.app.i18n.tr

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import kotlinx.coroutines.launch
import org.yanjing.app.*
import org.yanjing.app.R
import org.yanjing.app.core.*
import org.yanjing.app.data.SavedVerse

private data class Destination(private val titleRes: Int, val icon: Int) { val title: String get() = tr(titleRes) }
private val destinations = listOf(
    Destination(R.string.ui_fd047ccb20, R.drawable.sym_auto_awesome), Destination(R.string.ui_ce9b12499c, R.drawable.sym_menu_book),
    Destination(R.string.ui_60a53514eb, R.drawable.sym_bookmark), Destination(R.string.ui_df3d58c7d8, R.drawable.sym_settings),
    Destination(R.string.devotions_title, R.drawable.sym_devotions)
)

@Composable
fun YanJingApp(state: AppState, model: AppViewModel) {
    var destination by rememberSaveable { mutableIntStateOf(0) }
    var readerReturn by rememberSaveable { mutableStateOf<Int?>(null) }
    var theme by rememberSaveable { mutableStateOf<String?>(null) }
    var versions by remember { mutableStateOf(false) }
    var legal by remember { mutableStateOf<String?>(null) }
    var showLegal by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SavedVerse?>(null) }
    val destinationState = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    val context = LocalContext.current
    val copy: (Verse, BibleVersion) -> Unit = { verse, version ->
        copyVerse(context, verse, version)
        if (Build.VERSION.SDK_INT < 33) scope.launch { snackbars.showSnackbar(tr(R.string.ui_d6cc6b2d14)) }
    }
    val save: (Verse, BibleVersion) -> Unit = { verse, version ->
        val alreadySaved = state.saved.any { it.verse.key == verse.key && it.version == version }
        model.toggleSave(verse, version)
        scope.launch { snackbars.currentSnackbarData?.dismiss(); snackbars.showSnackbar(if (alreadySaved) tr(R.string.ui_7fa7b63b0e) else tr(R.string.ui_95c8e5c111)) }
    }
    LaunchedEffect(state.openDestination) {
        state.openDestination?.let { requested ->
            editing = null; theme = null; versions = false; showLegal = false; readerReturn = null
            model.closeDetail()
            destination = requested
            model.destinationOpened()
        }
    }
    BackHandler(enabled = editing != null || ((destination != 0 || theme != null) && state.detail == null)) {
        if (editing != null) {
            editing = null
            return@BackHandler
        }
        if (destination == 0) { theme = null; return@BackHandler }
        if (destination == 4) destinationState.removeState("devotions")
        destination = if (destination == 1) readerReturn ?: 0 else 0
        readerReturn = null
    }
    fun selectDestination(index: Int) {
        if (destination == 4 && index != 4) destinationState.removeState("devotions")
        if (destination != index) readerReturn = null
        if (index == 0) theme = null
        destination = index
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
            if (wide && editing == null) {
                WideNavigationRail {
                    destinations.forEachIndexed { i, item ->
                        WideNavigationRailItem(railExpanded = false, selected = destination == i, onClick = { selectDestination(i) },
                            icon = { Symbol(item.icon) }, label = { Text(item.title) })
                    }
                }
            }
            Scaffold(modifier = Modifier.weight(1f),
                topBar = {
                    if (editing != null) {
                        TopAppBar(title = { Text(tr(R.string.edit_notes)) }, navigationIcon = {
                            IconButton(onClick = { editing = null }) { Symbol(R.drawable.sym_close, tr(R.string.ui_ab752a7650)) }
                        })
                    } else TopAppBar(title = { Text(when (destination) { 0 -> stringResource(R.string.app_name); 1 -> tr(R.string.ui_c214cf65a4, state.version.scripture.title); 2 -> tr(R.string.ui_9385bfefca); 4 -> tr(R.string.devotions_title); else -> tr(R.string.ui_df3d58c7d8) }) },
                        subtitle = { Text(when (destination) { 0 -> tr(R.string.ui_72f30a9d58); 1 -> tr(R.string.ui_2ebb3b278e); 2 -> tr(R.string.ui_933a71e100); 4 -> tr(R.string.devotions_subtitle); else -> tr(R.string.ui_cf307954e9) }) },
                        actions = {
                            if (destination <= 1) TextButton(onClick = { versions = true },modifier=Modifier.semantics { contentDescription=tr(R.string.ui_ecdf24870a) }) {
                                Text(state.version.title, maxLines = 1, style = MaterialTheme.typography.labelLarge)
                                Spacer(Modifier.width(4.dp)); Symbol(R.drawable.sym_expand_more)
                            }
                        })
                },
                bottomBar = {
                    if (!wide && editing == null) NavigationBar {
                        destinations.forEachIndexed { i, item ->
                            NavigationBarItem(selected = destination == i, onClick = { selectDestination(i) },
                                icon = { Symbol(if (i == 2 && destination == i) R.drawable.sym_bookmark_filled else item.icon) },
                                label = { Text(item.title) })
                        }
                    }
                }, snackbarHost = { SnackbarHost(snackbars) }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                        val item = editing
                        if (item != null) {
                            NoteEditor(item, dismiss = { editing = null }) { note, tags ->
                                if (model.updateNote(item.verse, item.version, note, tags)) {
                                    Toast.makeText(context, tr(R.string.saved_note_added), Toast.LENGTH_SHORT).show()
                                }
                                editing = null
                            }
                        } else when (destination) {
                            0 -> theme?.let { selected -> ThemeScreen(selected, state, model, save, copy) { theme = null } }
                                ?: MatchScreen(state, model, save, copy) { theme = it }
                            1 -> ReaderScreen(state, model)
                            2 -> SavedScreen(state, model, save, copy) { editing = it }
                            4 -> destinationState.SaveableStateProvider("devotions") {
                                DevotionsScreen(state.fontSize, model) { key, version ->
                                    model.openInReader(key, version)
                                    readerReturn = 4
                                    destination = 1
                                }
                            }
                            else -> SettingsScreen(state, model, onVersions = { versions = true }, onLegal = {
                                showLegal = true; scope.launch { legal = model.legalText() }
                            })
                        }
                    }
                }
            }
        }
    }
    if (versions) VersionDialog(state.version, state.counts, { versions = false }) { version ->
        if (destination == 0) model.searchVersion(version) else model.loadVersion(version)
    }
    state.detail?.takeIf { editing == null }?.let { detail ->
        VerseDetailSheet(detail, state, model, save, copy, onEdit = { verse, version ->
            editing = state.saved.firstOrNull { it.version == version && it.verse.key == verse.key } ?: SavedVerse(version, verse)
        }, onRead = { key, version ->
            model.openInReader(key, version)
            readerReturn = if (destination != 1) destination else readerReturn
            destination = 1
            model.closeDetail()
        })
    }
    if (showLegal) AlertDialog(onDismissRequest = { showLegal = false },
        title = { Text(tr(R.string.ui_567a685cee)) },
        text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) { Text(legal ?: tr(R.string.ui_2c7bac0bff), style = MaterialTheme.typography.bodySmall) } },
        confirmButton = { TextButton(onClick = { showLegal = false }) { Text(tr(R.string.ui_c0b3fbff51)) } })
    UpdatePrompt(model.updates)
}
