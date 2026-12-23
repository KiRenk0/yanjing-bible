package org.yanjing.app

import org.yanjing.app.i18n.tr
import org.yanjing.app.R

import android.app.Application
import java.io.InputStream
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.yanjing.app.core.*
import org.yanjing.app.data.*
import org.yanjing.app.ui.SpeechController
import org.yanjing.app.update.UpdateManager

enum class Appearance(private val titleRes: Int) { SYSTEM(R.string.ui_217cfe7db1), LIGHT(R.string.ui_aa0819dfc4), DARK(R.string.ui_a6b75d0680); val title: String get() = tr(titleRes) }
data class DetailState(val key: VerseKey, val version: BibleVersion, val comparisons: Map<BibleVersion, Verse?> = emptyMap(), val context: List<Verse> = emptyList(), val loading: Boolean = true, val error: String? = null)
data class AppState(
    val version: BibleVersion = BibleVersion.CUVS,
    val query: String = "", val modes: Set<SearchMode> = setOf(SearchMode.SEMANTIC, SearchMode.EXPRESSION),
    val testament: Testament = Testament.ALL,
    val allTexts: Boolean = false,
    val response: SearchResponse = SearchResponse(emptyList(), 0),
    val loading: Boolean = true, val searching: Boolean = false, val error: String? = null,
    val saved: List<SavedVerse> = emptyList(), val savedReady: Boolean = false, val history: List<String> = emptyList(),
    val readerBook: Int = 43, val readerChapter: Int = 1, val chapterCount: Int = 21,
    val chapter: List<Verse> = emptyList(), val detail: DetailState? = null,
    val readerHighlight: Int? = null, val readerJump: Int = 0,
    val parallelVersion: BibleVersion? = null, val parallel: Map<VerseKey, List<Verse>>? = null,
    val appearance: Appearance = Appearance.SYSTEM, val dynamicColor: Boolean = true,
    val fontSize: Float = 18f, val counts: Map<String, Int> = emptyMap(),
    val previousChapter: ChapterRef? = null, val nextChapter: ChapterRef? = null,
    val highlights: Map<String, HighlightColor> = emptyMap(),
    val daily: Pair<BibleVersion, Verse>? = null, val dailyScope: DailyScope = DailyScope.ALL,
    val planProgress: Map<String, Set<Int>> = emptyMap(),
    /** A request from outside the app; the screen opens it once and clears it. */
    val openDestination: Int? = null
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = BibleRepository(application)
    private val reading = ReadingRepository(application)
    val speech = SpeechController(application)
    val englishPack = EnglishPack(application)
    private var englishJob: Job? = null
    private val semanticDelegate = lazy { SemanticRepository(application, repository.normalizer, english = englishPack) }
    private val semantic by semanticDelegate
    val updates = UpdateManager(application)
    private val mutable = MutableStateFlow(AppState())
    val state = mutable.asStateFlow()
    private var engine: SearchEngine? = null
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var parallelJob: Job? = null
    private var chapters = ChapterOrder(emptyList())
    private var position: VerseKey? = null
    private var handledJump = -1

    init {
        val version = BibleVersion.entries.firstOrNull { it.id == repository.setting("version", "cuvs") } ?: BibleVersion.CUVS
        val appearance = Appearance.entries.firstOrNull { it.name == repository.setting("appearance", "SYSTEM") } ?: Appearance.SYSTEM
        mutable.update { it.copy(version = version, appearance = appearance,
            modes = repository.setting("searchModes", "SEMANTIC,EXPRESSION").split(',').mapNotNull { value -> SearchMode.entries.firstOrNull { it.name == value } }.toSet().ifEmpty { setOf(SearchMode.SEMANTIC, SearchMode.EXPRESSION) },
            dynamicColor = repository.setting("dynamic", "true").toBoolean(),
            fontSize = repository.setting("font", "18").toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(16f, 28f) ?: 18f,
            readerBook = repository.setting("readerBook", "43").toIntOrNull()?.takeIf(version::acceptsBook) ?: version.defaultBook,
            readerChapter = repository.setting("readerChapter", "1").toIntOrNull()?.coerceAtLeast(1) ?: 1) }
        loadVersion(version)
        viewModelScope.launch {
            val (highlights, progress) = withContext(Dispatchers.IO) { reading.highlights() to reading.progress() }
            mutable.update { it.copy(highlights = highlights + it.highlights, planProgress = progress + it.planProgress, dailyScope = reading.dailyScope) }
            refreshDaily()
        }
    }

    fun loadVersion(version: BibleVersion) = loadVersion(version, null)

    private fun loadVersion(version: BibleVersion, target: VerseKey?) {
        searchJob?.cancel(); loadJob?.cancel(); closeDetail(); engine = null
        parallelJob?.cancel()
        val previous = mutable.value
        val changingScripture = previous.version.corpusId != version.corpusId
        val changingSearchScope = previous.version.scripture != version.scripture || (version.isClassical && previous.version != version)
        if (changingScripture) {
            repository.setting("readerBook-${previous.version.corpusId}", previous.readerBook.toString(), true)
            repository.setting("readerChapter-${previous.version.corpusId}", previous.readerChapter.toString(), true)
        }
        val book = if (changingScripture) repository.setting("readerBook-${version.corpusId}", version.defaultBook.toString()).toIntOrNull()?.takeIf(version::acceptsBook) ?: version.defaultBook
            else previous.readerBook.takeIf(version::acceptsBook) ?: version.defaultBook
        val chapter = if (changingScripture) repository.setting("readerChapter-${version.corpusId}", "1").toIntOrNull()?.coerceAtLeast(1) ?: 1 else previous.readerChapter
        mutable.update { it.copy(version = version, readerBook = target?.book ?: book, readerChapter = target?.chapter ?: chapter, testament = if (changingSearchScope) Testament.ALL else it.testament,
            readerHighlight = target?.verse, readerJump = it.readerJump + 1, parallelVersion = preferredParallel(version), parallel = null,
            loading = true, searching = false, error = null, response = SearchResponse(emptyList(),0), chapter = emptyList()) }
        position = VerseKey.decode(repository.setting("readerVerse-${version.corpusId}", "")).takeIf { target == null }
        repository.setting("version", version.id, true)
        repository.setting("version-${version.scripture.name}", version.id, true)
        loadJob = viewModelScope.launch {
            try {
                if (!mutable.value.savedReady) {
                    val saved = withContext(Dispatchers.IO) { repository.saved() }
                    mutable.update { if (it.savedReady) it else it.copy(saved = saved, savedReady = true) }
                }
                val loaded = repository.load(version)
                val counts = withContext(Dispatchers.IO) { repository.counts() }
                ensureActive()
                engine = loaded
                chapters = ChapterOrder(loaded.verses.groupBy { it.key.book }.toSortedMap().map { (book, verses) -> book to verses.maxOf { it.key.chapter } })
                val s = mutable.value
                val count = loaded.chapters(s.readerBook)
                val chapter = s.readerChapter.coerceIn(1, count.coerceAtLeast(1))
                mutable.update { it.copy(loading = false, history = repository.history(), counts = counts,
                    chapterCount = count, readerChapter = chapter, chapter = loaded.chapter(s.readerBook, chapter),
                    previousChapter = chapters.previous(s.readerBook, chapter), nextChapter = chapters.next(s.readerBook, chapter)) }
                repository.setting("readerBook", s.readerBook.toString(), true)
                repository.setting("readerChapter", chapter.toString(), true)
                refreshParallel()
                searchNow(false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(loading = false, error = tr(R.string.ui_b8aa78a241)) } }
        }
    }
    fun query(value: String) {
        mutable.update { it.copy(query = value.take(200)) }
        searchNow(true)
    }
    fun scripture(value: Scripture) {
        if (value == mutable.value.version.scripture) { allTexts(false); return }
        val fallback = when (value) { Scripture.BIBLE -> BibleVersion.CUVS; Scripture.QURAN -> BibleVersion.QURAN_ZH; Scripture.ANALECTS -> BibleVersion.ANALECTS; Scripture.BUDDHISM -> BibleVersion.HEART_SUTRA; Scripture.TAOISM -> BibleVersion.TAO_TE_CHING }
        val remembered = repository.setting("version-${value.name}", fallback.id)
        searchVersion(BibleVersion.entries.firstOrNull { it.id == remembered && it.scripture == value } ?: fallback)
    }
    fun searchVersion(value: BibleVersion) {
        mutable.update { it.copy(allTexts = false) }
        loadVersion(value)
    }
    fun allTexts(value: Boolean) {
        if (value == mutable.value.allTexts) return
        mutable.update { it.copy(allTexts = value, response = SearchResponse(emptyList(), 0)) }
        searchNow(false)
    }
    fun modes(value: Set<SearchMode>) {
        if (value.isEmpty()) return
        repository.setting("searchModes", value.sortedBy { it.ordinal }.joinToString(",") { it.name }, true)
        mutable.update { it.copy(modes = value.toSet()) }; searchNow(false)
    }
    fun testament(value: Testament) { mutable.update { it.copy(testament = value) }; searchNow(false) }
    fun submit() {
        val q = mutable.value.query.trim()
        if (q.isNotBlank()) {
            val history = (listOf(q) + mutable.value.history).distinct().take(12)
            repository.setHistory(history)
            mutable.update { it.copy(history = history) }
        }
        searchNow(false)
    }
    private fun searchNow(debounce: Boolean) {
        searchJob?.cancel()
        val currentEngine = engine ?: return
        val snapshot = mutable.value
        if (snapshot.query.isBlank()) {
            mutable.update { it.copy(response = SearchResponse(emptyList(),0), searching = false) }
            return
        }
        mutable.update { it.copy(searching = true) }
        searchJob = viewModelScope.launch {
            try {
                if (debounce) delay(240)
                val response = withContext(Dispatchers.Default) {
                    if (snapshot.allTexts) semantic.searchAll(snapshot.query, snapshot.modes, repository)
                    else HybridSearch(repository.normalizer, semantic::search).search(snapshot.query, snapshot.modes, currentEngine, snapshot.testament)
                }
                ensureActive()
                mutable.update { it.copy(response = response, searching = false) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(searching = false, response = SearchResponse(emptyList(),0,tr(R.string.ui_c9b2eeafab))) } }
        }
    }
    fun clearHistory() { repository.setHistory(emptyList()); mutable.update { it.copy(history = emptyList()) } }
    fun toggleSave(verse: Verse, version: BibleVersion = mutable.value.version) {
        val item = SavedVerse(version, verse, savedAt = System.currentTimeMillis())
        val current = savedBeforeWrite()
        val saved = if (current.any { it.id == item.id }) current.filterNot { it.id == item.id }
        else listOf(item) + current
        persistSaved(saved)
    }
    private fun savedBeforeWrite(): List<SavedVerse> =
        if (mutable.value.savedReady) mutable.value.saved else repository.saved()

    private fun persistSaved(saved: List<SavedVerse>) {
        repository.save(saved)
        mutable.update { it.copy(saved = saved, savedReady = true) }
    }
    fun updateNote(verse: Verse, version: BibleVersion, note: String, tags: List<String>): Boolean {
        val now = System.currentTimeMillis()
        val items = savedBeforeWrite()
        val id = "${version.id}/${verse.key.encoded}"
        val existing = items.firstOrNull { it.id == id }
        val clippedNote = SavedBackup.note(note)
        val updatedAt = maxOf(now, existing?.updatedAt ?: now)
        val noteUpdatedAt = existing?.takeIf { it.note == clippedNote }?.effectiveNoteUpdatedAt ?: updatedAt
        val item = (existing ?: SavedVerse(version, verse, savedAt = now))
            .copy(note = clippedNote, tags = SavedBackup.tags(tags), updatedAt = updatedAt,
                noteUpdatedAt = noteUpdatedAt.takeIf { it != updatedAt })
        persistSaved(if (existing == null) listOf(item) + items else items.map { if (it.id == id) item else it })
        return existing == null
    }
    fun saveRange(verses: List<Verse>, version: BibleVersion) {
        val existing = savedBeforeWrite()
        val ids = existing.map { it.id }.toSet()
        val now = System.currentTimeMillis()
        persistSaved(verses.map { SavedVerse(version, it, savedAt = now) }.filter { it.id !in ids } + existing)
    }
    fun filteredSaved(scripture: Scripture?, tag: String?, query: String): List<SavedVerse> =
        SavedBackup.filter(mutable.value.saved, scripture, tag, query, repository.normalizer)

    suspend fun previewBackup(input: InputStream): BackupPreview = withContext(Dispatchers.IO) {
        repository.validateBackup(SavedBackup.decode(input, repository.normalizer))
    }
    fun mergeBackup(backup: BackupPreview) {
        persistSaved(SavedBackup.merge(savedBeforeWrite(), backup))
        // A colour already chosen on this device wins over the backup.
        val highlights = backup.highlights + mutable.value.highlights
        reading.setHighlights(highlights)
        mutable.update { it.copy(highlights = highlights) }
    }

    fun openInReader(key: VerseKey, version: BibleVersion) {
        if (mutable.value.version != version || engine == null) loadVersion(version, key)
        else read(key.book, key.chapter, key.verse)
    }

    fun read(book: Int, chapter: Int) = read(book, chapter, null)

    fun read(book: Int, chapter: Int, highlightVerse: Int?) {
        if (!mutable.value.version.acceptsBook(book)) return
        val currentEngine = engine
        if (currentEngine == null) {
            mutable.update { it.copy(readerBook = book, readerChapter = chapter.coerceAtLeast(1), readerHighlight = highlightVerse, readerJump = it.readerJump + 1) }
            repository.setting("readerBook", book.toString(), true)
            repository.setting("readerChapter", chapter.coerceAtLeast(1).toString(), true)
            return
        }
        val count = currentEngine.chapters(book)
        val selectedChapter = chapter.coerceIn(1, count.coerceAtLeast(1))
        readerPosition(null)
        speech.stop()
        mutable.update { it.copy(readerBook = book, readerChapter = selectedChapter, chapterCount = count, chapter = currentEngine.chapter(book, selectedChapter),
            readerHighlight = highlightVerse, readerJump = it.readerJump + 1, parallel = null,
            previousChapter = chapters.previous(book, selectedChapter), nextChapter = chapters.next(book, selectedChapter)) }
        repository.setting("readerBook", book.toString(), true)
        repository.setting("readerChapter", selectedChapter.toString(), true)
        refreshParallel()
    }
    fun clearHighlight() { mutable.update { it.copy(readerHighlight = null) } }

    /** Where the reader should open: a requested verse once, otherwise the last visible verse of this chapter. */
    fun readerStart(): Pair<Int?, Boolean> {
        val current = mutable.value
        if (current.readerHighlight != null && handledJump != current.readerJump) {
            handledJump = current.readerJump
            return current.readerHighlight to true
        }
        return position?.takeIf { it.book == current.readerBook && it.chapter == current.readerChapter }?.verse to false
    }
    fun readerPosition(verse: Int?) {
        val current = mutable.value
        position = verse?.let { VerseKey(current.readerBook, current.readerChapter, it) }
        repository.setting("readerVerse-${current.version.corpusId}", position?.encoded.orEmpty(), true)
    }

    fun highlight(verses: List<Verse>, version: BibleVersion, color: HighlightColor?) {
        val ids = verses.map { "${version.id}/${it.key.encoded}" }
        val next = if (color == null) mutable.value.highlights - ids.toSet() else mutable.value.highlights + ids.associateWith { color }
        reading.setHighlights(next)
        mutable.update { it.copy(highlights = next) }
    }

    fun refreshDaily() {
        viewModelScope.launch {
            val daily = try { withContext(Dispatchers.IO) { reading.daily(repository) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            mutable.update { it.copy(daily = daily) }
        }
    }
    fun dailyScope(value: DailyScope) {
        reading.dailyScope = value
        mutable.update { it.copy(dailyScope = value) }
        refreshDaily()
    }
    suspend fun readingCatalog(): ReadingCatalog = withContext(Dispatchers.IO) { reading.catalog }
    suspend fun passages(keys: List<VerseKey>): List<Pair<BibleVersion, List<Verse>>> = repository.passages(keys)
    fun planDay(plan: ReadingPlan, day: Int, done: Boolean) {
        val days = mutable.value.planProgress[plan.id].orEmpty().let { if (done) it + day else it - day }
        reading.setProgress(plan.id, days)
        mutable.update { it.copy(planProgress = it.planProgress + (plan.id to days)) }
    }
    fun resetPlan(plan: ReadingPlan) {
        reading.setProgress(plan.id, emptySet())
        mutable.update { it.copy(planProgress = it.planProgress + (plan.id to emptySet())) }
    }
    /** A plan names canonical verses; the reader may prefer a translation that numbers them differently. */
    fun planVersion(key: VerseKey): Pair<BibleVersion, VerseKey> {
        val version = repository.versionFor(key)
        return version to (repository.displayKeys(version, key).firstOrNull() ?: key)
    }

    /** Text chosen in another app: search every text for it and keep only what the search box accepts. */
    fun lookUp(text: String) {
        val query = text.replace(Regex("\\s+"), " ").trim().take(200)
        if (query.isEmpty()) return
        mutable.update { it.copy(query = query, allTexts = true, response = SearchResponse(emptyList(), 0), openDestination = 0) }
        submit()
    }
    fun openLink(versionId: String, encoded: String) {
        val version = BibleVersion.entries.firstOrNull { it.id == versionId } ?: return
        val key = VerseKey.decode(encoded)?.takeIf { version.acceptsBook(it.book) } ?: return
        openInReader(key, version)
        mutable.update { it.copy(openDestination = 1) }
    }
    fun installEnglish() {
        if (englishJob?.isActive == true) return
        englishJob = viewModelScope.launch { englishPack.install(updates.state.value.route); if (englishPack.installed()) searchNow(false) }
    }
    fun cancelEnglish() { englishJob?.cancel() }
    fun removeEnglish() { viewModelScope.launch { englishPack.remove(); searchNow(false) } }
    fun destinationOpened() { mutable.update { it.copy(openDestination = null) } }

    private fun preferredParallel(source: BibleVersion): BibleVersion? =
        source.peers.firstOrNull { it != source && it.id == repository.setting("parallel-${source.scripture.name}", "") }

    fun parallelVersion(target: BibleVersion?) {
        val source = mutable.value.version
        if (target != null && (target !in source.peers || target == source)) return
        repository.setting("parallel-${source.scripture.name}", target?.id.orEmpty(), true)
        mutable.update { it.copy(parallelVersion = target, parallel = null) }
        refreshParallel()
    }

    private fun refreshParallel() {
        parallelJob?.cancel()
        val snapshot = mutable.value
        val target = snapshot.parallelVersion ?: return
        if (snapshot.chapter.isEmpty()) return
        parallelJob = viewModelScope.launch {
            try {
                val aligned = repository.parallelVerses(snapshot.version, target, snapshot.chapter.map { it.key })
                ensureActive()
                mutable.update { it.copy(parallel = aligned) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(parallel = emptyMap()) } }
        }
    }

    suspend fun related(detail: DetailState, across: Boolean): List<SearchGroup>? =
        semantic.related(detail.version, detail.key, across, repository)

    suspend fun devotionPassage(passage: RosaryPassage): Pair<BibleVersion, List<Verse>> {
        val version = repository.preferredVersion(Scripture.BIBLE, BibleVersion.CUVS)
        return version to repository.canonicalPassage(version, passage.keys)
    }
    fun openDetail(verse: Verse, version: BibleVersion = mutable.value.version) {
        detailJob?.cancel()
        mutable.update { it.copy(detail = DetailState(verse.key, version)) }
        detailJob = viewModelScope.launch {
            try {
                val comparisons = repository.comparisons(verse.key)
                val context = repository.context(version, verse.key)
                ensureActive()
                mutable.update { it.copy(detail = DetailState(verse.key, version, comparisons, context, false)) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(detail = it.detail?.copy(loading = false, error = tr(R.string.ui_cb3a0faf06))) } }
        }
    }
    fun closeDetail() { detailJob?.cancel(); mutable.update { it.copy(detail = null) } }
    fun appearance(value: Appearance) { repository.setting("appearance", value.name, true); mutable.update { it.copy(appearance = value) } }
    fun dynamicColor(value: Boolean) { repository.setting("dynamic", value.toString(), true); mutable.update { it.copy(dynamicColor = value) } }
    fun fontSize(value: Float) {
        if (!value.isFinite()) return
        val bounded = value.coerceIn(16f,28f)
        repository.setting("font", bounded.toString(), true); mutable.update { it.copy(fontSize = bounded) }
    }
    suspend fun legalText(): String = withContext(Dispatchers.IO) { repository.notices() + "\n\n" + repository.licenses() }
    override fun onCleared() {
        if (semanticDelegate.isInitialized()) semantic.close()
        updates.close()
        speech.close()
        super.onCleared()
    }
}
