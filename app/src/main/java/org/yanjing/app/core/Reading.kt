package org.yanjing.app.core

import org.json.JSONArray
import org.json.JSONObject

enum class HighlightColor(val id: String, val argb: Long) {
    YELLOW("yellow", 0xFFF2C94C), GREEN("green", 0xFF6FCF97), BLUE("blue", 0xFF56A8E8), PINK("pink", 0xFFEB7BA5);
    companion object { fun find(id: String) = entries.firstOrNull { it.id == id } }
}

data class ChapterRef(val book: Int, val chapter: Int)

/** Chapters continue into the neighbouring book, using only the books this version really contains. */
class ChapterOrder(private val counts: List<Pair<Int, Int>>) {
    fun next(book: Int, chapter: Int): ChapterRef? {
        val index = counts.indexOfFirst { it.first == book }
        return when {
            index < 0 -> null
            chapter < counts[index].second -> ChapterRef(book, chapter + 1)
            else -> counts.getOrNull(index + 1)?.let { ChapterRef(it.first, 1) }
        }
    }
    fun previous(book: Int, chapter: Int): ChapterRef? {
        val index = counts.indexOfFirst { it.first == book }
        return when {
            index < 0 -> null
            chapter > 1 -> ChapterRef(book, chapter - 1)
            else -> counts.getOrNull(index - 1)?.let { ChapterRef(it.first, it.second) }
        }
    }
}

data class ReadingTheme(val id: String, val title: DevotionText, val keys: List<VerseKey>)

data class PlanSegment(val book: Int, val firstChapter: Int, val firstVerse: Int, val lastChapter: Int, val lastVerse: Int) {
    val start get() = VerseKey(book, firstChapter, firstVerse)
}
data class ReadingPlan(val id: String, val title: DevotionText, val corpus: String, val days: List<List<PlanSegment>>) {
    val scripture: Scripture get() = days.first().first().start.scripture
    /** Days are numbered from 1. Skipped days stay first in line, so nothing is lost by missing one. */
    fun nextDay(done: Set<Int>): Int? = (1..days.size).firstOrNull { it !in done }
}

enum class DailyScope(val id: String, val group: String?) {
    ALL("all", null), BIBLE("bible", "bible"), QURAN("quran", "quran"), CONFUCIAN("confucian", "confucian"),
    BUDDHIST("buddhist", "buddhist"), TAOIST("taoist", "taoist");
    companion object { fun find(id: String) = entries.firstOrNull { it.id == id } ?: ALL }
}

class ReadingCatalog(val themes: List<ReadingTheme>, val plans: List<ReadingPlan>, private val daily: Map<String, List<VerseKey>>) {
    /** Every tradition is spread evenly over the cycle; the same date gives the same passage on every device. */
    private val mixed: List<VerseKey> = DailyScope.entries.mapNotNull { it.group }.flatMapIndexed { order, group ->
        val keys = daily.getValue(group)
        keys.mapIndexed { index, key -> Triple((2L * index + 1) * 1_000_000 / (2L * keys.size), order, key) }
    }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }

    fun dailyKey(epochDay: Long, scope: DailyScope): VerseKey {
        val keys = scope.group?.let(daily::getValue) ?: mixed
        return keys[Math.floorMod(epochDay, keys.size.toLong()).toInt()]
    }

    companion object {
        fun parse(themes: String, plans: String, daily: String): ReadingCatalog {
            fun title(value: JSONObject) = value.getJSONObject("title").let { DevotionText(it.getString("en"), it.getString("zhHans"), it.getString("zhHant")) }
            fun keys(array: JSONArray) = List(array.length()) { requireNotNull(VerseKey.decode(array.getString(it))) }
            val themeList = JSONArray(themes).let { array -> List(array.length()) { array.getJSONObject(it) } }
                .map { ReadingTheme(it.getString("id"), title(it), keys(it.getJSONArray("keys"))) }
            val planList = JSONArray(plans).let { array -> List(array.length()) { array.getJSONObject(it) } }.map { plan ->
                val days = plan.getJSONArray("days")
                ReadingPlan(plan.getString("id"), title(plan), plan.getString("corpus"), List(days.length()) { day ->
                    val segments = days.getJSONArray(day)
                    List(segments.length()) { segments.getJSONArray(it).let { s -> PlanSegment(s.getInt(0), s.getInt(1), s.getInt(2), s.getInt(3), s.getInt(4)) } }
                })
            }
            val lists = JSONObject(daily).let { root -> root.keys().asSequence().associateWith { keys(root.getJSONArray(it)) } }
            return ReadingCatalog(themeList, planList, lists)
        }
    }
}

/** "John 3:16-18, 20" for a selection inside one chapter. */
fun passageReference(keys: List<VerseKey>): String {
    val sorted = keys.sortedBy { it.verse }
    val first = sorted.first()
    require(sorted.all { it.book == first.book && it.chapter == first.chapter })
    val ranges = mutableListOf<IntRange>()
    for (key in sorted) {
        val last = ranges.lastOrNull()
        if (last != null && key.verse == last.last + 1) ranges[ranges.lastIndex] = last.first..key.verse
        else if (last == null || key.verse != last.last) ranges.add(key.verse..key.verse)
    }
    return first.reference.removeSuffix(first.verse.toString()) +
        ranges.joinToString(", ") { if (it.first == it.last) it.first.toString() else "${it.first}-${it.last}" }
}
