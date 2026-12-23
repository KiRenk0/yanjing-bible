package org.yanjing.app.core.semantic

import org.yanjing.app.core.*

data class RankedSemanticCandidate(val key: VerseKey, val score: Double, val cosine: Float)

/** Second-stage evidence over canonical Chinese text, glosses and existing expression hints.
 * No additional model or query-specific verse rules. Scores are ranking values, not probabilities.
 * This keeps one corpus resident for repeated searches; StreamedEvidence gives the same scores from disk.
 */
class SemanticRanker(verses: List<Verse>, normalizer: TextNormalizer, groups: List<List<String>>,
    hints: List<ExpressionGroup> = emptyList()) {
    private class Document(val key: VerseKey, val windows: List<EvidenceWindow>)
    private val concepts = SemanticConcepts(groups, normalizer)
    private val documents: List<Document>
    private val byKey: Map<VerseKey, Document>
    private val charPostings: Map<Char, IntArray>
    private val conceptPostings: Array<IntArray>

    init {
        val phrases = StreamedEvidence.phrasesByVerse(hints)
        documents = verses.map { verse ->
            val texts = listOf(verse.text, verse.searchGloss).filter(String::isNotEmpty) + phrases[verse.key].orEmpty()
            Document(verse.key, texts.flatMap { concepts.windows(normalizer.normalize(it)) })
        }
        byKey = documents.associateBy { it.key }
        val postingBuilder = mutableMapOf<Char, MutableList<Int>>()
        val conceptBuilder = Array(concepts.size) { mutableListOf<Int>() }
        documents.forEachIndexed { index, document ->
            document.windows.flatMap { it.text.toList() }.toSet().forEach { postingBuilder.getOrPut(it) { mutableListOf() }.add(index) }
            val mask = document.windows.fold(0L) { bits, window -> bits or window.concepts }
            conceptBuilder.indices.filter { (mask and (1L shl it)) != 0L }.forEach { conceptBuilder[it].add(index) }
        }
        charPostings = postingBuilder.mapValues { (_, rows) -> rows.toIntArray() }
        conceptPostings = Array(concepts.size) { conceptBuilder[it].toIntArray() }
    }

    private fun frequency(letter: Char) = charPostings[letter]?.size ?: 0
    private fun evidence(raw: String): Pair<EvidenceQuery, (Document) -> Double> {
        val query = EvidenceQuery(raw, concepts)
        val score = query.scorer(documents.size, ::frequency)
        return query to { document -> document.windows.maxOfOrNull { window -> query.match(window)?.let(score) ?: 0.0 } ?: 0.0 }
    }

    /** Lexical recall supplies candidates that a single embedding can otherwise miss. */
    fun seeds(raw: String, limit: Int = StreamedEvidence.SEED_LIMIT, checkpoint: () -> Unit = {}): Set<VerseKey> {
        val (query, evidence) = evidence(raw)
        val possible = linkedSetOf<Int>()
        StreamedEvidence.rareLetters(query, ::frequency).forEach { charPostings.getValue(it).forEach { row -> possible.add(row) } }
        conceptPostings.indices.filter { (query.concepts and (1L shl it)) != 0L }.forEach { conceptPostings[it].forEach { row -> possible.add(row) } }
        return StreamedEvidence.strongestSeeds(possible.mapIndexed { i, row ->
            if (i % 128 == 0) checkpoint()
            documents[row].let { it.key to evidence(it) }
        }, limit)
    }

    fun rank(raw: String, candidates: List<SemanticCandidate>, limit: Int = 60): List<RankedSemanticCandidate> {
        require(limit > 0)
        val (_, evidence) = evidence(raw)
        return SemanticScore.rank(candidates) { key -> byKey[key]?.let(evidence) }.take(limit)
    }
}
