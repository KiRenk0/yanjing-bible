package org.yanjing.app.data

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import org.yanjing.app.R
import org.yanjing.app.core.BibleVersion
import org.yanjing.app.core.HighlightColor
import org.yanjing.app.core.Scripture
import org.yanjing.app.core.TextNormalizer
import org.yanjing.app.core.Verse
import org.yanjing.app.core.VerseKey
import org.yanjing.app.i18n.tr
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

data class BackupPreview(val items: List<SavedVerse>, val skipped: Int, val highlights: Map<String, HighlightColor> = emptyMap()) {
    fun summary(current: List<SavedVerse>): Triple<Int, Int, Int> {
        val ids = current.map { it.id }.toSet()
        val updates = items.count { it.id in ids }
        return Triple(items.size - updates, updates, skipped)
    }
}

object SavedBackup {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_TIMESTAMP = 253402300799999L
    private const val MAX_ENTRIES = 20_000
    private val keyPattern = Regex("[1-9][0-9]{0,2}:[1-9][0-9]{0,2}:[1-9][0-9]{0,2}")

    private fun clip(value: String, max: Int) = value.substring(0, value.offsetByCodePoints(0, minOf(max, value.codePointCount(0, value.length))))
    fun note(value: String) = clip(value, 2_000)
    fun tags(values: List<String>) = values.map { clip(it.trim(), 80) }.filter(String::isNotBlank).distinct()

    fun filter(items: List<SavedVerse>, scripture: Scripture?, tag: String?, query: String, normalizer: TextNormalizer): List<SavedVerse> {
        val term = normalizer.script(query.trim())
        return items.filter {
            (scripture == null || it.version.scripture == scripture) && (tag == null || tag in it.tags) &&
                (term.isEmpty() || (listOf(it.verse.text, it.verse.key.reference, it.verse.key.encoded, it.note) + it.tags)
                    .any { field -> normalizer.script(field).contains(term) })
        }
    }

    fun entry(item: SavedVerse): JSONObject = JSONObject().put("version", item.version.id).put("key", item.verse.key.encoded)
        .put("text", item.verse.text).put("note", item.note).put("tags", JSONArray(item.tags))
        .put("savedAt", item.savedAt).put("updatedAt", item.updatedAt).also { entry ->
            item.noteUpdatedAt?.let { entry.put("noteUpdatedAt", it) }
        }

