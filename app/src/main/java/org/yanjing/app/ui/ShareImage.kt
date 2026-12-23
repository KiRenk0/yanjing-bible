@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.yanjing.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.yanjing.app.R
import org.yanjing.app.core.*
import org.yanjing.app.i18n.tr
import java.io.File

enum class ShareStyle(val titleRes: Int, val background: Int, val text: Int, val accent: Int, val vertical: Boolean = false) {
    PAPER(R.string.image_style_paper, 0xFFF7F1E3.toInt(), 0xFF2B2A26.toInt(), 0xFF8A4B2D.toInt()),
    NIGHT(R.string.image_style_night, 0xFF17211D.toInt(), 0xFFF1EFE6.toInt(), 0xFFA9CDB8.toInt()),
    VERTICAL(R.string.image_style_vertical, 0xFFFBF7EC.toInt(), 0xFF24231F.toInt(), 0xFFA23B2A.toInt(), vertical = true);
    val title: String get() = tr(titleRes)
}

data class SharePassage(val verses: List<Verse>, val version: BibleVersion) {
    val reference: String get() = passageReference(verses.map { it.key })
    /** Vertical columns suit Chinese only; Arabic, Latin and English keep horizontal lines. */
    val allowsVertical: Boolean get() = version !in listOf(BibleVersion.KJV, BibleVersion.VULGATE, BibleVersion.QURAN_AR)
}

