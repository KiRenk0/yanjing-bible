package org.yanjing.app.core

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.yanjing.app.core.semantic.*

/**
 * Searching all texts: the streamed second stage against cosine-only ranking, over both frozen query sets.
 * Also proves that streaming gives exactly the scores and seeds of the resident single-text ranker.
 */
class AllTextsEvaluationTest {
    private class Corpus(val version: BibleVersion, val verses: List<Verse>, val index: File)

    @Test fun streamedEvidenceMatchesTheResidentRankerAndImprovesSearchAcrossTexts() {
        val assets = File("src/main/assets")
        val normalizer = TextNormalizer(File(assets, "t2s.tsv").readLines().associate { it.split('\t').let { f -> f[0][0] to f[1][0] } })
        val groups = File(assets, "semantic/concepts.txt").readLines().filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('|') }
        val concepts = SemanticConcepts(groups, normalizer)
        val versions = linkedMapOf("bible" to BibleVersion.CUVS, "quran" to BibleVersion.QURAN_ZH) +
            BibleVersion.entries.filter { it.isClassical }.associateBy { it.id }
        val corpora = versions.mapValues { (id, version) ->
            Corpus(version, File(assets, "bibles/${version.id}.tsv").readLines().filter { it.isNotBlank() && !it.startsWith('#') }.map { line ->
                val f = line.split('\t')
                Verse(VerseKey(f[0].toInt(), f[1].toInt(), f[2].toInt()), f[3], f[4], searchGloss = f.getOrElse(5) { "" })
            }, File(assets, "semantic/${if (id == "bible") "verses" else id}.i8"))
        }
        val cases = listOf("semantic-evaluation.tsv" to 1, "semantic-evaluation-classics.tsv" to 0).flatMap { (name, offset) ->
            File("../data/$name").readLines().filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('\t').drop(offset) }
        }.map { (corpus, query, keys) -> Triple(corpus, query, if (keys == "-") emptySet() else keys.split('|').map { requireNotNull(VerseKey.decode(it)) }.toSet()) }
            .distinct()
        val rankers = corpora.filterKeys { it != "bible" }.mapValues { (_, corpus) ->
            SemanticRanker(corpus.verses, normalizer, groups, ExpressionLexicon.forVersion(corpus.version))
        }
        var before = 0; var after = 0; var quietBefore = 0; var quietAfter = 0; var positives = 0; var negatives = 0
        val report = StringBuilder("# corpus\tquery\tbefore-rank\tafter-rank\tbefore-hits\tafter-hits\n")
        SentenceEmbedder(File(assets, "semantic/bge-small-zh-int8.onnx").absolutePath,
            WordPieceTokenizer(File(assets, "semantic/vocab.txt").readLines())).use { model ->
            for ((target, query, expected) in cases) {
                val vector = model.encode("为这个句子生成表示以用于检索相关文章：" + normalizer.forSemantic(query))
                val cosineOnly = corpora.mapValues { (_, corpus) ->
                    SemanticIndex.scan(corpus.index.inputStream(), listOf(vector)).map { it.key to it.cosine.toDouble() }
                }
                val ranked = corpora.mapValues { (id, corpus) ->
                    val evidence = StreamedEvidence(query, concepts, ExpressionLexicon.forVersion(corpus.version))
                        .also { corpus.verses.forEach(it::add) }.finish()
                    val candidates = SemanticIndex.scan(corpus.index.inputStream(), listOf(vector), limit = 120,
                        minimum = SemanticScore.MIN_COSINE, include = evidence.seeds)
                    val result = SemanticScore.rank(candidates) { evidence[it] }
                    rankers[id]?.let { ranker ->
                        assertEquals("$id $query", ranker.seeds(query), evidence.seeds)
                        assertEquals("$id $query", ranker.rank(query, candidates, 200), result)
                    }
                    result.take(5).map { it.key to it.score }
                }
                val cosineFloor = maxOf(SemanticIndex.MIN_COSINE.toDouble(), (cosineOnly.values.flatten().maxOfOrNull { it.second } ?: 1.0) - SemanticIndex.MAX_SCORE_GAP)
                val rankedFloor = SemanticScore.cutoff(ranked.values.flatten().maxOfOrNull { it.second } ?: 1.0)
                val old = cosineOnly.mapValues { (_, hits) -> hits.filter { it.second >= cosineFloor } }
                val new = ranked.mapValues { (_, hits) -> hits.filter { it.second >= rankedFloor } }
                fun rank(hits: Map<String, List<Pair<VerseKey, Double>>>) = hits[target].orEmpty().indexOfFirst { it.first in expected }.takeIf { it >= 0 }?.plus(1)
                val oldRank = rank(old); val newRank = rank(new)
                val oldHits = old.values.sumOf { it.size }; val newHits = new.values.sumOf { it.size }
                if (expected.isEmpty()) {
                    negatives++; if (oldHits == 0) quietBefore++; if (newHits == 0) quietAfter++
                } else { positives++; if (oldRank != null) before++; if (newRank != null) after++ }
                report.append(listOf(target, query, oldRank ?: "-", newRank ?: "-", oldHits, newHits).joinToString("\t")).append('\n')
            }
        }
        File("build/reports/semantic-evaluation-all-texts.tsv").apply { parentFile?.mkdirs() }.writeText(report.toString())
        val summary = "All texts: expected passage shown $before -> $after of $positives; unrelated queries left empty $quietBefore -> $quietAfter of $negatives"
        println(summary)
        assertTrue(summary, after > before)
        assertTrue(summary, quietAfter >= quietBefore)
    }
}
