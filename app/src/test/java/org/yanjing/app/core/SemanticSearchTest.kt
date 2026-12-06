package org.yanjing.app.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.yanjing.app.core.semantic.*

class SemanticSearchTest {
    private val assets = File("src/main/assets")
    private fun tokenizer() = WordPieceTokenizer(File(assets, "semantic/vocab.txt").readLines())
    private fun engine(): SearchEngine = SearchEngine(File(assets,"bibles/cuvs.tsv").readLines().map { line ->
        val f = line.split('\t'); Verse(VerseKey(f[0].toInt(),f[1].toInt(),f[2].toInt()),f[3],f[4])
    }, TextNormalizer())

    @Test fun streamedVectorsKeepAllBlocksAndRankByMaximumCosine() {
        val source = VerseKey(1, 1, 1)
        val match = VerseKey(1, 1, 2)
        val weaker = VerseKey(1, 1, 3)
        val bytes = ByteBuffer.allocate(20 + 5 * 520).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("YJSEM001".toByteArray()).putInt(5).putInt(512).putInt(256)
        for ((key, axis) in listOf(source to 0, source to 1, match to 1, match to 2, weaker to 2)) {
            bytes.putInt(key.book * 1_000_000 + key.chapter * 1000 + key.verse).putFloat(1f)
            bytes.put(ByteArray(512).also { it[axis] = 1 })
        }
        val vectors = SemanticIndex.vectorsFor(bytes.array().inputStream(), setOf(source))
        assertEquals(listOf(0, 1), vectors.map { vector -> vector.indexOfFirst { it == 1f } })
        val found = SemanticIndex.scan(bytes.array().inputStream(), vectors, setOf(source), limit = 1)
        assertEquals(listOf(match), found.map { it.key })
        assertEquals(1f, found.single().cosine, 0.0001f)
        assertThrows(CancellationException::class.java) {
            SemanticIndex.vectorsFor(bytes.array().inputStream(), setOf(source)) { throw CancellationException() }
        }
    }

