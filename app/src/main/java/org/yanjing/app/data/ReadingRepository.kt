package org.yanjing.app.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import org.yanjing.app.core.*
import java.time.LocalDate

/** Curated passages, plan progress and highlights. Everything stays in the app's private preferences. */
class ReadingRepository(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("yanjing", Context.MODE_PRIVATE)
    private fun asset(name: String) = app.assets.open("reading/$name.json").bufferedReader().use { it.readText() }
    val catalog: ReadingCatalog by lazy { ReadingCatalog.parse(asset("themes"), asset("plans"), asset("daily")) }

    var dailyScope: DailyScope
        get() = DailyScope.find(preferences.getString("dailyScope", "all").orEmpty())
        set(value) = preferences.edit { putString("dailyScope", value.id) }

    /** The day's passage in the reader's preferred version of that text. */
    suspend fun daily(repository: BibleRepository, date: LocalDate = LocalDate.now()): Pair<BibleVersion, Verse>? {
        val key = catalog.dailyKey(date.toEpochDay(), dailyScope)
        val version = repository.versionFor(key)
        return repository.canonicalPassage(version, listOf(key)).firstOrNull()?.let { version to it }
    }

    fun progress(): Map<String, Set<Int>> = catalog.plans.associate { plan ->
        plan.id to preferences.getString("plan-${plan.id}", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
            .filter { it in 1..plan.days.size }.toSortedSet()
    }
    fun setProgress(plan: String, days: Set<Int>) = preferences.edit { putString("plan-$plan", days.sorted().joinToString(",")) }

    fun highlights(): Map<String, HighlightColor> = runCatching {
        val root = JSONObject(preferences.getString("highlights", "{}").orEmpty())
        root.keys().asSequence().mapNotNull { id -> HighlightColor.find(root.optString(id))?.let { id to it } }.toMap()
    }.getOrDefault(emptyMap())
    fun setHighlights(values: Map<String, HighlightColor>) = preferences.edit {
        putString("highlights", JSONObject(values.mapValues { it.value.id }).toString())
    }
}
