package org.yanjing.app.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.yanjing.app.core.semantic.SemanticIndex
import org.yanjing.app.data.*
import java.io.File
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineUpgradeTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun allTextsEncodesOncePrioritizesReferencesAndUsesPreferredVersions() = runBlocking {
        val repository = BibleRepository(context)
        repository.setting("version-BIBLE", "vulgate", true)
        repository.setting("version-QURAN", "quran_ar", true)
        val john = VerseKey(43, 3, 16)
        val analects = VerseKey(68, 2, 15)
        val a = SemanticIndex.vectorsFor(context.assets.open("semantic/verses.i8"), setOf(john)).first()
        val b = SemanticIndex.vectorsFor(context.assets.open("semantic/analects.i8"), setOf(analects)).first()
        val sum = FloatArray(a.size) { a[it] + b[it] }
        val norm = sqrt(sum.sumOf { it.toDouble() * it }).toFloat()
        var calls = 0
        val semantic = SemanticRepository(context, repository.normalizer, object : SemanticEncoder {
            override suspend fun encode(text: String): FloatArray { calls++; return FloatArray(sum.size) { sum[it] / norm } }
        })
        try {
            val meaning = semantic.searchAll("跨库句意样例", setOf(SearchMode.SEMANTIC), repository)
            assertEquals(1, calls)
            assertTrue(meaning.groups.any { it.version == BibleVersion.VULGATE && it.hits.any { hit -> hit.verse.key == VerseKey(150, 3, 16) } })
            assertTrue(meaning.groups.any { it.version == BibleVersion.ANALECTS && it.hits.any { hit -> hit.verse.key == analects } })
            assertTrue(meaning.groups.all { it.hits.size <= 5 })
            val references = listOf("约 3:16" to VerseKey(150, 3, 16), "论语 2:15" to analects,
                "法华经 25:1" to VerseKey(76, 25, 1), "Quran 94:5-6" to VerseKey(67, 94, 5))
            for ((query, key) in references) assertEquals(query, key, semantic.searchAll(query, setOf(SearchMode.SEMANTIC), repository).hits.first().verse.key)
            assertEquals(1, calls)
            val unknown = VerseKey(104, 30, 17)
            assertNull(semantic.related(BibleVersion.VULGATE, unknown, true, repository))
            val psalm = VerseKey(19, 136, 1)
            val related = requireNotNull(semantic.related(BibleVersion.CUVS, psalm, false, repository)).flatMap { it.hits }
            assertTrue(related.isNotEmpty())
            assertTrue(related.none { it.verse.key == psalm })
            assertEquals(1, calls)
        } finally { semantic.close() }
    }

    @Test fun unavailableEncoderFallsBackAndCancellationIsNotSwallowed() = runBlocking {
        val repository = BibleRepository(context)
        val unavailable = SemanticRepository(context, repository.normalizer, object : SemanticEncoder {
            override suspend fun encode(text: String): FloatArray = error("unavailable")
        })
        try {
            val result = unavailable.searchAll("天", setOf(SearchMode.SEMANTIC, SearchMode.KEYWORD), repository)
            assertNotNull(result.message)
            assertTrue(result.groups.size > 1)
            assertTrue(result.hits.all { it.matchedModes == setOf(SearchMode.KEYWORD) })
        } finally { unavailable.close() }
        val cancelled = SemanticRepository(context, repository.normalizer, object : SemanticEncoder {
            override suspend fun encode(text: String): FloatArray = throw CancellationException()
        })
        try {
            try {
                cancelled.searchAll("祈祷", setOf(SearchMode.SEMANTIC, SearchMode.KEYWORD), repository)
                fail("Cancellation must propagate")
            } catch (_: CancellationException) { }
        } finally { cancelled.close() }
    }

    @Test fun legacyFavoritesRoundTripAndBackupMergesWithoutRemovingLocalNotes() = runBlocking {
        val repository = BibleRepository(context)
        val keys = listOf(VerseKey(43, 3, 16), VerseKey(19, 23, 1))
        val texts = repository.versesAt(BibleVersion.CUVS, keys.toSet())
        val legacy = org.json.JSONArray(keys.map { key -> org.json.JSONObject().put("version", "cuvs")
            .put("key", key.encoded).put("text", texts.getValue(key).text) }).toString()
        val prefs = context.getSharedPreferences("yanjing", Context.MODE_PRIVATE)
        prefs.edit().putString("saved", legacy).putString("history", "[\"psalms\"]").putString("readerChapter", "23").commit()
        val original = repository.saved()
        assertEquals(keys, original.map { it.verse.key })
        assertTrue(original.all { it.note.isEmpty() && it.tags.isEmpty() })
        val local = original.first().copy(note = "old note", tags = listOf("study"), updatedAt = 10)
        val newer = local.copy(note = "new note", tags = listOf(" study ", "prayer", "prayer", " "), updatedAt = 20)
        val backup = SavedBackup.decode(SavedBackup.json(listOf(newer, newer), 30).inputStream(), repository.normalizer)
        assertEquals(Triple(0, 1, 1), backup.summary(listOf(local) + original.last()))
        val merged = SavedBackup.merge(listOf(local, original.last()), backup)
        assertEquals(keys, merged.map { it.verse.key })
        assertEquals("new note", merged.first().note)
        assertEquals(listOf("study", "prayer"), merged.first().tags)
        assertEquals(listOf(merged.first()), SavedBackup.filter(merged, Scripture.BIBLE, "prayer", "NEW NOTE", repository.normalizer))
        repository.save(merged)
        assertEquals(merged, repository.saved())
        repository.save(merged.map { it.copy(note = "", tags = emptyList()) })
        assertTrue(repository.saved().all { it.note.isEmpty() && it.tags.isEmpty() })
        assertEquals(listOf("psalms"), repository.history())
        assertEquals("23", repository.setting("readerChapter", "1"))
        val markdown = SavedBackup.markdown(merged) { "Scrollmapper" }.toString(Charsets.UTF_8)
        assertTrue(markdown.contains("> " + merged.first().verse.text))
        assertTrue(markdown.contains("> new note") && markdown.contains("study, prayer") && markdown.contains("Scrollmapper"))
    }

    @Test fun backupRejectsBadDocumentsAndSkipsInvalidEntries() {
        val normalizer = TextNormalizer()
        fun decode(document: String) = SavedBackup.decode(document.byteInputStream(), normalizer)
        for (document in listOf("{}", "{'schema':1}", """{"schema":2,"app":"yanjing","exportedAt":1,"saved":[]}""",
            """{"schema":1,"schema":1,"app":"yanjing","exportedAt":1,"saved":[]}""")) {
            assertThrows(Exception::class.java) { decode(document) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedBackup.decode(ByteArray(SavedBackup.MAX_BYTES + 1).inputStream(), normalizer)
        }
        val invalid = decode("""{"schema":1,"app":"yanjing","exportedAt":1,"saved":[{"version":"quran_ar","key":"43:3:16","text":"x"}]}""")
        assertEquals(1, invalid.skipped)
        assertTrue(invalid.items.isEmpty())
    }

    @Test fun sharedIOSFixtureMatchesAndroidExportSchema() {
        val fixture = File("../ios/YanJingTests/backup-v1-android.json").readBytes()
        val entries = SavedBackup.decode(fixture.inputStream(), TextNormalizer()).items
        assertEquals("Study note", entries.single().note)
        assertEquals(org.json.JSONObject(fixture.toString(Charsets.UTF_8)).toString(),
            org.json.JSONObject(SavedBackup.json(entries, 1700000002000).toString(Charsets.UTF_8)).toString())
    }

    @Test fun noteTimestampSurvivesDuplicateMergeBackupAndLocalStorage() {
        val repository = BibleRepository(context)
        val base = SavedVerse(BibleVersion.KJV, Verse(VerseKey(43, 3, 16), "Fixture", "fixture"),
            note = "Earlier", savedAt = 50, updatedAt = 100)
        val tagUpdate = base.copy(note = "", tags = listOf("study"), updatedAt = 300)
        val decoded = SavedBackup.decode(SavedBackup.json(listOf(base, tagUpdate)).inputStream(), repository.normalizer)
        assertEquals(100L, decoded.items.single().effectiveNoteUpdatedAt)
        repository.save(decoded.items)
        val roundTrip = SavedBackup.decode(SavedBackup.json(repository.saved()).inputStream(), repository.normalizer)
        val revised = base.copy(note = "Later", updatedAt = 200)
        val merged = SavedBackup.merge(roundTrip.items, BackupPreview(listOf(revised), skipped = 0)).single()
        assertEquals("Later", merged.note)
        assertEquals(listOf("study"), merged.tags)
        assertEquals(200L, merged.effectiveNoteUpdatedAt)
        assertEquals(300L, merged.updatedAt)
    }

    @Test fun importChecksTheBundledVerseAndKeepsPersonalData() = runBlocking {
        val repository = BibleRepository(context)
        val version = BibleVersion.KJV
        val key = VerseKey(43, 3, 16)
        val altered = SavedVerse(version, Verse(key, "Replaced text", "replacedtext"), note = "study", tags = listOf("John"))
        val unavailable = altered.copy(verse = altered.verse.copy(key = VerseKey(43, 999, 1)))
        val backup = SavedBackup.decode(SavedBackup.json(listOf(altered, unavailable)).inputStream(), repository.normalizer)
        val validated = repository.validateBackup(backup)
        val imported = validated.items.single()
        assertEquals(1, validated.skipped)
        assertEquals(repository.versesAt(version, setOf(key)).getValue(key), imported.verse)
        assertEquals(altered.note, imported.note)
        assertEquals(altered.tags, imported.tags)
    }

    @Test fun parallelVersificationAndAllRosaryPassagesResolveOffline() = runBlocking {
        val repository = BibleRepository(context)
        val chinese = VerseKey(19, 23, 1)
        val latin = VerseKey(121, 22, 1)
        val unmapped = VerseKey(104, 30, 17)
        assertEquals(latin, repository.parallelVerses(BibleVersion.CUVS, BibleVersion.VULGATE, listOf(chinese))[chinese]?.single()?.key)
        val aligned = repository.parallelVerses(BibleVersion.VULGATE, BibleVersion.CUVS, listOf(latin, unmapped))
        assertEquals(chinese, aligned[latin]?.single()?.key)
        assertEquals(emptyList<Verse>(), aligned[unmapped])
        val mysteries = DevotionRepository(context).catalog.sets.flatMap { it.mysteries }
        assertEquals(20, mysteries.size)
        val passages = mysteries.map { requireNotNull(it.passage) }
        val canonical = passages.flatMap { it.keys }.distinct()
        for (version in BibleVersion.CUVS.peers) {
            val keys = canonical.flatMap { repository.displayKeys(version, it) }.toSet()
            val found = repository.versesAt(version, keys)
            for (passage in passages) assertTrue("$version ${passage.book}:${passage.chapter}", passage.keys.all { key ->
                repository.displayKeys(version, key).any { it in found }
            })
        }
    }
}
