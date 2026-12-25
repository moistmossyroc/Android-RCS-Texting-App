package app.rcstext.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaPlayer
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.VoiceReader
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import app.rcstext.utils.clockTime
import app.rcstext.utils.copyText
import java.io.File

/** Plays a voice memo or other sound, and writes out what is said in it. */
fun Activity.playAudio(attachment: Attachment) {
    val palette = currentPalette()
    val file = File(mediaFolder(this), attachment.path)
    val player = runCatching { MediaPlayer().apply { setDataSource(file.path); prepare() } }.getOrNull() ?: return openElsewhere(attachment)
    val reader = VoiceReader(this)
    val time = label("", 13, palette.dimText)
    val words = label(attachment.spokenText, 16, palette.text).apply { setTextIsSelectable(true); visibility = if (text.isEmpty()) View.GONE else View.VISIBLE; setPadding(0, dp(12), 0, 0) }
    val bar = SeekBar(this).apply {
        max = player.duration
        progressTintList = ColorStateList.valueOf(palette.highlight)
        thumbTintList = progressTintList
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, position: Int, isByUser: Boolean) {
                time.text = "${clockTime(position)} of ${clockTime(player.duration)}"
                if (isByUser) player.seekTo(position)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }
    time.text = "${clockTime(0)} of ${clockTime(player.duration)}"
    lateinit var follow: Runnable
    val button = iconButton(R.drawable.ic_play, "Play", palette.onAccent) {}.apply { imageTintList = null; setPadding(0, 0, 0, 0) }
    fun showState() {
        button.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        button.contentDescription = if (player.isPlaying) "Pause" else "Play"
        bar.removeCallbacks(follow)
        if (player.isPlaying) bar.post(follow)
    }
    follow = Runnable { bar.progress = player.currentPosition; if (player.isPlaying) bar.postDelayed(follow, 60) }
    button.setOnClickListener { if (player.isPlaying) player.pause() else player.start(); showState() }
    player.setOnCompletionListener { bar.progress = 0; player.seekTo(0); showState() }

    val write = label("Write it out", 15, palette.highlight).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(12), dp(12), dp(12)); background = rippleRow(palette) }
    fun showWritten(text: String) {
        words.text = text
        words.visibility = View.VISIBLE
        write.text = "Copy the text"
        write.setOnClickListener { copyText(text); showToast("Copied") }
    }
    if (attachment.spokenText.isNotEmpty()) showWritten(attachment.spokenText)
    else write.setOnClickListener {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showToast("Android wants the microphone allowed for this. Then tap again.")
            return@setOnClickListener requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
        }
        write.isEnabled = false
        write.text = "Listening\u2026"
        reader.read(file) { result ->
            write.isEnabled = true
            when (result) {
                is VoiceReader.Result.Words -> { if (attachment.messageId.isNotEmpty()) app.repository.saveSpokenText(attachment, result.text); showWritten(result.text) }
                is VoiceReader.Result.Problem -> { write.text = "Try again"; words.text = result.explanation; words.visibility = View.VISIBLE }
            }
        }
    }
    val content = column().apply {
        setPadding(dp(20), 0, dp(20), dp(4))
        addView(row().apply {
            addView(button, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(column().apply { addView(bar, LinearLayout.LayoutParams(MATCH, WRAP)); addView(time.apply { setPadding(dp(16), 0, 0, 0) }) }, stretch())
        })
        addView(words, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(write, LinearLayout.LayoutParams(MATCH, WRAP))
    }
    showDialog(attachment.name.ifEmpty { "Audio" }, android.widget.ScrollView(this).apply { addView(content) }, cancelText = "CLOSE")
        .setOnDismissListener { bar.removeCallbacks(follow); player.release(); reader.cancel() }
}

const val MICROPHONE_REQUEST = 71