    @Test fun streamedTextModesKeepSingleCorpusRankingAndEarlyKeywordLimit() {
        val normalizer = TextNormalizer()
        val modes = linkedSetOf(SearchMode.KEYWORD, SearchMode.EXPRESSION)
        for ((version, query) in listOf(
            BibleVersion.CUVS to "给我水喝",
            BibleVersion.ANALECTS to "学习和思考",
            BibleVersion.QURAN_AR to "الرحمن"
        )) {
            val source = File(assets, "bibles/${version.id}.tsv")
            fun parse(line: String): Verse {
                val fields = line.split('\t', limit = 6)
                return Verse(VerseKey(fields[0].toInt(), fields[1].toInt(), fields[2].toInt()), fields[3], fields[4],
                    searchGloss = fields.getOrElse(5) { "" })
            }
            val corpus = source.useLines { lines -> lines.filter { it.isNotBlank() && !it.startsWith('#') }.map(::parse).toList() }
            val engine = SearchEngine(corpus, normalizer, version)
            var passes = 0
            var visited = 0
            fun scan(visit: (Verse) -> Boolean) {
                passes++
                source.useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank() || line.startsWith('#')) continue
                        visited++
                        if (!visit(parse(line))) break
                    }
                }
            }
            fun resolve(key: VerseKey) = listOf(VerseMappings.resolve(version, key))
            val expected = modes.flatMap { mode -> engine.search(query, mode, limit = 5).hits.map { it.copy(matchedModes = setOf(mode)) } }
            assertTrue("$version expected at least one expression hit", expected.any { SearchMode.EXPRESSION in it.matchedModes })
            assertEquals(version.id, expected, streamTextMatches(query, normalizer, version, modes, 5, ::resolve, ::scan))
            assertEquals(2, passes)
            assertEquals(corpus.size * 2, visited)
            val keyword = corpus.first().text
            passes = 0
            visited = 0
            val first = streamTextMatches(keyword, normalizer, version, setOf(SearchMode.KEYWORD), 1, ::resolve, ::scan).single()
            assertEquals(corpus.first().key, first.verse.key)
            assertEquals(1, passes)
            assertEquals(1, visited)
        }
    }

    @Test fun androidTokenizerMatchesPinnedHuggingFaceReference() {
        val samples = listOf(
            "为这个句子生成表示以用于检索相关文章：我忙得喘不过气，想歇一会儿" to longArrayOf(101,711,6821,702,1368,2094,4495,2768,6134,4850,809,4500,754,3466,5164,4685,1068,3152,4995,8038,2769,2564,2533,1596,679,6814,3698,8024,2682,3623,671,833,1036,102),
            "我想要喝水" to longArrayOf(101,2769,2682,6206,1600,3717,102),
            "ＡＢＣ  Café\t你好，世界！" to longArrayOf(101,100,100,872,1962,8024,686,4518,8013,102),
            "[CLS]中文[SEP]" to longArrayOf(101,101,704,3152,102,102),
            "help me 123🙂𠮷" to longArrayOf(101,10892,8450,100,100,102)
        )
        val tokenizer = tokenizer()
        samples.forEach { (text, ids) -> assertArrayEquals(text, ids, tokenizer.encode(text)) }
        val truncated = tokenizer.encode("水".repeat(600))
        assertEquals(256, truncated.size); assertEquals(101L, truncated.first()); assertEquals(102L, truncated.last())
    }

    @Test fun realOfflineModelFindsParaphrasesWithoutExpressionDictionary() {
        val index = SemanticIndex(File(assets,"semantic/verses.i8").inputStream())
        assertEquals(31034, index.count)
        SentenceEmbedder(File(assets,"semantic/bge-small-zh-int8.onnx").absolutePath, tokenizer()).use { model ->
            val expected = listOf(
                "做错了就坦白承认，不要掩饰" to VerseKey(20,28,13),
                "有困难的时候朋友才最重要" to VerseKey(20,17,17),
                "说话先过脑子，少发脾气" to VerseKey(20,10,19),
                "我需要一杯水解渴" to VerseKey(7,4,19)
            )
            expected.forEach { (query, key) ->
                val vector = model.encode("为这个句子生成表示以用于检索相关文章：$query")
                assertEquals(1.0, sqrt(vector.sumOf { it.toDouble() * it }), 0.0001)
                val result = index.nearest(vector, 5)
                assertTrue("$query -> ${result.map { it.key }}", result.any { it.key == key })
                assertTrue(index.nearest(vector, 3, accepts = { it.book >= 40 }).all { it.key.book >= 40 })
            }
        }
    }

    @Test fun multiSelectFusionKeepsAllModesAndDeduplicatesRealVerses() = runBlocking {
        val engine = engine(); val shared = requireNotNull(engine.verse(VerseKey(43,4,7)))
        val semantic = HybridSearch(TextNormalizer()) { _, _, _, _ -> SearchResponse(listOf(SearchHit(shared, 0.8,"句意相近")),1) }
        val result = semantic.search("给我水喝", SearchMode.entries.toSet(), engine, Testament.ALL)
        val hit = result.hits.first()
        assertEquals(shared.key, hit.verse.key)
        assertEquals(SearchMode.entries.toSet(), hit.matchedModes)
        assertEquals(result.hits.size, result.hits.map { it.verse.key }.distinct().size)
        assertTrue(semantic.search("我需要水", emptySet(),engine,Testament.ALL).hits.isEmpty())
        val competing = requireNotNull(engine.verse(VerseKey(7,4,19)))
        val displaced = HybridSearch(TextNormalizer()) { _,_,_,_ -> SearchResponse(listOf(SearchHit(competing,0.9,"句意相近")),1) }
        assertEquals(shared.key, displaced.search("能给我水喝吗",setOf(SearchMode.SEMANTIC,SearchMode.EXPRESSION),engine,Testament.ALL).hits.first().verse.key)
    }

    @Test fun unavailableSemanticModeIsReportedAndCancellationPropagates() = runBlocking {
        val engine = engine()
        val unavailable = HybridSearch(TextNormalizer()) { _,_,_,_ -> error("native unavailable") }
        val result = unavailable.search("给我水喝",setOf(SearchMode.SEMANTIC,SearchMode.KEYWORD),engine,Testament.ALL)
        assertTrue(result.hits.isNotEmpty()); assertTrue(result.message!!.contains("句意搜索暂时不可用"))
        assertTrue(result.hits.all { it.matchedModes == setOf(SearchMode.KEYWORD) })
        assertEquals(VerseKey(43,3,16), unavailable.search("约3:16",setOf(SearchMode.SEMANTIC),engine,Testament.ALL).hits.single().verse.key)
        val cancelled = HybridSearch(TextNormalizer()) { _,_,_,_ -> throw CancellationException("new query") }
        try { cancelled.search("喝水",setOf(SearchMode.SEMANTIC),engine,Testament.ALL); fail("must propagate cancellation") }
        catch (_: CancellationException) { }
    }
}
