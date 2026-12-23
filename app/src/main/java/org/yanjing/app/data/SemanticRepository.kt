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
    private val encoder: SemanticEncoder = RemoteSemanticEncoder(context), private val english: EnglishPack? = null) {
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

    /** The Chinese text that a translation's shared index was built from. */
    private fun canonicalVersion(version: BibleVersion) = when (version.scripture) {
        Scripture.BIBLE -> BibleVersion.CUVS
        Scripture.QURAN -> BibleVersion.QURAN_ZH
        else -> version
    }

    private val conceptGroups by lazy {
        app.assets.open("semantic/concepts.txt").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('|') }.toList()
        }
    }
    private val concepts by lazy { SemanticConcepts(conceptGroups, normalizer) }

    private suspend fun embedding(raw: String): FloatArray {
        currentCoroutineContext().ensureActive()
        return encoder.encode(prefix + normalizer.forSemantic(raw)).also { currentCoroutineContext().ensureActive() }
    }

    /** English questions use the English pack when it is installed. A Vulgate reader may well be typing Latin. */
    private fun usesEnglish(raw: String, version: BibleVersion) = version.scripture == Scripture.BIBLE &&
        version != BibleVersion.VULGATE && english?.installed() == true && EnglishPack.accepts(raw)

    private suspend fun englishCandidates(raw: String, limit: Int, accepts: (VerseKey) -> Boolean): List<SemanticCandidate> {
        val pack = requireNotNull(english)
        val vector = encoder.encodeEnglish(pack.queryPrefix + raw.trim())
        val found = withContext(Dispatchers.IO) {
            SemanticIndex.scan(pack.openIndex(), listOf(vector), limit = limit, minimum = EnglishPack.MIN_COSINE,
                accepts = accepts, checkpoint = { ensureActive() })
        }
        val floor = (found.firstOrNull()?.cosine ?: return emptyList()) - EnglishPack.MAX_GAP
        return found.filter { it.cosine >= floor }
    }

    private fun displayable(repository: BibleRepository, version: BibleVersion, key: VerseKey) =
        version != BibleVersion.VULGATE || repository.displayKeys(version, key).isNotEmpty()

    private suspend fun nearest(
        repository: BibleRepository, version: BibleVersion, vectors: List<FloatArray>, excluded: Set<VerseKey> = emptySet()
    ): List<SearchHit> {
        val candidates = withContext(Dispatchers.IO) {
            SemanticIndex.scan(app.assets.open(indexAsset(version)), vectors, excluded,
                accepts = { displayable(repository, version, it) }, checkpoint = { ensureActive() })
        }
        return hits(repository, version, candidates.map { it.key to it.cosine.toDouble() })
    }

    /** The same second-stage ranking as single-text search, read from disk one corpus at a time. */
    private suspend fun ranked(repository: BibleRepository, version: BibleVersion, raw: String, vector: FloatArray): List<SearchHit> {
        val canonical = canonicalVersion(version)
        val evidence = StreamedEvidence(raw, concepts, ExpressionLexicon.forVersion(canonical))
            .also { stream -> repository.forEachVerse(canonical, stream::add) }.finish()
        val candidates = withContext(Dispatchers.IO) {
            SemanticIndex.scan(app.assets.open(indexAsset(version)), listOf(vector), accepts = { displayable(repository, version, it) },
                limit = CANDIDATES, minimum = SemanticScore.MIN_COSINE, include = evidence.seeds, checkpoint = { ensureActive() })
        }
        return hits(repository, version, SemanticScore.rank(candidates) { evidence[it] }.take(5).map { it.key to it.score })
    }

    private suspend fun hits(repository: BibleRepository, version: BibleVersion, scored: List<Pair<VerseKey, Double>>): List<SearchHit> {
        val keys = scored.map { (key, score) -> repository.displayKeys(version, key) to score }
        val texts = repository.versesAt(version, keys.flatMap { it.first }.toSet())
        return keys.flatMap { (display, score) ->
            display.mapNotNull { key -> texts[key]?.let { SearchHit(it, score, tr(R.string.offline_similarity), setOf(SearchMode.SEMANTIC)) } }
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
        val englishVersion = versions.firstOrNull { useSemantic && usesEnglish(raw, it) }
        val englishHits = englishVersion?.let { version ->
            semanticOrNull { hits(repository, version, englishCandidates(raw, 5) { true }.map { it.key to it.cosine.toDouble() }) }
        }
        // The Chinese model cannot judge an English question, so the other texts are searched by their words only.
        val vector = if (useSemantic && englishVersion == null) semanticOrNull { withContext(Dispatchers.Default) { embedding(raw) } } else null
        var unavailable = useSemantic && vector == null && englishHits == null
        val semanticHits = mutableMapOf<BibleVersion, List<SearchHit>>()
        if (vector != null) for (version in versions) {
            currentCoroutineContext().ensureActive()
            val hits = semanticOrNull { ranked(repository, version, raw, vector) }
            if (hits == null) unavailable = true else semanticHits[version] = hits
        }
        if (englishVersion != null && englishHits != null) for (version in versions) semanticHits[version] = if (version == englishVersion) englishHits else emptyList()
        val threshold = if (englishHits != null) 0.0 else SemanticScore.cutoff(semanticHits.values.flatten().maxOfOrNull { it.score } ?: 1.0)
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
        if (usesEnglish(raw, engine.version)) {
            val found = englishCandidates(raw, limit) { testament.accepts(it.book) && engine.verse(it) != null }
            val hits = found.flatMap { candidate ->
                engine.versesForSemanticKey(candidate.key).map { SearchHit(it, candidate.cosine.toDouble(), tr(R.string.ui_ac804358b8), setOf(SearchMode.SEMANTIC)) }
            }.distinctBy { it.verse.key }
            return@withLock SearchResponse(hits, hits.size, if (hits.isEmpty()) tr(R.string.ui_0a42d9f03d) else null)
        }
        val canonicalVersion = canonicalVersion(engine.version)
        val retrieval = indexes[canonicalVersion] ?: withContext(Dispatchers.IO) {
            val asset = indexAsset(canonicalVersion)
            val verses = if (engine.version == canonicalVersion) engine.verses else BibleRepository(app).load(canonicalVersion).verses
            Retrieval(SemanticIndex(app.assets.open(asset)), SemanticRanker(verses, normalizer, conceptGroups, ExpressionLexicon.forVersion(canonicalVersion)))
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
            val candidates = retrieval.index.nearest(vector, maxOf(CANDIDATES, limit),
                accepts = { testament.accepts(it.book) && engine.verse(it) != null }, checkpoint = { job.ensureActive() }, include = seeds)
            val ranked = retrieval.ranker.rank(raw,candidates,limit)
            val hits = ranked.flatMap { candidate ->
                engine.versesForSemanticKey(candidate.key).map { SearchHit(it, candidate.score, tr(R.string.ui_ac804358b8), setOf(SearchMode.SEMANTIC)) }
            }.distinctBy { it.verse.key }.take(limit)
            SearchResponse(hits, hits.size, if (hits.isEmpty()) tr(R.string.ui_0a42d9f03d) else null)
        }
    }

    private companion object { const val CANDIDATES = 120 }

    fun close() {
        // Cleanup waits off the main thread for an in-flight native inference to finish.
        val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        cleanup.launch { try { mutex.withLock { encoder.close(); indexes.clear() } } finally { cleanup.cancel() } }
    }
}
