package org.yanjing.app.core.semantic

import org.yanjing.app.core.*
import kotlin.math.ln

/**
 * Synonym folding, query terms and scoring shared by the resident single-corpus ranker and the
 * streamed all-texts search. ios/YanJing/Core/SemanticEvidence.swift is a line-for-line counterpart;
 * change both together and regenerate the parity fixture (see SemanticEvidenceTest).
 */
class SemanticConcepts(groups: List<List<String>>, private val normalizer: TextNormalizer) {
    private class Term(val text: String, val replacement: String, val bits: Long)
    val size = groups.size
    private val terms: Map<Char, List<Term>>

    init {
        val normalized = groups.map { group -> group.map(normalizer::normalize) }
        require(size in 1..63 && normalized.all { it.isNotEmpty() && it.all(String::isNotEmpty) })
        val replacements = normalized.flatMap { group -> group.map { it to group.first() } }.toMap()
        terms = replacements.map { (term, replacement) ->
            Term(term, replacement, normalized.foldIndexed(0L) { i, bits, group -> if (term in group) bits or (1L shl i) else bits })
        }.sortedByDescending { it.text.length }.groupBy { it.text.first() }
    }

    fun normalize(text: String) = normalizer.normalize(text)

    /** Leftmost, longest replacement with the first word of each synonym group. */
    fun fold(text: String): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            val term = terms[text[i]]?.firstOrNull { text.startsWith(it.text, i) }
            if (term == null) append(text[i++]) else { append(term.replacement); i += term.text.length }
        }
    }

    fun mask(text: String): Long {
        var bits = 0L
        for (i in text.indices) terms[text[i]]?.forEach { if (text.startsWith(it.text, i)) bits = bits or it.bits }
        return bits
    }

    /** Overlapping windows keep one long paragraph from matching every query by sheer length. */
    fun windows(normalized: String): List<EvidenceWindow> = (normalized.indices step 120).map { i ->
        val part = normalized.substring(i, minOf(i + 180, normalized.length))
        EvidenceWindow(fold(part), mask(part))
    }
}

class EvidenceWindow(val text: String, val concepts: Long)

class EvidenceQuery(raw: String, concepts: SemanticConcepts) {
    val letters: List<Char>
    private val scored: BooleanArray
    private val grams: List<String>
    val concepts: Long

    init {
        val normalized = concepts.normalize(raw)
        val folded = concepts.fold(normalized)
        letters = folded.toList().distinct()
        scored = BooleanArray(letters.size) { letters[it] !in STOP }
        grams = folded.windowed(2).distinct().filter { gram -> gram.any { it !in STOP } }
        this.concepts = concepts.mask(normalized)
    }

    val contentLetters get() = letters.filterIndexed { i, _ -> scored[i] }

    /** Which query letters, letter pairs and concepts occur in this window. */
    class Match(val letters: java.util.BitSet, val grams: java.util.BitSet, val concepts: Long)

    fun match(window: EvidenceWindow): Match? {
        val foundLetters = java.util.BitSet(letters.size)
        letters.forEachIndexed { i, letter -> if (letter in window.text) foundLetters.set(i) }
        val shared = concepts and window.concepts
        if (foundLetters.isEmpty && shared == 0L) return null
        val foundGrams = java.util.BitSet(grams.size)
        grams.forEachIndexed { i, gram -> if (gram in window.text) foundGrams.set(i) }
        return Match(foundLetters, foundGrams, shared)
    }

    /** Rare letters weigh more. The result never exceeds 0.33. */
    fun scorer(documents: Int, frequency: (Char) -> Int): (Match) -> Double {
        val idf = letters.associateWith { ln(1.0 + documents.toDouble() / (1 + frequency(it))) }
        val letterWeights = DoubleArray(letters.size) { if (scored[it]) idf.getValue(letters[it]) else 0.0 }
        val gramWeights = DoubleArray(grams.size) { i -> grams[i].sumOf { idf.getValue(it) } / 2 }
        val letterTotal = letterWeights.sum().coerceAtLeast(1e-9)
        val gramTotal = gramWeights.sum().coerceAtLeast(1e-9)
        val conceptTotal = java.lang.Long.bitCount(concepts).coerceAtLeast(1)
        return { match ->
            0.08 * letterWeights.indices.sumOf { if (match.letters[it]) letterWeights[it] else 0.0 } / letterTotal +
                0.13 * gramWeights.indices.sumOf { if (match.grams[it]) gramWeights[it] else 0.0 } / gramTotal +
                0.12 * java.lang.Long.bitCount(match.concepts) / conceptTotal
        }
    }

