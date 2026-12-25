package app.rcstext.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import app.rcstext.data.mediaFolder
import app.rcstext.utils.EventLog
import app.rcstext.utils.clockTime
import java.io.File
import java.util.UUID
import kotlin.math.sqrt

/** Records a voice memo in a dialog. Needs the microphone allowed. */
class VoiceRecorder(private val activity: Activity, bitRate: Int, private val onDone: (File) -> Unit) {
    private val palette = activity.currentPalette()
    private val file = File(mediaFolder(activity).apply { mkdirs() }, "sent-${UUID.randomUUID()}.m4a")
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val silence = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()).build()
    private val recorder = MediaRecorder(activity).apply {
        setAudioSource(MediaRecorder.AudioSource.MIC)
        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        setAudioChannels(1)
        setAudioSamplingRate(if (bitRate < 32_000) 16_000 else 44_100)
        setAudioEncodingBitRate(bitRate)
        setMaxDuration(LONGEST_MS)
        setOutputFile(file)
        setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) finish(isKept = true) }
    }
    private val levels = LevelBars(activity, palette.highlight)
    private val time = activity.label(clockTime(0), 28, palette.text)
    private var startedAt = 0L
    private var isOver = false
    private var dialog: Dialog? = null
    private val tick: Runnable = object : Runnable {
        override fun run() {
            if (isOver) return
            time.text = clockTime((SystemClock.elapsedRealtime() - startedAt).toInt())
            levels.add(sqrt(recorder.maxAmplitude / 32_767f))
            time.postDelayed(this, 80)
        }
    }

    fun start() {
        audio.requestAudioFocus(silence)
        try { recorder.prepare(); recorder.start() } catch (error: Exception) {
            EventLog.addError("recording", error)
            finish(isKept = false)
            return activity.showToast("The microphone is in use by another app")
        }
        startedAt = SystemClock.elapsedRealtime()
        val content = activity.column().apply {
            setPadding(activity.dp(20), 0, activity.dp(20), activity.dp(4))
            addView(time)
            addView(levels, LinearLayout.LayoutParams(MATCH, activity.dp(64)).apply { topMargin = activity.dp(8) })
        }
        dialog = activity.showDialog("Recording", content, okayText = "DONE") { finish(isKept = true) }.apply { setCanceledOnTouchOutside(false); setOnDismissListener { finish(isKept = false) } }
        time.keepScreenOn = true
        time.post(tick)
    }

    /** Also when the app is left: Android gives an app out of sight only silence. */
    fun finish(isKept: Boolean) {
        if (isOver) return
        isOver = true
        val isGood = runCatching { recorder.stop() }.isSuccess // fails when nothing was recorded yet
        recorder.release()
        audio.abandonAudioFocusRequest(silence)
        dialog?.dismiss()
        if (isKept && isGood) return onDone(file)
        file.delete()
        if (isKept) activity.showToast("That was too short")
    }

    private companion object { const val LONGEST_MS = 10 * 60_000 }
}

/** The latest loudness on the right, moving left. */
private class LevelBars(context: Context, color: Int) : View(context) {
    private val values = ArrayDeque<Float>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeCap = Paint.Cap.ROUND; strokeWidth = context.dp(3).toFloat() }
    private val step = context.dp(6).toFloat()

    fun add(value: Float) {
        values.addFirst(value)
        while (values.size > width / step + 1) values.removeLast()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) = values.forEachIndexed { index, value ->
        val x = width - step / 2 - index * step
        val half = (value * (height - step) / 2).coerceAtLeast(1f)
        canvas.drawLine(x, height / 2f - half, x, height / 2f + half, paint)
    }
}
