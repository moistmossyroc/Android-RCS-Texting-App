package app.rcstext.notify

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import app.rcstext.R

/** Soft pops. They stay quiet while the phone is on silent or vibrate. */
fun playSentSound(context: Context) = play(context, R.raw.sent)
fun playReceivedSound(context: Context) = play(context, R.raw.received)

private fun play(context: Context, sound: Int) {
    val audio = context.getSystemService(AudioManager::class.java)
    if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    MediaPlayer.create(context, sound, attributes, audio.generateAudioSessionId())?.apply {
        setOnCompletionListener { it.release() }
        start()
    }
}
