package app.rcstext.utils

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/** [isSecret] keeps it out of Android's "copied" preview, for one-time codes. */
fun Context.copyText(text: String, isSecret: Boolean = false) {
    val clip = ClipData.newPlainText("message", text)
    if (isSecret) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
