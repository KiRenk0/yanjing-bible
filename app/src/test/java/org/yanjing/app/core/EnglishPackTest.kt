package org.yanjing.app.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.yanjing.app.R
import org.yanjing.app.core.semantic.*
import org.yanjing.app.data.*
import org.yanjing.app.update.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class EnglishPackTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private class Response(private val status: Int, private val body: ByteArray, private val headers: Map<String, String> = emptyMap()) : HttpURLConnection(URL("https://example.org/")) {
        override fun connect() { }
        override fun disconnect() { }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = body.inputStream()
        override fun getHeaderField(name: String) = headers[name]
        override fun getContentLengthLong() = body.size.toLong()
    }

    /** A small index in the real format: John 3:16 points along the first axis and Psalm 23:1 along the second. */
    private fun index(): ByteArray = ByteBuffer.allocate(20 + 2 * 392).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("YJSEM001".toByteArray()); putInt(2); putInt(384); putInt(256)
        for ((axis, key) in listOf(43_003_016, 19_023_001).withIndex()) {
            putInt(key); putFloat(1f / 127); put(ByteArray(384).also { it[axis] = 127 })
        }
    }.array()
    private val files = mapOf("model.onnx" to ByteArray(500) { 7 }, "vocab.txt" to "[UNK]\n[CLS]\n[SEP]".toByteArray(), "kjv.i8" to index())
    private val pack = files.values.fold(ByteArray(0)) { all, part -> all + part }
    private fun manifest(): String {
        var offset = 0
        val parts = JSONArray(files.map { (name, bytes) ->
            JSONObject().put("name", name).put("offset", offset).put("bytes", bytes.size).put("sha256", sha(bytes)).also { offset += bytes.size }
        })
        return JSONObject().put("bytes", pack.size).put("sha256", sha(pack)).put("dimensions", 384).put("queryPrefix", "query: ")
            .put("url", "https://github.com/KiRenk0/yanjing-bible/releases/download/english-semantic-1/yanjing-english-semantic-1.bin")
            .put("files", parts).toString()
    }

    @Test fun bundledManifestIsPinnedToThisRepository() {
        val root = JSONObject(File("src/main/assets/semantic/english-pack.json").readText())
        assertEquals(3, UpdatePolicy.packUrls(root.getString("url"), DownloadRoute.AUTO).size)
        for (bad in listOf("https://github.com/attacker/yanjing-bible/releases/download/english-semantic-1/yanjing-english-semantic-1.bin",
            "https://github.com/KiRenk0/yanjing-bible/releases/download/english-semantic-1/yanjing-english-semantic-2.bin",
            root.getString("url") + "?x=1", root.getString("url").replace("https", "http")))
            assertTrue(bad, runCatching { UpdatePolicy.packUrls(bad, DownloadRoute.AUTO) }.isFailure)
        assertTrue(runCatching { UpdatePolicy.urls(root.getString("url"), DownloadRoute.AUTO) }.isFailure)
        assertEquals(root.getInt("bytes"), root.getJSONArray("files").let { list -> (0 until list.length()).sumOf { list.getJSONObject(it).getInt("bytes") } })
        assertEquals(sha(File("src/main/assets/bibles/kjv.tsv").readBytes()), root.getString("corpusSha256"))
    }

    @Test fun nothingIsFetchedUntilAskedAndAlteredFilesAreRejected() = runBlocking {
        val requested = mutableListOf<String>()
        val altered = pack.copyOf().also { it[3] = 1 }
        val installer = EnglishPack(context, UpdateTransport { url -> requested.add(url); Response(200, if ("gh-proxy" in url) pack else altered) }, manifest())
        assertFalse(installer.installed())
        assertTrue(requested.isEmpty())
        installer.install(DownloadRoute.DIRECT)
        assertFalse(installer.installed())
        assertEquals(R.string.english_download_failed, installer.state.value.message)
        // The first source is altered; the next one delivers the pinned bytes.
        installer.install(DownloadRoute.AUTO)
        assertTrue(installer.state.value.installed)
        assertEquals(3, requested.size)
        for ((name, bytes) in files) assertArrayEquals(bytes, installer.file(name).readBytes())
        assertTrue(EnglishPack(context, manifest = manifest()).installed())
        installer.remove()
        assertFalse(installer.installed())
        assertFalse(EnglishPack(context, manifest = manifest()).state.value.installed)
    }

    @Test fun englishQuestionsUseThePackAndOtherQueriesKeepTheChineseModel() = runBlocking {
        val repository = BibleRepository(context)
        val installer = EnglishPack(context, UpdateTransport { Response(200, pack) }, manifest())
        val asked = mutableListOf<String>()
        val semantic = SemanticRepository(context, repository.normalizer, object : SemanticEncoder {
            override suspend fun encode(text: String): FloatArray { asked.add("zh"); return FloatArray(512) { if (it == 0) 1f else 0f } }
            override suspend fun encodeEnglish(text: String): FloatArray { asked.add(text); return FloatArray(384) { if (it == 0) 1f else 0f } }
        }, installer)
        try {
            semantic.searchAll("God loves everyone", setOf(SearchMode.SEMANTIC), repository)
            assertEquals(listOf("zh"), asked)
            installer.install(DownloadRoute.DIRECT)
            asked.clear()
            val all = semantic.searchAll("God loves everyone", setOf(SearchMode.SEMANTIC), repository)
            assertEquals(listOf(VerseKey(43, 3, 16)), all.hits.map { it.verse.key })
            assertNull(all.message)
            // The question is in English, but the reader's own translation is shown.
            val engine = repository.load(BibleVersion.CUVS)
            val single = semantic.search("God loves everyone", engine, Testament.ALL, 60)
            assertEquals(listOf(VerseKey(43, 3, 16)), single.hits.map { it.verse.key })
            assertTrue(single.hits.single().verse.text.contains("神爱世人"))
            assertTrue(semantic.search("God loves everyone", engine, Testament.OLD, 60).hits.isEmpty())
            assertEquals(List(3) { "query: God loves everyone" }, asked)
            semantic.searchAll("神爱世人", setOf(SearchMode.SEMANTIC), repository)
            assertEquals("zh", asked.last())
        } finally { semantic.close(); installer.remove() }
        assertTrue(EnglishPack.accepts("Café, isn't it?"))
        for (other in listOf("a 1", "神 loves", "رحمة mercy", "3:16")) assertFalse(other, EnglishPack.accepts(other))
    }

    @Test fun uncasedTokenizerMatchesThePinnedTokenizer() {
        val vocabulary = File("../.tools/english/vocab.txt")
        assumeTrue("Needs the pack built by scripts/prepare-english-semantic.py", vocabulary.isFile)
        val tokenizer = WordPieceTokenizer(vocabulary.readLines(), uncased = true)
        val fixtures = JSONArray(File("src/test/resources/english-tokenizer-fixtures.json").readText())
        for (i in 0 until fixtures.length()) fixtures.getJSONObject(i).let { item ->
            val ids = item.getJSONArray("ids")
            assertArrayEquals(item.getString("text"), LongArray(ids.length()) { ids.getLong(it) }, tokenizer.encode(item.getString("text")))
        }
    }

    /** End to end over the real pack: the Kotlin tokenizer, runtime, index and thresholds used by the app. */
    @Test fun modernQuestionsFindTheirKingJamesVerses() {
        val root = JSONObject(File("src/main/assets/semantic/english-pack.json").readText())
        val source = File("../dist/yanjing-english-semantic-${root.getInt("version")}.bin")
        assumeTrue("Needs the pack built by scripts/prepare-english-semantic.py", source.length() == root.getLong("bytes"))
        assertEquals(root.getString("sha256"), UpdatePolicy.sha256(source))
        val directory = File("build/english-pack").apply { mkdirs() }
        val bytes = source.readBytes()
        val parts = root.getJSONArray("files")
        for (i in 0 until parts.length()) parts.getJSONObject(i).let { part ->
            File(directory, part.getString("name")).writeBytes(bytes.copyOfRange(part.getInt("offset"), part.getInt("offset") + part.getInt("bytes")))
        }
        val report = StringBuilder("# split\tquery\trank\thits\ttop-five\tbest-cosine\n")
        val counts = mutableMapOf<String, IntArray>()
        SentenceEmbedder(File(directory, "model.onnx").absolutePath, WordPieceTokenizer(File(directory, "vocab.txt").readLines(), uncased = true), 384).use { model ->
            for (line in File("../data/semantic-evaluation-english.tsv").readLines().filter { it.isNotBlank() && !it.startsWith('#') }) {
                val (split, query, keys) = line.split('\t')
                val expected = if (keys == "-") emptySet() else keys.split('|').map { requireNotNull(VerseKey.decode(it)) }.toSet()
                val vector = model.encode(root.getString("queryPrefix") + query)
                val found = SemanticIndex.scan(File(directory, "kjv.i8").inputStream(), listOf(vector), limit = 60, minimum = EnglishPack.MIN_COSINE)
                val hits = found.filter { it.cosine >= found.first().cosine - EnglishPack.MAX_GAP }
                val rank = hits.indexOfFirst { it.key in expected }.takeIf { it >= 0 }?.plus(1)
                val best = SemanticIndex.scan(File(directory, "kjv.i8").inputStream(), listOf(vector), limit = 1, minimum = 0f).first().cosine
                // [questions, top one, top five, unrelated, unrelated left empty]
                val count = counts.getOrPut(split) { IntArray(5) }
                if (expected.isEmpty()) { count[3]++; if (hits.isEmpty()) count[4]++ }
                else { count[0]++; if (rank == 1) count[1]++; if (rank != null && rank <= 5) count[2]++ }
                report.append(listOf(split, query, rank ?: "-", hits.size, hits.take(5).joinToString("|") { it.key.encoded }.ifEmpty { "-" }, "%.3f".format(best)).joinToString("\t")).append('\n')
            }
        }
        File("build/reports/semantic-evaluation-english.tsv").apply { parentFile?.mkdirs() }.writeText(report.toString())
        for ((split, c) in counts) println("English $split: Top1 ${c[1]}/${c[0]}, Top5 ${c[2]}/${c[0]}, unrelated left empty ${c[4]}/${c[3]}")
        val held = counts.getValue("holdout")
        assertTrue(held.joinToString(), held[2] >= held[0] * 3 / 4)
    }
}
