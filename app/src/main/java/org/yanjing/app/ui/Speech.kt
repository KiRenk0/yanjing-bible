package org.yanjing.app.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.yanjing.app.R
import org.yanjing.app.core.BibleVersion
import java.util.Locale

data class SpeechItem(val id: String, val text: String)
data class SpeechState(val active: Boolean = false, val current: String? = null, val message: Int? = null)

/** Reads passages with the device's own speech engine; no text leaves the app except to that engine. */
class SpeechController(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change -> if (change < 0) stop() }.build()
    private val mutable = MutableStateFlow(SpeechState())
    val state = mutable.asStateFlow()
    private var engine: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private var pending: Pair<List<SpeechItem>, Locale>? = null
    /** Callbacks from an earlier run arrive late; only the current run may change the state. */
    @Volatile private var run = 0

    fun speak(items: List<SpeechItem>, locale: Locale) {
        val spoken = items.filter { it.text.isNotBlank() }
        if (spoken.isEmpty()) return
        run++
        mutable.value = SpeechState(active = true)
        if (engine != null && ready) { start(spoken, locale); return }
        pending = spoken to locale
        // The init callback can report failure before the constructor returns.
        if (failed) { engine = null; failed = false }
        if (engine == null) engine = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            val request = pending
            pending = null
            if (!ready) {
                engine?.shutdown()
                engine = null
                failed = true
                mutable.value = SpeechState(message = R.string.speech_unavailable)
            } else if (request != null && mutable.value.active) start(request.first, request.second)
        }
    }

    private fun start(items: List<SpeechItem>, locale: Locale) {
        val speech = engine ?: return
        if (speech.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            mutable.value = SpeechState(message = R.string.speech_language_unavailable)
            return
        }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            mutable.value = SpeechState(message = R.string.speech_unavailable)
            return
        }
        val session = run
        val parts = items.flatMap { item -> split(item.text).map { item.id to it } }
        speech.setAudioAttributes(attributes)
        speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun part(id: String?) = id?.split('/', limit = 2)?.takeIf { it.first() == session.toString() && session == run }?.last()?.toIntOrNull()
            override fun onStart(id: String?) { part(id)?.let { mutable.value = SpeechState(true, parts[it].first) } }
            override fun onDone(id: String?) { if (part(id) == parts.lastIndex) finish() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { fail(id) }
            override fun onError(id: String?, errorCode: Int) { fail(id) }
            private fun fail(id: String?) { if (part(id) != null) { stop(); mutable.value = SpeechState(message = R.string.speech_unavailable) } }
        })
        parts.forEachIndexed { index, (_, text) ->
            speech.speak(text, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$session/$index")
        }
    }

    private fun finish() {
        audio.abandonAudioFocusRequest(focus)
        mutable.value = SpeechState()
    }

    fun stop() {
        run++
        pending = null
        engine?.stop()
        finish()
    }
    fun clearMessage() { mutable.value = mutable.value.copy(message = null) }
    fun close() { stop(); engine?.shutdown(); engine = null; ready = false }

    companion object {
        /** Engines reject long input, so long paragraphs are spoken sentence by sentence. */
        internal fun split(text: String, limit: Int = 800): List<String> {
            if (text.length <= limit) return listOf(text)
            val result = mutableListOf<String>()
            val current = StringBuilder()
            for (sentence in text.split(Regex("(?<=[。！？；.!?;])"))) for (piece in sentence.chunked(limit)) {
                if (current.isNotEmpty() && current.length + piece.length > limit) { result.add(current.toString()); current.clear() }
                current.append(piece)
            }
            if (current.isNotBlank()) result.add(current.toString())
            return result
        }

        fun locale(version: BibleVersion): Locale = when (version) {
            BibleVersion.KJV -> Locale.US
            BibleVersion.VULGATE -> Locale.forLanguageTag("la")
            BibleVersion.QURAN_AR -> Locale.forLanguageTag("ar")
            BibleVersion.CUVT -> Locale.TAIWAN
            else -> Locale.SIMPLIFIED_CHINESE
        }
    }
}
