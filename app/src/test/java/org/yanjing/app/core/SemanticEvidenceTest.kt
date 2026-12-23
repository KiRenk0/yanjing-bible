package org.yanjing.app.core

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.yanjing.app.core.semantic.*

/**
 * The iOS tests read the same fixture, so both implementations must agree with it.
 * Set YANJING_WRITE_FIXTURES=1 to regenerate it after an intended change to texts, glosses or scoring.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SemanticEvidenceTest {
    private val assets = File("src/main/assets")
    private val normalizer = TextNormalizer(File(assets, "t2s.tsv").readLines().associate { it.split('\t').let { f -> f[0][0] to f[1][0] } })
    private val concepts = SemanticConcepts(File(assets, "semantic/concepts.txt").readLines()
        .filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('|') }, normalizer)

    @Test fun foldingPrefersTheLongestTermAndKeepsEveryConcept() {
        assertEquals("请教学习愤怒", concepts.fold("求教读书发脾气"))
        assertEquals("绝望了", concepts.fold("失去希望了"))
        assertEquals(2, java.lang.Long.bitCount(concepts.mask("失去希望")))
        assertEquals("", concepts.fold(""))
        assertEquals(0L, concepts.mask("天地"))
    }

    @Test fun sharedFixtureMatchesTheStreamedEvidence() {
        val queries = listOf(BibleVersion.ANALECTS to "向地位比自己低的人请教", BibleVersion.ANALECTS to "学习要结合思考",
            BibleVersion.TAO_TE_CHING to "像水一样帮助别人而不争", BibleVersion.MENCIUS to "面对困难要有恒心，不要灰心",
            BibleVersion.LOTUS_SUTRA to "尊重每一个人不轻视别人", BibleVersion.ZHUANGZI to "不要用自己的标准去勉强别人",
            BibleVersion.HEART_SUTRA to "Python怎么读取CSV文件")
        val actual = JSONArray(queries.map { (version, query) ->
            val stream = StreamedEvidence(query, concepts, ExpressionLexicon.forVersion(version))
            val verses = File(assets, "bibles/${version.id}.tsv").readLines().filter { it.isNotBlank() && !it.startsWith('#') }.map { line ->
                val f = line.split('\t')
                Verse(VerseKey(f[0].toInt(), f[1].toInt(), f[2].toInt()), f[3], f[4], searchGloss = f.getOrElse(5) { "" })
            }
            verses.forEach(stream::add)
            val evidence = stream.finish()
            val strongest = verses.map { it.key to evidence[it.key] }.sortedWith(compareByDescending<Pair<VerseKey, Double>> { it.second }.thenBy { it.first.encoded }).take(12)
            JSONObject().put("version", version.id).put("query", query).put("seeds", JSONArray(evidence.seeds.map { it.encoded }))
                .put("evidence", JSONArray(strongest.map { (key, score) -> JSONObject().put("key", key.encoded).put("score", score) }))
        })
        val fixture = File("../ios/YanJingTests/semantic-evidence-fixture.json")
        if (System.getenv("YANJING_WRITE_FIXTURES") == "1") fixture.writeText(actual.toString(1) + "\n")
        assertEquals("Regenerate the shared fixture", JSONArray(fixture.readText()).toString(), JSONArray(actual.toString()).toString())
    }
}