    /** Highlights are an optional member: earlier releases ignore it and still read the saved passages. */
    fun json(items: List<SavedVerse>, now: Long = System.currentTimeMillis(), highlights: Map<String, HighlightColor> = emptyMap()): ByteArray {
        require(items.size <= MAX_ENTRIES && highlights.size <= MAX_ENTRIES)
        return JSONObject().put("schema", 1).put("app", "yanjing").put("exportedAt", now)
            .put("saved", JSONArray(items.map(::entry))).also { root ->
                if (highlights.isNotEmpty()) root.put("highlights", JSONArray(highlights.toSortedMap().map { (id, color) ->
                    JSONObject().put("version", id.substringBefore('/')).put("key", id.substringAfter('/')).put("color", color.id)
                }))
            }.toString(2).toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_BYTES) }
    }

    fun decode(input: InputStream, normalizer: TextNormalizer): BackupPreview {
        val buffer = ByteArray(8192)
        val bytes = ByteArrayOutputStream().also { output ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                require(output.size() + read <= MAX_BYTES)
                output.write(buffer, 0, read)
            }
        }.toByteArray()
        val source = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        val root = JsonReader(source.reader()).use { reader ->
            val value = readValue(reader, 0)
            require(reader.peek() == JsonToken.END_DOCUMENT)
            value as JSONObject
        }
        require(root.opt("schema") == 1L && root.opt("app") == "yanjing")
        require(timestamp(root, "exportedAt", -1) >= 0)
        val saved = root.getJSONArray("saved")
        require(saved.length() <= MAX_ENTRIES)
        val valid = linkedMapOf<String, SavedVerse>()
        var skipped = 0
        repeat(saved.length()) { index ->
            val item = runCatching { decodeEntry(saved.getJSONObject(index), normalizer) }.getOrNull()
            if (item == null) skipped++
            else {
                val previous = valid[item.id]
                if (previous != null) skipped++
                valid[item.id] = previous?.let { combine(it, item) } ?: item
            }
        }
        val highlights = linkedMapOf<String, HighlightColor>()
        if (root.has("highlights")) {
            val marks = root.getJSONArray("highlights")
            require(marks.length() <= MAX_ENTRIES)
            repeat(marks.length()) { index ->
                runCatching { decodeHighlight(marks.getJSONObject(index)) }.getOrNull()?.let { (id, color) -> highlights[id] = color }
            }
        }
        return BackupPreview(valid.values.toList(), skipped, highlights)
    }

    private fun decodeHighlight(item: JSONObject): Pair<String, HighlightColor> {
        val version = BibleVersion.entries.first { it.id == item.opt("version") }
        val encoded = item.opt("key") as String
        require(keyPattern.matches(encoded) && version.acceptsBook(requireNotNull(VerseKey.decode(encoded)).book))
        return "${version.id}/$encoded" to requireNotNull(HighlightColor.find(item.opt("color") as String))
    }

    private fun readValue(reader: JsonReader, depth: Int): Any {
        require(depth <= 12)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().also { obj ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    require(!obj.has(name))
                    obj.put(name, readValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().also { array ->
                reader.beginArray()
                while (reader.hasNext()) {
                    require(array.length() < MAX_ENTRIES)
                    array.put(readValue(reader, depth + 1))
                }
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toBigDecimal() }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Invalid backup")
        }
    }

    private fun timestamp(item: JSONObject, name: String, fallback: Long): Long {
        if (!item.has(name)) return fallback
        return (item.opt(name) as Long).also { require(it in 0..MAX_TIMESTAMP) }
    }

    private fun decodeEntry(item: JSONObject, normalizer: TextNormalizer): SavedVerse {
        val version = BibleVersion.entries.first { it.id == item.opt("version") }
        val encoded = item.opt("key") as String
        require(keyPattern.matches(encoded))
        val key = requireNotNull(VerseKey.decode(encoded))
        require(version.acceptsBook(key.book))
        val text = (item.opt("text") as String).also { require(it.isNotBlank() && it.length <= 100_000) }
        val note = if (item.has("note")) note(item.opt("note") as String) else ""
        val tags = if (item.has("tags")) item.getJSONArray("tags").let { list ->
            tags(List(list.length()) { list.get(it) as String })
        } else emptyList()
        val savedAt = timestamp(item, "savedAt", 0)
        val updatedAt = timestamp(item, "updatedAt", savedAt)
        val noteUpdatedAt = timestamp(item, "noteUpdatedAt", updatedAt)
        require(noteUpdatedAt <= updatedAt)
        val normalized = if (version.isRtl) normalizer.normalizeArabic(text) else normalizer.normalize(text)
        return SavedVerse(version, Verse(key, text, normalized), note, tags, savedAt, updatedAt, noteUpdatedAt.takeIf { it != updatedAt })
    }

    private fun combine(existing: SavedVerse, incoming: SavedVerse): SavedVerse {
        val useIncoming = incoming.note.isNotBlank() &&
            (existing.note.isBlank() || incoming.effectiveNoteUpdatedAt > existing.effectiveNoteUpdatedAt)
        val noteSource = if (useIncoming) incoming else existing
        val updatedAt = maxOf(existing.updatedAt, incoming.updatedAt)
        return existing.copy(
            note = noteSource.note,
            tags = (existing.tags + incoming.tags).distinct(),
            updatedAt = updatedAt,
            noteUpdatedAt = noteSource.effectiveNoteUpdatedAt.takeIf { it != updatedAt },
            savedAt = listOf(existing.savedAt, incoming.savedAt).filter { it > 0 }.minOrNull() ?: 0,
        )
    }

    fun merge(current: List<SavedVerse>, backup: BackupPreview): List<SavedVerse> {
        val incoming = backup.items.associateBy { it.id }.toMutableMap()
        return current.map { existing -> incoming.remove(existing.id)?.let { combine(existing, it) } ?: existing } + incoming.values
    }

    fun markdown(items: List<SavedVerse>, source: (BibleVersion) -> String): ByteArray = buildString {
        fun escaped(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\\", "\\\\").replace(Regex("([*_`\\[\\]#])")) { "\\" + it.value }
        fun quote(value: String) { value.lineSequence().forEach { appendLine("> " + escaped(it)) } }
        appendLine("# " + tr(R.string.notes_title))
        for (item in items) {
            appendLine()
            appendLine("## " + escaped(item.verse.key.reference) + " · " + escaped(item.version.title))
            appendLine()
            quote(item.verse.text)
            if (item.note.isNotBlank()) {
                appendLine()
                appendLine("**" + tr(R.string.passage_note) + "**")
                quote(item.note)
            }
            if (item.tags.isNotEmpty()) appendLine("\n**" + tr(R.string.passage_tags) + "** · " + item.tags.joinToString(", ", transform = ::escaped))
            appendLine("\n**" + tr(R.string.text_source) + "** · " + escaped(source(item.version)))
        }
    }.toByteArray(Charsets.UTF_8)
}
