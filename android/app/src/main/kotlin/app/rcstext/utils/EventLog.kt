package app.rcstext.utils

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Timings and errors, made to be shared. Never pass message text, names or numbers. */
object EventLog {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()

    @Synchronized fun add(line: String) {
        Log.i("rcstext", line) // readable over USB: adb logcat -s rcstext
        lines.addLast(SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date()) + "  " + line)
        if (lines.size > MAX_LINES) lines.removeFirst()
    }

    /** Logs what failed and where. Leaves out the error's message, which could quote stored data. */
    inline fun catching(activity: String, block: () -> Unit) {
        runCatching(block).onFailure { addError(activity, it) }
    }

    fun addError(activity: String, error: Throwable) = add(
        "ERROR $activity: ${error.javaClass.simpleName} at " +
            error.stackTrace.take(8).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" },
    )

    @Synchronized fun text(): String = lines.joinToString("\n")
}
