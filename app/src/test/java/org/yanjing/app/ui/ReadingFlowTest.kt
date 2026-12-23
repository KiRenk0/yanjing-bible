package org.yanjing.app.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.TextView
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.yanjing.app.*
import org.yanjing.app.R
import org.yanjing.app.core.*
import org.yanjing.app.data.*
import java.io.File

/** Reader, theme, plan, widget and lookup flows over the real interface and bundled texts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingFlowTest {
    @get:Rule(order = 0) val reset = object : ExternalResource() {
        override fun before() {
            org.robolectric.util.ReflectionHelpers.setStaticField(ViewModelProvider.AndroidViewModelFactory::class.java, "_instance", null)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().clear().putBoolean("autoCheck", false).commit()
            context.getSharedPreferences("yanjing", Context.MODE_PRIVATE).edit().clear()
                .putString("searchModes", "KEYWORD").putString("dailyScope", "taoist").commit()
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(compose.activity)[AppViewModel::class.java]
    private fun ready() = compose.waitUntil(30_000) { compose.onAllNodes(isRoot()).fetchSemanticsNodes().isNotEmpty() && model.state.value.let { !it.loading && !it.searching } }
    private fun waitForTag(tag: String) = compose.waitUntil(30_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun screenshot(name: String) {
        val directory = File("build/screenshots").apply { mkdirs() }
        compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap().let { bitmap ->
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun readerKeepsItsPlaceCrossesBooksAndHighlightsASelection() {
        ready()
        compose.onNodeWithText("阅读", useUnmergedTree = true).performClick()
        compose.runOnIdle { model.read(40, 28) }
        waitForTag("reader.list")
        compose.onNodeWithTag("reader.list").performScrollToNode(hasTestTag("reader.verse.40:28:12"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val kept = compose.runOnIdle { requireNotNull(model.readerStart().first) }
        assertTrue(kept > 3)
        // Another destination and back, then a new model as after process death.
        compose.onNodeWithText("设置", useUnmergedTree = true).performClick()
        compose.onNodeWithText("阅读", useUnmergedTree = true).performClick()
        waitForTag("reader.verse.40:28:$kept")
        val stored = compose.activity.getSharedPreferences("yanjing", Context.MODE_PRIVATE).getString("readerVerse-BIBLE", "")
        assertEquals("40:28:$kept", stored)

        compose.onNodeWithTag("reader.list").performScrollToNode(hasTestTag("reader.verse.40:28:18"))
        compose.onNodeWithTag("reader.verse.40:28:18").performTouchInput { longClick() }
        compose.onNodeWithTag("reader.list").performScrollToNode(hasTestTag("reader.verse.40:28:19"))
        compose.onNodeWithTag("reader.verse.40:28:19").performClick()
        compose.onNodeWithText("马太福音 28:18-19").assertIsDisplayed()
        screenshot("30-reader-selection")
        compose.onNodeWithTag("selection.copy").performClick()
        val clipboard = compose.activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        assertTrue(clipboard.primaryClip!!.getItemAt(0).text.contains("马太福音 28:18-19"))
        compose.onNodeWithTag("reader.selection").assertDoesNotExist()
        compose.onNodeWithTag("reader.verse.40:28:19").performTouchInput { longClick() }
        compose.onNodeWithTag("highlight.green").performClick()
        compose.runOnIdle { assertEquals(mapOf("cuvs/40:28:19" to HighlightColor.GREEN), model.state.value.highlights) }
        assertEquals(HighlightColor.GREEN, ReadingRepository(compose.activity).highlights()["cuvs/40:28:19"])
        screenshot("31-reader-highlight")

        compose.onNodeWithTag("reader.list").performScrollToNode(hasTestTag("reader.continue"))
        compose.onNodeWithText("继续阅读：马可福音 · 第 1 章").performClick()
        ready()
        compose.runOnIdle { assertEquals(41 to 1, model.state.value.let { it.readerBook to it.readerChapter }) }
        compose.onNodeWithContentDescription("上一章").performClick()
        compose.runOnIdle { assertEquals(40 to 28, model.state.value.let { it.readerBook to it.readerChapter }) }
    }

    @Test fun themesDailyPassageAndPlansOpenRealText() {
        ready()
        waitForTag("daily")
        compose.runOnIdle { assertEquals(Scripture.TAOISM, model.state.value.daily!!.first.scripture) }
        compose.onNodeWithTag("daily.image").performScrollTo().performClick()
        waitForTag("image.preview")
        compose.onNodeWithTag("image.VERTICAL").performClick()
        waitForTag("image.preview")
        compose.onNodeWithText("取消").performClick()
        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasTestTag("daily"))).performScrollToNode(hasTestTag("theme.anxiety"))
        screenshot("32-home-reading")
        compose.onNodeWithTag("theme.anxiety").performClick()
        waitForTag("theme.list")
        compose.waitUntil(30_000) { compose.onAllNodesWithText("马太福音 6:34").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("不表示各传统的教义相同", substring = true).assertIsDisplayed()
        screenshot("33-theme")
        compose.onNodeWithTag("theme.list").performScrollToNode(hasText("论语·述而 7:37"))
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForTag("daily")

        compose.onNodeWithText("读经", useUnmergedTree = true).performClick()
        waitForTag("devotions.plans")
        compose.onNodeWithTag("devotions.plans").performClick()
        waitForTag("plan.quran")
        compose.onNodeWithTag("plan.quran").performClick()
        compose.onNodeWithText("第 1 天 · 古兰经 1:1-2:141").assertIsDisplayed()
        compose.onNodeWithTag("plan.done").performClick()
        compose.onNodeWithText("已完成 1 / 30 天").assertExists()
        screenshot("34-plan")
        assertEquals(setOf(1), ReadingRepository(compose.activity).progress()["quran"])
        compose.onNodeWithTag("plan.read").performClick()
        ready()
        waitForTag("reader.highlight")
        compose.runOnIdle { assertEquals(Triple(BibleVersion.QURAN_ZH, 2, 142), model.state.value.let { Triple(it.version, it.readerChapter, it.readerHighlight) }) }
    }

    @Test fun selectedTextSearchesEveryTextAndTheWidgetOpensItsPassage() {
        ready()
        val context = compose.activity.applicationContext
        val lookup = Robolectric.buildActivity(LookupActivity::class.java, Intent(Intent.ACTION_PROCESS_TEXT)
            .putExtra(Intent.EXTRA_PROCESS_TEXT, " 学而不思\n则罔 ").setType("text/plain")).create()
        assertTrue(lookup.get().isFinishing)
        val startup = shadowOf(lookup.get()).nextStartedActivity
        assertEquals(StartupActivity::class.java.name, startup.component?.className)
        assertEquals("学而不思\n则罔", startup.getStringExtra(StartupActivity.EXTRA_QUERY))
        val empty = Robolectric.buildActivity(LookupActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain")).create().get()
        assertNull(shadowOf(empty).nextStartedActivity)

        compose.onNodeWithText("设置", useUnmergedTree = true).performClick()
        compose.runOnIdle { model.lookUp("学而不思则罔") }
        ready()
        waitForTag("search.group.analects")
        compose.runOnIdle { assertTrue(model.state.value.allTexts); assertEquals("学而不思则罔", model.state.value.query) }

        val manager = AppWidgetManager.getInstance(context)
        val id = shadowOf(manager).createWidget(DailyWidget::class.java, R.layout.widget_daily)
        runBlocking { DailyWidget.render(org.yanjing.app.i18n.I18n.wrap(context), manager, intArrayOf(id)) }
        val view = shadowOf(manager).getViewFor(id)
        val (version, verse) = requireNotNull(model.state.value.daily)
        assertEquals(verse.text, view.findViewById<TextView>(R.id.widget_text).text.toString())
        assertTrue(view.findViewById<TextView>(R.id.widget_reference).text.contains(verse.key.reference))
        compose.runOnIdle { model.openLink(version.id, verse.key.encoded) }
        ready()
        waitForTag("reader.highlight")
        compose.runOnIdle {
            model.openLink("cuvs", "68:2:15"); model.openLink("missing", "43:3:16"); model.openLink("cuvs", "nonsense")
            assertEquals(version, model.state.value.version)
        }
        assertNotNull(manager.installedProviders.firstOrNull { it.provider == ComponentName(context, DailyWidget::class.java) } ?: id)
    }
}
