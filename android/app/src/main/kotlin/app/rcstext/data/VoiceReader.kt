package app.rcstext.data

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.rcstext.utils.EventLog
import app.rcstext.utils.toBytes
import app.rcstext.utils.toSpeechSamples
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder
import java.util.Locale
import kotlin.concurrent.thread

/** Writes out a voice memo with the phone's own speech recognition. Nothing leaves the phone. Main thread only. */
class VoiceReader(private val context: Context) {
    sealed interface Result {
        class Words(val text: String) : Result
        class Problem(val explanation: String) : Result
    }

    private val mainThread = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var isCancelled = false

    fun read(file: File, onDone: (Result) -> Unit) {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return onDone(Result.Problem("This phone has no speech recognition that works offline."))
        thread {
            val sound = File(context.cacheDir, "speech.pcm")
            val result = runCatching { sound.writeBytes(decode(file).toBytes()) }
            mainThread.post {
                if (isCancelled) return@post
                result.onSuccess { listen(sound, onDone) }.onFailure { EventLog.addError("opening a voice memo", it); onDone(Result.Problem("This recording can't be opened.")) }
            }
        }
    }

    fun cancel() {
        isCancelled = true
        recognizer?.destroy()
        recognizer = null
    }

    private fun listen(sound: File, onDone: (Result) -> Unit) {
        val source = ParcelFileDescriptor.open(sound, ParcelFileDescriptor.MODE_READ_ONLY)
        sound.delete() // stays readable until it is closed
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE) // on until the end of the recording, not the first pause
        val words = ArrayList<String>()
        val listener = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { recognizer = it }
        fun finish(result: Result) {
            source.close()
            if (!isCancelled) { cancel(); onDone(result) }
        }
        fun finishWithWords() = finish(if (words.isEmpty()) Result.Problem("No words found in it.") else Result.Words(words.joinToString(" ")))
        fun note(results: Bundle?) { results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let(words::add) }
        listener.setRecognitionListener(object : RecognitionListener {
            override fun onSegmentResults(segment: Bundle) = note(segment)
            override fun onEndOfSegmentedSession() = finishWithWords()
            override fun onResults(results: Bundle?) { note(results); finishWithWords() }
            override fun onError(error: Int) {
                EventLog.add("speech recognition stopped ($error)")
                when {
                    words.isNotEmpty() || error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> finishWithWords()
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                        listener.triggerModelDownload(request)
                        finish(Result.Problem("The phone still has to download its speech files. Try again in a few minutes."))
                    }
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> finish(Result.Problem("The phone can't write out your language offline."))
                    else -> finish(Result.Problem("The phone's speech recognition didn't answer ($error)."))
                }
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(level: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(results: Bundle?) = Unit
            override fun onEvent(type: Int, params: Bundle?) = Unit
        })
        listener.startListening(request)
    }

    private fun decode(file: File): ShortArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
        extractor.selectTrack(track)
        var format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        val sound = ByteArrayOutputStream()
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var isAllIn = false
            while (true) {
                if (!isAllIn) {
                    val slot = codec.dequeueInputBuffer(10_000)
                    if (slot >= 0) {
                        val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(slot)), 0)
                        isAllIn = size < 0 || extractor.sampleTime > LONGEST_US
                        codec.queueInputBuffer(slot, 0, maxOf(size, 0), maxOf(extractor.sampleTime, 0), if (isAllIn) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        extractor.advance()
                    }
                }
                val slot = codec.dequeueOutputBuffer(info, 10_000)
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.outputFormat
                if (slot < 0) continue
                val chunk = ByteArray(info.size)
                checkNotNull(codec.getOutputBuffer(slot)).apply { position(info.offset); get(chunk) }
                sound.write(chunk)
                codec.releaseOutputBuffer(slot, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec.release()
            extractor.release()
        }
        val bytes = java.nio.ByteBuffer.wrap(sound.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
        val samples = ShortArray(bytes.remaining()).also(bytes::get)
        return toSpeechSamples(samples, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), format.getInteger(MediaFormat.KEY_SAMPLE_RATE), RATE)
    }

    private companion object { const val RATE = 16_000; const val LONGEST_US = 15 * 60_000_000L }
}
