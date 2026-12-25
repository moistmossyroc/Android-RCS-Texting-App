package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import app.rcstext.data.Languages
import app.rcstext.model.Message
import app.rcstext.utils.EventLog
import app.rcstext.utils.inPieces
import app.rcstext.utils.spokenText
import java.util.Locale
import java.util.concurrent.Executors

/** Says messages with the voice that is set up on the phone. Only voices that work without internet are used. */
object ReadAloud {
    private val worker = Executors.newSingleThreadExecutor()
    private var engine: TextToSpeech? = null
    @Volatile var isReading = false
        private set

    /** [onProblem] gets a line for the user. */
    fun start(context: Context, texts: List<String>, onProblem: (String) -> Unit) {
        stop()
        isReading = true
        if (engine != null) return say(context, texts, onProblem)
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) { if (isReading) say(context, texts, onProblem) }
            else { isReading = false; engine = null; onProblem("There's no voice on this phone") }
        }
    }

    fun stop() {
        if (!isReading) return
        isReading = false
        engine?.stop()
    }

    private fun say(context: Context, texts: List<String>, onProblem: (String) -> Unit) = worker.execute {
        val voices = engine ?: return@execute
        val language = runCatching { Languages(context).languageOf(texts.joinToString(" ").take(500)) }.getOrNull()
        val voice = voiceFor(voices, language)
        if (voice == null) {
            isReading = false
            return@execute onProblem("No voice for this language works without internet. Add one in Android's text-to-speech settings.")
        }
        voices.voice = voice
        val pieces = texts.flatMap { inPieces(it, minOf(PIECE, TextToSpeech.getMaxSpeechInputLength())) }
        voices.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) { if (id == "${pieces.lastIndex}") isReading = false }
            @Deprecated("Android still calls it") override fun onError(id: String) { isReading = false }
        })
        if (isReading) pieces.forEachIndexed { index, piece -> voices.speak(piece, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$index") }
    }

    /** The user's own voice when it fits, else the best one of that language. */
    private fun voiceFor(voices: TextToSpeech, language: String?): Voice? {
        fun Voice.isUsable() = !isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty()
        val wanted = language ?: Locale.getDefault().language
        fun Voice.speaks(code: String) = Locale.forLanguageTag(code).language == Locale.forLanguageTag(locale.toLanguageTag()).language
        val usual = voices.defaultVoice
        if (usual != null && usual.speaks(wanted) && usual.isUsable()) return usual
        val all = runCatching { voices.voices.orEmpty() }.onFailure { EventLog.addError("listing voices", it) }.getOrDefault(emptySet()).filter { it.isUsable() && it.speaks(wanted) }
        return all.maxWithOrNull(compareBy({ it.locale.country == Locale.getDefault().country }, { it.quality }))
    }

    private const val PIECE = 3000
}

fun Activity.readAloud(messages: List<Message>) {
    val texts = spokenText(messages.map { (if (it.isIncoming) it.senderName else "You") to it.text })
    if (texts.isEmpty()) return showToast("Nothing to read")
    ReadAloud.start(this, texts) { problem -> runOnUiThread { if (!isDestroyed) showToast(problem) } }
    showToast("Reading aloud", "STOP", ReadAloud::stop)
}