    companion object {
        private val STOP = "的了是我你他她它们在有和与及就也都这那吗呢吧啊呀不着把被个地得为以而其之乎者也要能会应该不能一个自己别人什么怎么为什么是否时候".toSet()
    }
}

/** Evidence for one query over a corpus read once from disk; only matching windows are kept. */
class StreamedEvidence(raw: String, private val concepts: SemanticConcepts, hints: List<ExpressionGroup>) {
    private class Document(val key: VerseKey, val matches: List<EvidenceQuery.Match>)
    private val query = EvidenceQuery(raw, concepts)
    private val phrases = phrasesByVerse(hints)
    private val frequency = IntArray(query.letters.size)
    private val documents = mutableListOf<Document>()
    private var count = 0

    fun add(verse: Verse) {
        count++
        val texts = listOf(verse.normalized, concepts.normalize(verse.searchGloss)).filter(String::isNotEmpty) +
            phrases[verse.key].orEmpty().map(concepts::normalize)
        val matches = texts.flatMap(concepts::windows).mapNotNull(query::match)
        if (matches.isEmpty()) return
        for (i in frequency.indices) if (matches.any { it.letters[i] }) frequency[i]++
        documents.add(Document(verse.key, matches))
    }

    fun finish(): Evidence {
        val score = query.scorer(count) { frequency[query.letters.indexOf(it)] }
        val rare = rareLetters(query) { frequency[query.letters.indexOf(it)] }.map(query.letters::indexOf)
        val scores = HashMap<VerseKey, Double>(documents.size)
        val possible = mutableListOf<Pair<VerseKey, Double>>()
        for (document in documents) {
            val value = document.matches.maxOf(score)
            scores[document.key] = value
            if (document.matches.any { match -> match.concepts != 0L || rare.any { match.letters[it] } }) possible.add(document.key to value)
        }
        return Evidence(scores, strongestSeeds(possible, SEED_LIMIT))
    }

    class Evidence(private val scores: Map<VerseKey, Double>, val seeds: Set<VerseKey>) {
        operator fun get(key: VerseKey) = scores[key] ?: 0.0
    }

    companion object {
        const val SEED_LIMIT = 32

        internal fun phrasesByVerse(hints: List<ExpressionGroup>): Map<VerseKey, List<String>> =
            buildMap<VerseKey, MutableList<String>> {
                hints.forEach { group -> group.references.forEach { key -> getOrPut(key) { mutableListOf() }.addAll(group.phrases) } }
            }

        internal fun rareLetters(query: EvidenceQuery, frequency: (Char) -> Int) = query.contentLetters.filter { frequency(it) > 0 }
            .sortedWith(compareBy<Char> { frequency(it) }.thenBy { it }).take(2)

        internal fun strongestSeeds(possible: List<Pair<VerseKey, Double>>, limit: Int): Set<VerseKey> =
            possible.sortedWith(compareByDescending<Pair<VerseKey, Double>> { it.second }.thenBy { it.first.encoded })
                .take(limit).filter { it.second >= 0.1 }.map { it.first }.toSet()
    }
}

object SemanticScore {
    /** Weaker matches are dropped before word evidence is considered. */
    const val MIN_COSINE = 0.42f
    private const val MIN_SCORE = 0.5
    private const val MAX_GAP = 0.15

    fun of(cosine: Float, evidence: Double) = cosine + 0.5 * evidence

    /** An absolute floor rejects weak matches; the relative floor removes long, irrelevant tails. */
    fun cutoff(best: Double) = maxOf(MIN_SCORE, best - MAX_GAP)

    fun rank(candidates: List<SemanticCandidate>, evidence: (VerseKey) -> Double?): List<RankedSemanticCandidate> {
        val scored = candidates.mapNotNull { candidate ->
            evidence(candidate.key)?.let { RankedSemanticCandidate(candidate.key, of(candidate.cosine, it), candidate.cosine) }
        }.sortedWith(compareByDescending<RankedSemanticCandidate> { it.score }.thenBy { it.key.encoded })
        val floor = cutoff(scored.firstOrNull()?.score ?: return emptyList())
        return scored.filter { it.cosine >= MIN_COSINE && it.score >= floor }
    }
}
