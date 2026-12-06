package org.yanjing.app.data

import org.yanjing.app.i18n.tr
import org.yanjing.app.R

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.yanjing.app.core.*
import org.yanjing.app.core.semantic.*

class SemanticRepository(context: Context, private val normalizer: TextNormalizer,
    private val encoder: SemanticEncoder = RemoteSemanticEncoder(context)) {
    private val app = context.applicationContext
    private val mutex = Mutex()
    private data class Retrieval(val index: SemanticIndex, val ranker: SemanticRanker)
    private val indexes = mutableMapOf<BibleVersion, Retrieval>()
    private val prefix = "为这个句子生成表示以用于检索相关文章："

    private fun indexAsset(version: BibleVersion) = "semantic/" + when (version.scripture) {
        Scripture.BIBLE -> "verses.i8"
        Scripture.QURAN -> "quran.i8"
        else -> "${version.id}.i8"
    }

    private suspend fun embedding(raw: String): FloatArray {
        currentCoroutineContext().ensureActive()
        return encoder.encode(prefix + normalizer.forSemantic(raw)).also { currentCoroutineContext().ensureActive() }
    }

    private suspend fun nearest(
        repository: BibleRepository, version: BibleVersion, vectors: List<FloatArray>, excluded: Set<VerseKey> = emptySet()
    ): List<SearchHit> {
        val candidates = withContext(Dispatchers.IO) {
            SemanticIndex.scan(app.assets.open(indexAsset(version)), vectors, excluded,
                accepts = { version != BibleVersion.VULGATE || repository.displayKeys(version, it).isNotEmpty() },
                checkpoint = { ensureActive() })
        }
        val keys = candidates.associateWith { repository.displayKeys(version, it.key) }
        val texts = repository.versesAt(version, keys.values.flatten().toSet())
        return candidates.flatMap { candidate ->
            keys.getValue(candidate).mapNotNull { key -> texts[key]?.let {
                SearchHit(it, candidate.cosine.toDouble(), tr(R.string.offline_similarity), setOf(SearchMode.SEMANTIC))
            } }
        }.distinctBy { it.verse.key }.take(5)
    }

    private suspend fun reference(
        raw: String, versions: List<BibleVersion>, repository: BibleRepository
    ): SearchResponse? {
        val input = normalizer.script(raw.trim()).trimStart('《').removePrefix("第")
        if (input.firstOrNull()?.isDigit() == true && !Regex("^\\d+\\s*[a-z]").containsMatchIn(input)) return null
        for (version in versions) {
            val parser = if (version == BibleVersion.VULGATE) BibleVersion.CUVS else version
            val canonical = ReferenceParser.parse(raw, normalizer, parser.scripture, parser)
            val parsed = canonical ?: if (version != parser) ReferenceParser.parse(raw, normalizer, version.scripture, version) else null
            if (parsed == null) continue
            val source = if (canonical == null) version else parser
            val start = parsed.start
            val end = parsed.end
            val chapter = repository.context(source, VerseKey(parsed.book, parsed.chapter, 1))
            val available = chapter.map { it.key }.toSet()
            fun resolves(number: Int): Boolean = VerseMappings.resolve(source, VerseKey(parsed.book, parsed.chapter, number)) in available
            val keys = when {
                start == null -> chapter.map { it.key }
                end == null || start <= 0 || end < start || end > 999 || !resolves(start) || !resolves(end) -> emptyList()
                else -> (start..end).map { VerseKey(parsed.book, parsed.chapter, it) }
            }
            val verses = if (source == version && source == BibleVersion.VULGATE) {
                val lookup = chapter.associateBy { it.key }
                keys.mapNotNull(lookup::get)
            } else repository.canonicalPassage(version, keys)
            val hits = verses.map { SearchHit(it, 100.0, tr(R.string.ui_6034acde0c)) }
            return SearchResponse(hits, hits.size, if (hits.isEmpty()) tr(R.string.ui_55df8c5a87) else null,
                listOf(SearchGroup(version, hits)).filter { it.hits.isNotEmpty() })
        }
        return null
    }

    suspend fun searchAll(raw: String, modes: Set<SearchMode>, repository: BibleRepository): SearchResponse = mutex.withLock {
        if (raw.isBlank() || raw.length > 200) return@withLock SearchResponse(emptyList(), 0)
        val versions = repository.searchVersions()
        reference(raw, versions, repository)?.let { return@withLock it }
        indexes.clear()
        val useSemantic = SearchMode.SEMANTIC in modes
        val vector = if (useSemantic) semanticOrNull { withContext(Dispatchers.Default) { embedding(raw) } } else null
        var unavailable = useSemantic && vector == null
        val semanticHits = mutableMapOf<BibleVersion, List<SearchHit>>()
        if (vector != null) for (version in versions) {
            currentCoroutineContext().ensureActive()
            val hits = semanticOrNull { nearest(repository, version, listOf(vector)) }
            if (hits == null) unavailable = true else semanticHits[version] = hits
        }
        val threshold = maxOf(SemanticIndex.MIN_COSINE.toDouble(),
            (semanticHits.values.flatten().maxOfOrNull { it.score } ?: 1.0) - SemanticIndex.MAX_SCORE_GAP)
        val groups = versions.mapNotNull { version ->
            currentCoroutineContext().ensureActive()
            val meaning = semanticHits[version].orEmpty().filter { it.score >= threshold }
            val lexicalModes = modes - SearchMode.SEMANTIC
            val fallback = useSemantic && version !in semanticHits && lexicalModes.isEmpty()
            val selected = if (fallback) setOf(SearchMode.EXPRESSION) else lexicalModes
            val lexical = if (selected.isEmpty()) emptyList() else repository.textMatches(version, raw, selected, limit = 5)
            val hits = (meaning + lexical).groupBy { it.verse.key }.values.map { matches ->
                matches.first().copy(matchedModes = matches.flatMap { it.matchedModes }.toSet())
            }.take(5)
            if (hits.isEmpty()) null else SearchGroup(version, hits)
        }
        val hits = groups.flatMap { it.hits }
        SearchResponse(hits, hits.size, if (unavailable) tr(R.string.search_offline_fallback) else null, groups)
    }

    suspend fun related(
        version: BibleVersion, key: VerseKey, across: Boolean, repository: BibleRepository
    ): List<SearchGroup>? = mutex.withLock {
        indexes.clear()
        val source = repository.canonicalKeys(version, key).toSet()
        if (source.isEmpty()) return@withLock null
        val vectors = withContext(Dispatchers.IO) {
            SemanticIndex.vectorsFor(app.assets.open(indexAsset(version)), source, checkpoint = { ensureActive() })
        }
        if (vectors.isEmpty()) return@withLock null
        val targets = if (across) repository.searchVersions().filter { indexAsset(it) != indexAsset(version) } else listOf(version)
        val groups = targets.map { target ->
            currentCoroutineContext().ensureActive()
            SearchGroup(target, nearest(repository, target, vectors, if (across) emptySet() else source).filter { it.verse.key != key })
        }
        val cutoff = maxOf(SemanticIndex.MIN_COSINE.toDouble(),
            (groups.flatMap { it.hits }.maxOfOrNull { it.score } ?: 1.0) - SemanticIndex.MAX_SCORE_GAP)
        groups.map { SearchGroup(it.version, it.hits.filter { hit -> hit.score >= cutoff }) }.filter { it.hits.isNotEmpty() }
    }

    private suspend fun <T> semanticOrNull(block: suspend () -> T): T? = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: LinkageError) { null }
    catch (_: Exception) { null }

    suspend fun search(raw: String, engine: SearchEngine, testament: Testament, limit: Int): SearchResponse = mutex.withLock {
        val canonicalVersion = when(engine.version.scripture) { Scripture.BIBLE -> BibleVersion.CUVS; Scripture.QURAN -> BibleVersion.QURAN_ZH; else -> engine.version }
        val retrieval = indexes[canonicalVersion] ?: withContext(Dispatchers.IO) {
            val asset = indexAsset(canonicalVersion)
            val verses = if (engine.version == canonicalVersion) engine.verses else BibleRepository(app).load(canonicalVersion).verses
            val groups = app.assets.open("semantic/concepts.txt").bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('|') }.toList()
            }
            Retrieval(SemanticIndex(app.assets.open(asset)), SemanticRanker(verses, normalizer, groups, ExpressionLexicon.forVersion(canonicalVersion)))
                .also {
                    // Keep one corpus's lexical postings resident on memory-constrained phones.
                    indexes.clear()
                    indexes[canonicalVersion] = it
                }
        }
        withContext(Dispatchers.Default) {
            ensureActive()
            val vector = embedding(raw)
            ensureActive()
            val job = currentCoroutineContext().job
            val seeds = retrieval.ranker.seeds(raw, checkpoint = { job.ensureActive() })
            val candidates = retrieval.index.nearest(vector, maxOf(120,limit),
                accepts = { testament.accepts(it.book) && engine.verse(it) != null }, checkpoint = { job.ensureActive() }, include = seeds)
            val ranked = retrieval.ranker.rank(raw,candidates,limit)
            val hits = ranked.flatMap { candidate ->
                engine.versesForSemanticKey(candidate.key).map { SearchHit(it, candidate.score, tr(R.string.ui_ac804358b8), setOf(SearchMode.SEMANTIC)) }
            }.distinctBy { it.verse.key }.take(limit)
            SearchResponse(hits, hits.size, if (hits.isEmpty()) tr(R.string.ui_0a42d9f03d) else null)
        }
    }
    fun close() {
        // Cleanup waits off the main thread for an in-flight native inference to finish.
        val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        cleanup.launch { try { mutex.withLock { encoder.close(); indexes.clear() } } finally { cleanup.cancel() } }
    }
}
