package org.yanjing.app.core

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.yanjing.app.data.*
import org.yanjing.app.ui.*
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun everyCuratedPassageResolvesInEveryTranslation() = runBlocking {
        val repository = BibleRepository(context)
        val catalog = ReadingRepository(context).catalog
        assertEquals(20, catalog.themes.size)
        for (version in listOf(BibleVersion.CUVS, BibleVersion.CUVT, BibleVersion.WENLI, BibleVersion.KJV, BibleVersion.VULGATE)) {
            repository.setting("version-BIBLE", version.id, true)
            for (theme in catalog.themes) {
                val groups = repository.passages(theme.keys)
                assertTrue("${version.id} ${theme.id}", groups.sumOf { it.second.size } >= theme.keys.size)
                assertTrue(groups.size >= 3)
            }
        }
    }

    @Test fun dailyPassageDependsOnlyOnTheDateAndCoversEveryTradition() = runBlocking {
        val reading = ReadingRepository(context)
        val start = LocalDate.of(2026, 1, 1).toEpochDay()
        val cycle = (0L until 113).map { reading.catalog.dailyKey(start + it, DailyScope.ALL) }
        assertEquals(113, cycle.distinct().size)
        assertEquals(cycle.first(), reading.catalog.dailyKey(start + 113, DailyScope.ALL))
        // A tradition with few passages still appears throughout the cycle, not in one block.
        assertTrue(cycle.withIndex().filter { it.value.scripture == Scripture.BUDDHISM }.map { it.index / 29 }.distinct().size >= 3)
        for (scope in DailyScope.entries.drop(1)) for (day in 0L..60) {
            val key = reading.catalog.dailyKey(start + day, scope)
            assertEquals(scope, when (key.scripture) {
                Scripture.BIBLE -> DailyScope.BIBLE; Scripture.QURAN -> DailyScope.QURAN; Scripture.ANALECTS -> DailyScope.CONFUCIAN
                Scripture.BUDDHISM -> DailyScope.BUDDHIST; Scripture.TAOISM -> DailyScope.TAOIST
            })
        }
        assertNotNull(reading.catalog.dailyKey(-5, DailyScope.ALL))
        reading.dailyScope = DailyScope.TAOIST
        assertEquals(Scripture.TAOISM, requireNotNull(reading.daily(BibleRepository(context), LocalDate.of(2026, 12, 23))).first.scripture)
        // ios/YanJingTests reads the same file, so both platforms show the same passage on the same day.
        val fixture = JSONObject(File("../ios/YanJingTests/daily-fixture.json").takeIf { it.isFile && System.getenv("YANJING_WRITE_FIXTURES") != "1" }?.readText()
            ?: JSONObject().put("start", start).put("all", JSONArray(cycle.map { it.encoded })).toString()
                .also { File("../ios/YanJingTests/daily-fixture.json").writeText(it + "\n") })
        assertEquals(cycle.map { it.encoded }, fixture.getJSONArray("all").let { list -> List(list.length()) { list.getString(it) } })
    }

    @Test fun plansCoverTheirBooksInOrderAndKeepProgress() = runBlocking {
        val reading = ReadingRepository(context)
        val repository = BibleRepository(context)
        for (plan in reading.catalog.plans) {
            val version = BibleVersion.entries.first { it.id == plan.corpus }
            val books = plan.days.flatten().map { it.book }.toSet()
            val keys = repository.load(version).verses.map { it.key }.filter { it.book in books }
            var position = 0
            for (segment in plan.days.flatten()) {
                assertEquals("${plan.id} starts where the last day ended", keys[position], segment.start)
                position = keys.indexOf(VerseKey(segment.book, segment.lastChapter, segment.lastVerse)) + 1
                assertTrue(position > 0)
            }
            assertEquals("${plan.id} reaches the end", keys.size, position)
        }
        val plan = reading.catalog.plans.first { it.id == "psalms" }
        reading.setProgress(plan.id, setOf(1, 3, 99))
        assertEquals(setOf(1, 3), ReadingRepository(context).progress()[plan.id])
        assertEquals(2, plan.nextDay(setOf(1, 3)))
        assertNull(plan.nextDay((1..30).toSet()))
    }

    @Test fun chaptersContinueAcrossBooksThatExist() {
        val order = ChapterOrder(listOf(40 to 28, 41 to 16, 43 to 21))
        assertEquals(ChapterRef(41, 1), order.next(40, 28))
        assertEquals(ChapterRef(40, 28), order.previous(41, 1))
        assertEquals(ChapterRef(43, 1), order.next(41, 16))
        assertEquals(ChapterRef(41, 3), order.next(41, 2))
        assertNull(order.next(43, 21))
        assertNull(order.previous(40, 1))
        assertNull(order.next(66, 1))
    }

    @Test fun selectionsExportNumberedVersesWithOneReferenceAndCredit() = runBlocking {
        val repository = BibleRepository(context)
        val keys = listOf(18, 16, 17, 20).map { VerseKey(43, 3, it) }
        assertEquals("约翰福音 3:16-18, 20", passageReference(keys))
        assertEquals("论语·为政 2:15", passageReference(listOf(VerseKey(68, 2, 15))))
        val verses = repository.versesAt(BibleVersion.CUVS, keys.toSet()).values.toList()
        val text = exportedPassage(verses, BibleVersion.CUVS)
        assertEquals(4, verses.count { "${it.key.verse} ${it.text}" in text })
        assertTrue(text.indexOf("\n17 ") < text.indexOf("\n20 "))
        assertEquals(1, Regex(Regex.escape(versionCredit(BibleVersion.CUVS))).findAll(text).count())
        assertEquals(exportedVerse(verses.first(), BibleVersion.CUVS), exportedPassage(verses.take(1), BibleVersion.CUVS))
    }

    @Test fun highlightsTravelInTheBackupWithoutChangingOldFiles() = runBlocking {
        val repository = BibleRepository(context)
        val plain = SavedBackup.json(emptyList(), 5).toString(Charsets.UTF_8)
        assertFalse(plain.contains("highlights"))
        val marks = mapOf("cuvs/43:3:16" to HighlightColor.GREEN, "analects/68:2:15" to HighlightColor.PINK, "cuvs/43:999:1" to HighlightColor.BLUE)
        val decoded = repository.validateBackup(SavedBackup.decode(SavedBackup.json(emptyList(), 5, marks).inputStream(), repository.normalizer))
        assertEquals(marks - "cuvs/43:999:1", decoded.highlights)
        val broken = """{"schema":1,"app":"yanjing","exportedAt":1,"saved":[],"highlights":[{"version":"cuvs","key":"67:1:1","color":"green"},{"version":"cuvs","key":"43:3:16","color":"plaid"},7]}"""
        assertTrue(SavedBackup.decode(broken.byteInputStream(), repository.normalizer).highlights.isEmpty())
        val reading = ReadingRepository(context)
        reading.setHighlights(marks)
        assertEquals(marks, ReadingRepository(context).highlights())
    }

    @Test fun shareImagesShowTheWholePassageOrNothing() = runBlocking {
        val repository = BibleRepository(context)
        suspend fun passage(version: BibleVersion, vararg keys: VerseKey) = SharePassage(repository.versesAt(version, keys.toSet()).values.sortedBy { it.key.verse }, version)
        val directory = File("build/screenshots").apply { mkdirs() }
        fun save(name: String, bitmap: Bitmap) = File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val samples = mapOf("bible" to passage(BibleVersion.CUVS, VerseKey(46, 13, 4), VerseKey(46, 13, 5), VerseKey(46, 13, 6), VerseKey(46, 13, 7)),
            "analects" to passage(BibleVersion.ANALECTS, VerseKey(68, 2, 15)), "diamond" to passage(BibleVersion.DIAMOND_SUTRA, VerseKey(73, 32, 2)),
            "tao" to passage(BibleVersion.TAO_TE_CHING, VerseKey(74, 8, 1)), "arabic" to passage(BibleVersion.QURAN_AR, VerseKey(67, 94, 5), VerseKey(67, 94, 6)),
            "kjv" to passage(BibleVersion.KJV, VerseKey(19, 23, 1)))
        for ((name, sample) in samples) for (style in ShareStyle.entries) {
            val bitmap = requireNotNull(ShareImage.render(sample, style)) { "$name $style" }
            assertTrue(bitmap.width >= 1080 && bitmap.height >= 700)
            save("share-$name-${style.name.lowercase()}", bitmap)
        }
        assertFalse(samples.getValue("kjv").allowsVertical)
        val chapter = repository.context(BibleVersion.CUVS, VerseKey(19, 119, 1))
        for (style in ShareStyle.entries) assertNull(ShareImage.render(SharePassage(chapter, BibleVersion.CUVS), style))
        // Every character reaches a column, and closing marks never open one.
        val text = chapter.first().text
        val columns = ShareImage.columns(text, 10)
        assertEquals(text.filterNot(Char::isWhitespace), columns.joinToString(""))
        assertTrue(ShareImage.columns("一二三四五六七八九十，下一列", 10)[0].endsWith("，"))
    }

    @Test fun longPassagesAreSpokenInCompletePieces() {
        val text = "学而时习之。".repeat(400)
        val parts = SpeechController.split(text)
        assertTrue(parts.size > 1 && parts.all { it.length <= 800 })
        assertEquals(text, parts.joinToString(""))
        assertEquals("字".repeat(2000), SpeechController.split("字".repeat(2000)).joinToString(""))
        assertEquals("ar", SpeechController.locale(BibleVersion.QURAN_AR).language)
        assertEquals("en", SpeechController.locale(BibleVersion.KJV).language)
    }
}
