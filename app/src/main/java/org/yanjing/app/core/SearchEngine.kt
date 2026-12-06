package org.yanjing.app.core

import org.yanjing.app.i18n.tr
import org.yanjing.app.R

import kotlin.math.ln
import kotlin.math.min

/** Offline character n-gram retrieval, with explicit, reviewable expression expansions. */
class SearchEngine(val verses: List<Verse>, private val normalizer: TextNormalizer, val version: BibleVersion = BibleVersion.CUVS, checkpoint: () -> Unit = {}) {
    private val byKey = verses.associateBy { it.key }
    private val canonical = verses.flatMap { verse -> verse.canonicalKeys.map { it to verse } }.groupBy({ it.first },{ it.second })
    private val retrievalText = verses.associate { checkpoint(); it.key to (it.normalized + normalizer.normalize(it.searchGloss)) }
    private val charFrequency: Map<Char, Int> = buildMap {
        retrievalText.values.forEach { text -> checkpoint(); text.toSet().forEach { put(it, (get(it) ?: 0) + 1) } }
    }
    fun verse(key: VerseKey): Verse? = byKey[key] ?: byKey[VerseMappings.resolve(version, key)] ?: canonical[key]?.firstOrNull()
    fun versesForSemanticKey(key: VerseKey): List<Verse> = canonical[key] ?: listOfNotNull(verse(key))
    fun chapter(book: Int, chapter: Int): List<Verse> = verses.filter { it.key.book == book && it.key.chapter == chapter }
    fun chapters(book: Int): Int = verses.asSequence().filter { it.key.book == book }.maxOfOrNull { it.key.chapter } ?: 0

    fun search(raw: String, mode: SearchMode = SearchMode.EXPRESSION, testament: Testament = Testament.ALL, limit: Int = 60, checkpoint: () -> Unit = {}): SearchResponse {
        if (raw.isBlank()) return SearchResponse(emptyList(), 0)
        if (raw.length > 200) return SearchResponse(emptyList(), 0, tr(R.string.ui_7bc94376a0))
        ReferenceParser.parse(raw, normalizer, version.scripture, version)?.let { reference ->
            val chapter = chapter(reference.book, reference.chapter)
            if (chapter.isEmpty() || reference.chapter <= 0 ||
                (reference.start != null && (reference.start <= 0 || reference.end!! < reference.start ||
                    verse(VerseKey(reference.book, reference.chapter, reference.start)) == null || verse(VerseKey(reference.book, reference.chapter, reference.end)) == null))) {
                return SearchResponse(emptyList(), 0, tr(R.string.ui_55df8c5a87))
            }
            val selected = if (reference.start == null) chapter else (reference.start..reference.end!!)
                .mapNotNull { verse(VerseKey(reference.book, reference.chapter, it)) }.distinctBy { it.key }
            val merged = reference.start != null && (reference.start..reference.end!!).any {
                val key = VerseKey(reference.book, reference.chapter, it)
                VerseMappings.resolve(version, key) != key
            }
            val result = selected.filter { testament.accepts(it.key.book) }
                .map { SearchHit(it, 100.0, if (merged) tr(R.string.ui_bc826a751a) else tr(R.string.ui_6034acde0c)) }
            return SearchResponse(result.take(limit), result.size)
        }
        val query = lexicalTerm(raw, normalizer, version)
        if (query.isEmpty()) return SearchResponse(emptyList(), 0, tr(R.string.ui_36231598c1))
        if (mode == SearchMode.SEMANTIC) return SearchResponse(emptyList(), 0, tr(R.string.ui_c28607abce))
        if (mode == SearchMode.KEYWORD) {
            val result = verses.asSequence().onEach { checkpoint() }.filter { testament.accepts(it.key.book) && it.normalized.contains(query) }
                .map(::keywordHit).toList()
            return SearchResponse(result.take(limit), result.size)
        }
        val expression = ExpressionQuery(query, normalizer, version) { key -> versesForSemanticKey(key).map { it.key } }
        val score = expression.scorer(verses.size) { charFrequency[it] ?: 0 }
        val results = verses.asSequence().onEach { checkpoint() }.filter { testament.accepts(it.key.book) }
            .mapNotNull { score(it, retrievalText.getValue(it.key)) }.sortedWith(expressionOrder).toList()
        return SearchResponse(results.take(limit), results.size)
    }
}

private val stopCharacters = "的了是我你他她它们在有和与及就也都这那吗呢吧啊呀不着把被个地得为以而其之乎者也".toSet()
private val expressionOrder = compareByDescending<SearchHit> { it.score }
    .thenBy { it.verse.key.book }.thenBy { it.verse.key.chapter }.thenBy { it.verse.key.verse }

private fun lexicalTerm(raw: String, normalizer: TextNormalizer, version: BibleVersion) = when {
    version.isRtl -> normalizer.normalizeArabic(raw)
    version == BibleVersion.VULGATE -> normalizer.normalizeLatin(raw)
    else -> normalizer.normalize(raw)
}

