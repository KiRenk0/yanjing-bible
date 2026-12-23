package org.yanjing.app.data

import android.content.Context
import androidx.core.content.edit
import org.yanjing.app.core.*
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class SavedVerse(
    val version: BibleVersion, val verse: Verse, val note: String = "", val tags: List<String> = emptyList(),
    val savedAt: Long = 0, val updatedAt: Long = savedAt, val noteUpdatedAt: Long? = null
) {
    val id: String get() = "${version.id}/${verse.key.encoded}"
    internal val effectiveNoteUpdatedAt get() = noteUpdatedAt ?: updatedAt
}

class BibleRepository(context: Context) {
    private val assets = context.applicationContext.assets
    private val preferences = context.applicationContext.getSharedPreferences("yanjing", Context.MODE_PRIVATE)
    val normalizer: TextNormalizer by lazy {
        val mapping = assets.open("t2s.tsv").bufferedReader().useLines { lines ->
            lines.mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0][0] to it[1][0] } }.toMap()
        }
        TextNormalizer(mapping)
    }
    private fun parse(line: String): Verse {
        val fields = line.split('\t', limit = 6)
        require(fields.size in 5..6) { "经文数据格式有误" }
        return Verse(VerseKey(fields[0].toInt(), fields[1].toInt(), fields[2].toInt()), fields[3], fields[4], searchGloss = fields.getOrElse(5) { "" })
    }
    private val latinMappings: Map<VerseKey,List<VerseKey>> by lazy {
        assets.open("latin/mapping.tsv").bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() && !it.startsWith('#') }.map { line ->
            val fields=line.split('\t'); requireNotNull(VerseKey.decode(fields[0])) to fields[1].split('|').mapNotNull(VerseKey::decode)
        }.toMap() }
    }
    private val latinByCanonical by lazy {
        latinMappings.entries.flatMap { (latin, keys) -> keys.map { it to latin } }.groupBy({ it.first }, { it.second })
    }

    fun canonicalKeys(version: BibleVersion, key: VerseKey): List<VerseKey> =
        if (version == BibleVersion.VULGATE) latinMappings[key].orEmpty() else VerseMappings.canonical(version, key)

    fun displayKeys(version: BibleVersion, canonical: VerseKey): List<VerseKey> =
        if (version == BibleVersion.VULGATE) latinByCanonical[canonical].orEmpty()
        else listOf(VerseMappings.resolve(version, canonical))

    fun preferredVersion(scripture: Scripture, fallback: BibleVersion): BibleVersion =
        BibleVersion.entries.firstOrNull { it.id == setting("version-${scripture.name}", fallback.id) && it.scripture == scripture } ?: fallback

    fun searchVersions(): List<BibleVersion> = listOf(preferredVersion(Scripture.BIBLE, BibleVersion.CUVS),
        preferredVersion(Scripture.QURAN, BibleVersion.QURAN_ZH)) + BibleVersion.entries.filter { it.isClassical }

    suspend fun load(version: BibleVersion): SearchEngine = withContext(Dispatchers.IO) {
        val verses = assets.open("bibles/${version.id}.tsv").bufferedReader().useLines { lines ->
            lines.onEach { ensureActive() }.filter { it.isNotBlank() && !it.startsWith('#') }.map(::parse).map { verse ->
                if(version==BibleVersion.VULGATE) verse.copy(canonicalKeys=latinMappings[verse.key].orEmpty()) else verse
            }.toList()
        }
        SearchEngine(verses, normalizer, version, checkpoint = { ensureActive() })
    }

    suspend fun textMatches(version: BibleVersion, raw: String, modes: Set<SearchMode>, limit: Int): List<SearchHit> = withContext(Dispatchers.IO) {
        streamTextMatches(raw, normalizer, version, modes, limit, resolve = { displayKeys(version, it) }) { visit ->
            scanVerses(version, { ensureActive() }, visit)
        }
    }

    private fun scanVerses(version: BibleVersion, checkpoint: () -> Unit, visit: (Verse) -> Boolean) {
        assets.open("bibles/${version.id}.tsv").bufferedReader().useLines { lines ->
            for (line in lines) {
                checkpoint()
                if (line.isNotBlank() && !line.startsWith('#') && !visit(parse(line))) break
            }
        }
    }

    /** Read every verse once without keeping the corpus in memory. */
    suspend fun forEachVerse(version: BibleVersion, visit: (Verse) -> Unit) = withContext(Dispatchers.IO) {
        scanVerses(version, { ensureActive() }) { visit(it); true }
    }

    suspend fun versesAt(version: BibleVersion, keys: Set<VerseKey>): Map<VerseKey, Verse> = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext emptyMap()
        val requested = keys.associateBy { it.encoded.replace(':', '\t') }
        val found = mutableMapOf<VerseKey, Verse>()
        assets.open("bibles/${version.id}.tsv").bufferedReader().useLines { lines ->
            for (line in lines) {
                ensureActive()
                if (line.startsWith('#')) continue
                val end = line.indexOf('\t', line.indexOf('\t', line.indexOf('\t') + 1) + 1)
                if (end < 0) continue
                val key = requested[line.substring(0, end)] ?: continue
                found[key] = parse(line)
                if (found.size == keys.size) break
            }
        }
        found
    }

    internal suspend fun validateBackup(backup: BackupPreview): BackupPreview {
        val bundled = backup.items.groupBy { it.version }.mapValues { (version, items) ->
            versesAt(version, items.map { it.verse.key }.toSet())
        }
        // A backup carries personal data. An imported key must use the bundled verse it names.
        val entries = backup.items.mapNotNull { item ->
            bundled[item.version]?.get(item.verse.key)?.let { item.copy(verse = it) }
        }
        val marked = backup.highlights.keys.groupBy({ it.substringBefore('/') }, { requireNotNull(VerseKey.decode(it.substringAfter('/'))) })
            .flatMap { (id, keys) -> versesAt(BibleVersion.entries.first { it.id == id }, keys.toSet()).keys.map { "$id/${it.encoded}" } }.toSet()
        return BackupPreview(entries, backup.skipped + backup.items.size - entries.size, backup.highlights.filterKeys { it in marked })
    }

    /** The reader's own translation for shared scriptures; the only text for a classic. */
    fun versionFor(key: VerseKey): BibleVersion = Classics.forBook(key.book)?.version
        ?: if (key.scripture == Scripture.QURAN) preferredVersion(Scripture.QURAN, BibleVersion.QURAN_ZH)
        else preferredVersion(Scripture.BIBLE, BibleVersion.CUVS)

    /** Curated canonical keys as readable passages, grouped by text in their given order. */
    suspend fun passages(keys: List<VerseKey>): List<Pair<BibleVersion, List<Verse>>> =
        keys.groupBy(::versionFor).map { (version, group) -> version to canonicalPassage(version, group) }.filter { it.second.isNotEmpty() }

    suspend fun canonicalPassage(version: BibleVersion, keys: List<VerseKey>): List<Verse> {
        val display = keys.flatMap { displayKeys(version, it) }.distinct()
        val verses = versesAt(version, display.toSet())
        return display.mapNotNull(verses::get)
    }

    suspend fun parallelVerses(source: BibleVersion, target: BibleVersion, keys: List<VerseKey>): Map<VerseKey, List<Verse>> {
        require(target != source && target in source.peers)
        val alignment = keys.associateWith { key -> canonicalKeys(source, key).flatMap { displayKeys(target, it) }.distinct() }
        val verses = versesAt(target, alignment.values.flatten().toSet())
        return alignment.mapValues { (_, display) -> display.mapNotNull(verses::get) }
    }
    suspend fun comparisons(key: VerseKey): Map<BibleVersion, Verse?> = withContext(Dispatchers.IO) {
        BibleVersion.entries.filter { if(Classics.forBook(key.book) != null) it.acceptsBook(key.book) else it.scripture == key.scripture }.associateWith { version ->
            val canonical = if(key.book in 101..173) latinMappings[key]?.firstOrNull() else key
            val requested = if(version==BibleVersion.VULGATE) {
                if(key.book in 101..173) key else latinMappings.entries.firstOrNull { key in it.value }?.key
            } else canonical
            if(requested==null) return@associateWith null
            val actual = VerseMappings.resolve(version, requested)
            val prefix = "${actual.book}\t${actual.chapter}\t${actual.verse}\t"
            assets.open("bibles/${version.id}.tsv").bufferedReader().useLines { lines ->
                lines.firstOrNull { it.startsWith(prefix) }?.let(::parse)
            }
        }
    }
    suspend fun context(version: BibleVersion, key: VerseKey): List<Verse> = withContext(Dispatchers.IO) {
        val prefix = "${key.book}\t${key.chapter}\t"
        assets.open("bibles/${version.id}.tsv").bufferedReader().useLines { lines ->
            lines.onEach { ensureActive() }.filter { it.startsWith(prefix) }.map(::parse).toList()
        }
    }
    fun saved(): List<SavedVerse> = runCatching {
        val array = JSONArray(preferences.getString("saved", "[]"))
        (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                val version = BibleVersion.entries.first { it.id == item.getString("version") }
                val key = requireNotNull(VerseKey.decode(item.getString("key")))
                require(version.acceptsBook(key.book))
                val text = item.getString("text")
                val savedAt = item.optLong("savedAt", 0)
                val updatedAt = item.optLong("updatedAt", savedAt)
                SavedVerse(version, Verse(key, text, if (version.isRtl) normalizer.normalizeArabic(text) else normalizer.normalize(text)),
                    SavedBackup.note(item.optString("note", "")), SavedBackup.tags(item.optJSONArray("tags")?.let { tags ->
                        List(tags.length()) { tags.optString(it, "") }
                    }.orEmpty()), savedAt, updatedAt, item.optLong("noteUpdatedAt", -1).takeIf { it in 0 until updatedAt })
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
    fun save(items: List<SavedVerse>) {
        val array = JSONArray()
        items.forEach { array.put(SavedBackup.entry(it)) }
        preferences.edit { putString("saved", array.toString()) }
    }
    fun history(): List<String> = runCatching {
        val array = JSONArray(preferences.getString("history", "[]"))
        (0 until array.length()).map { array.getString(it) }
    }.getOrDefault(emptyList())
    fun setHistory(items: List<String>) { preferences.edit { putString("history", JSONArray(items).toString()) } }
    fun setting(key: String, default: String) = preferences.getString(key, default) ?: default
    fun setting(key: String, value: String, persist: Boolean = true) { if (persist) preferences.edit { putString(key, value) } }
    fun notices(): String = assets.open("NOTICE.md").bufferedReader().use { it.readText() }
    fun licenses(): String = listOf("scrollmapper-LICENSE.txt", "opencc-js-LICENSE.txt", "Apache-2.0.txt", "bge-LICENSE.txt", "onnxruntime-LICENSE.txt", "onnxruntime-ThirdPartyNotices.txt", "Tanzil-NOTICE.txt", "QuranEnc-TERMS.txt", "chinese-poetry-LICENSE.txt", "banghuazhao-LICENSE.txt", "hooosberg-LICENSE.txt", "GPL-2.0.txt", "CBETA-NOTICE.txt").joinToString("\n\n") { name ->
        assets.open(name).bufferedReader().use { it.readText() }
    }
    fun counts(): Map<String, Int> {
        val json = JSONObject(assets.open("data-manifest.json").bufferedReader().use { it.readText() }).getJSONArray("versions")
        return (0 until json.length()).associate { json.getJSONObject(it).let { o -> o.getString("id") to o.getInt("verses") } } +
            mapOf(BibleVersion.QURAN_ZH.id to 6236, BibleVersion.QURAN_AR.id to 6236, BibleVersion.VULGATE.id to Vulgate.verses) + Classics.works.associate { it.version.id to it.verseCounts.sum() }
    }
}