/** Draws the complete passage or nothing: scripture is never shortened to fit a picture. */
object ShareImage {
    private const val WIDTH = 1080
    private const val MARGIN = 96
    private const val MAX_HEIGHT = 4000
    private const val MAX_COLUMNS_WIDTH = 4000
    private const val COLUMN_ROWS = 20
    private val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)

    private fun paint(size: Float, tone: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = tone; typeface = serif }
    private fun body(passage: SharePassage) = passage.verses.sortedBy { it.key.verse }.let { verses ->
        if (verses.size == 1) verses.single().text else verses.joinToString("\n") { "${it.key.verse}  ${it.text}" }
    }

    /** Null when the passage is too long for one readable picture. */
    fun render(passage: SharePassage, style: ShareStyle): Bitmap? =
        if (style.vertical && passage.allowsVertical) vertical(passage, style) else horizontal(passage, style)

    private fun layout(text: String, paint: TextPaint, width: Int, rtl: Boolean, spacing: Float) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, spacing).setIncludePad(true)
            .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR).build()

    private fun horizontal(passage: SharePassage, style: ShareStyle): Bitmap? {
        val text = body(passage)
        val width = WIDTH - 2 * MARGIN
        val footer = listOf(layout(passage.reference, paint(44f, style.accent), width, false, 1.2f),
            layout(passage.version.title, paint(32f, style.text), width, false, 1.2f),
            layout(versionCredit(passage.version), paint(24f, style.text).apply { alpha = 170 }, width, false, 1.25f))
        val footerHeight = footer.sumOf { it.height } + 48
        for (size in listOf(64f, 56f, 48f, 42f, 36f)) {
            val content = layout(text, paint(size, style.text), width, passage.version.isRtl, 1.45f)
            val height = maxOf(WIDTH, content.height + footerHeight + 3 * MARGIN)
            if (height > (if (size > 36f) WIDTH * 3 / 2 else MAX_HEIGHT)) continue
            return Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                canvas.drawColor(style.background)
                canvas.save()
                canvas.translate(MARGIN.toFloat(), MARGIN + (height - 3 * MARGIN - footerHeight - content.height) / 2f)
                content.draw(canvas)
                canvas.restore()
                var top = (height - MARGIN - footerHeight).toFloat()
                canvas.drawRect(RectF(MARGIN.toFloat(), top, MARGIN + 96f, top + 6f), paint(1f, style.accent))
                top += 48
                for (part in footer) {
                    canvas.save(); canvas.translate(MARGIN.toFloat(), top); part.draw(canvas); canvas.restore()
                    top += part.height
                }
            }
        }
        return null
    }

    private val verticalForms = mapOf('（' to '︵', '）' to '︶', '「' to '﹁', '」' to '﹂', '『' to '﹃', '』' to '﹄', '“' to '﹁', '”' to '﹂',
        '‘' to '﹃', '’' to '﹄', '《' to '︽', '》' to '︾', '〈' to '︿', '〉' to '﹀', '─' to '︱', '—' to '︱', '…' to '︙', '：' to '︰')
    /** Closing marks stay with the column before them. */
    private val noColumnStart = "，。、；：！？）」』”’》〉".toSet()

    internal fun columns(text: String, rows: Int): List<String> = text.split('\n').flatMap { line ->
        val result = mutableListOf(StringBuilder())
        for (character in line.filterNot(Char::isWhitespace)) {
            if (result.last().length >= rows && character !in noColumnStart) result.add(StringBuilder())
            result.last().append(character)
        }
        result.map(StringBuilder::toString)
    }.filter(String::isNotEmpty)

    private fun vertical(passage: SharePassage, style: ShareStyle): Bitmap? {
        val text = passage.verses.sortedBy { it.key.verse }.joinToString("\n") { it.text }
        val size = 56f
        val step = 68f
        val gap = 104f
        val longest = text.split('\n').maxOf { it.length }
        val rows = if (longest <= COLUMN_ROWS / 2) COLUMN_ROWS / 2 else COLUMN_ROWS
        val lines = columns(text, rows)
        val reference = paint(40f, style.accent)
        val small = paint(24f, style.text).apply { alpha = 170 }
        val width = maxOf(WIDTH, (lines.size * gap).toInt() + 2 * MARGIN)
        if (width > MAX_COLUMNS_WIDTH) return null
        val credit = layout("${passage.version.title}\n${versionCredit(passage.version)}", small, width - 2 * MARGIN, false, 1.25f)
        val title = layout(passage.reference, reference, width - 2 * MARGIN, false, 1.2f)
        // One extra row leaves room for a closing mark that must not start the next column.
        val content = ((lines.maxOf { it.length }.coerceAtLeast(rows)) * step).toInt()
        val height = content + 3 * MARGIN + title.height + credit.height
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.drawColor(style.background)
            canvas.drawRect(RectF(40f, 40f, width - 40f, height - 40f), Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE; strokeWidth = 3f; color = style.accent })
            val glyph = paint(size, style.text).apply { textAlign = Paint.Align.CENTER }
            val block = (lines.size - 1) * gap
            var x = width / 2f + block / 2f
            for (line in lines) {
                line.forEachIndexed { row, character ->
                    val y = MARGIN + row * step + size
                    // Commas and stops sit at the upper right of their cell in vertical text; other marks stay centred.
                    val mark = character in "，。、"
                    canvas.drawText((verticalForms[character] ?: character).toString(), if (mark) x + size * 0.55f else x, if (mark) y - size * 0.5f else y, glyph)
                }
                x -= gap
            }
            canvas.save(); canvas.translate(MARGIN.toFloat(), (MARGIN * 2 + content).toFloat()); title.draw(canvas)
            canvas.translate(0f, title.height.toFloat()); credit.draw(canvas); canvas.restore()
        }
    }

    /** Only the latest picture is kept, in the app's private cache. */
    fun write(context: Context, bitmap: Bitmap): Intent {
        val directory = File(context.cacheDir, "share").apply { mkdirs() }
        directory.listFiles()?.forEach { it.delete() }
        val file = File(directory, "yanjing-${System.currentTimeMillis()}.png")
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

@Composable
fun ShareImageDialog(passage: SharePassage, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var style by rememberSaveable { mutableStateOf(ShareStyle.PAPER) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var finished by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(passage, style) {
        finished = false; failed = false
        image = null
        try { image = withContext(Dispatchers.Default) { ShareImage.render(passage, style) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finished = true
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr(R.string.share_image)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ShareStyle.entries) if (!option.vertical || passage.allowsVertical) FilterChip(selected = style == option,
                    onClick = { style = option }, label = { Text(option.title) }, modifier = Modifier.testTag("image.${option.name}"))
            }
            Column(Modifier.heightIn(min = 160.dp, max = 420.dp).verticalScroll(rememberScrollState()).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                val bitmap = image
                when {
                    bitmap != null -> Image(bitmap.asImageBitmap(), "${passage.reference} · ${passage.version.title}", Modifier.fillMaxWidth().testTag("image.preview"))
                    !finished -> CircularProgressIndicator()
                    else -> Text(tr(if (failed) R.string.image_error else R.string.image_too_long))
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = image != null, modifier = Modifier.testTag("image.share"), onClick = {
            val bitmap = image ?: return@TextButton
            scope.launch {
                try {
                    val intent = withContext(Dispatchers.IO) { ShareImage.write(context, bitmap) }
                    context.startActivity(Intent.createChooser(intent, tr(R.string.share_image)))
                    dismiss()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { image = null; failed = true }
            }
        }) { Text(tr(R.string.ui_7e564575eb)) }
    }, dismissButton = { TextButton(onClick = dismiss) { Text(tr(R.string.ui_2cd0f3be87)) } })
}