private fun keywordHit(verse: Verse) = SearchHit(verse, 100.0, tr(R.string.ui_e51850cd4b))

private class ExpressionQuery(
    private val query: String, normalizer: TextNormalizer, version: BibleVersion, resolve: (VerseKey) -> List<VerseKey>
) {
    val chars = query.toSet().filter { it !in stopCharacters }.ifEmpty { query.toSet().toList() }
    private val grams = query.windowed(2).distinct()
    private val expanded = buildMap {
        ExpressionLexicon.forVersion(version).forEach { group ->
            val match = group.phrases.maxOf { phrase ->
                val p = normalizer.normalize(phrase)
                when {
                    query == p -> 130.0
                    query.contains(p) && p.length >= 2 -> 100.0 + min(p.length, 12)
                    p.contains(query) && query.length >= 3 -> 65.0
                    else -> 0.0
                }
            }
            if (match > 0) group.references.forEachIndexed { i, requested ->
                resolve(requested).forEach { actual ->
                    put(actual, maxOf(get(actual) ?: 0.0, match - i * 1.5))
                }
            }
        }
    }

    fun scorer(verseCount: Int, frequency: (Char) -> Int): (Verse, String) -> SearchHit? {
        val weights = chars.associateWith { ln(1.0 + verseCount.toDouble() / (1 + frequency(it))) }
        val totalWeight = weights.values.sum().coerceAtLeast(1.0)
        return score@{ verse, text ->
            val expansion = expanded[verse.key] ?: 0.0
            val exact = verse.normalized.contains(query)
            val matching = chars.filter { text.contains(it) }
            val coverage = matching.sumOf { weights[it] ?: 0.0 } / totalWeight
            val gramCoverage = if (grams.isEmpty()) 0.0 else grams.count { text.contains(it) }.toDouble() / grams.size
            if (expansion == 0.0 && !exact && (matching.size < min(2, chars.size) || coverage < 0.45 || (gramCoverage == 0.0 && coverage < 0.85))) return@score null
            val score = expansion + (if (exact) 80.0 else 0.0) + 22 * coverage + 35 * gramCoverage +
                4.0 * query.length / text.length.coerceAtLeast(query.length)
            SearchHit(verse, score, when {
                expansion > 0 -> tr(R.string.ui_2ded27fb5c)
                exact -> tr(R.string.ui_e51850cd4b)
                verse.searchGloss.isNotEmpty() -> tr(R.string.ui_a774c7d400)
                else -> tr(R.string.ui_ac0879712d)
            })
        }
    }
}

/** Score a single streamed corpus. The expression prepass only counts characters in the query. */
internal fun streamTextMatches(
    raw: String, normalizer: TextNormalizer, version: BibleVersion, modes: Set<SearchMode>, limit: Int,
    resolve: (VerseKey) -> List<VerseKey>, scan: ((Verse) -> Boolean) -> Unit
): List<SearchHit> {
    val query = lexicalTerm(raw, normalizer, version)
    if (query.isEmpty() || limit <= 0) return emptyList()
    val expression = if (SearchMode.EXPRESSION in modes) ExpressionQuery(query, normalizer, version, resolve) else null
    if (expression == null && SearchMode.KEYWORD !in modes) return emptyList()
    val keywords = mutableListOf<SearchHit>()
    val frequency = IntArray(expression?.chars?.size ?: 0)
    var verseCount = 0
    scan { verse ->
        verseCount++
        if (SearchMode.KEYWORD in modes && keywords.size < limit && query in verse.normalized) keywords.add(keywordHit(verse))
        if (expression != null) {
            val retrievalText = verse.normalized + normalizer.normalize(verse.searchGloss)
            expression.chars.forEachIndexed { index, character -> if (character in retrievalText) frequency[index]++ }
        }
        expression != null || keywords.size < limit
    }
    val expressions = mutableListOf<SearchHit>()
    if (expression != null) {
        val index = expression.chars.withIndex().associate { it.value to it.index }
        val score = expression.scorer(verseCount) { frequency[index.getValue(it)] }
        scan { verse ->
            val hit = score(verse, verse.normalized + normalizer.normalize(verse.searchGloss))
            if (hit != null) {
                val location = expressions.binarySearch(hit, expressionOrder)
                val insertAt = if (location < 0) -location - 1 else location
                if (insertAt < limit) {
                    expressions.add(insertAt, hit)
                    if (expressions.size > limit) expressions.removeAt(limit)
                }
            }
            true
        }
    }
    return modes.flatMap { mode ->
        when (mode) {
            SearchMode.KEYWORD -> keywords
            SearchMode.EXPRESSION -> expressions
            SearchMode.SEMANTIC -> emptyList()
        }.map { it.copy(matchedModes = setOf(mode)) }
    }
}
