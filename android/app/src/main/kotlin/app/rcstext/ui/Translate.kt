package app.rcstext.ui

import android.app.Activity
import android.widget.ScrollView
import app.rcstext.app
import app.rcstext.data.Languages
import app.rcstext.data.languageName
import app.rcstext.utils.EventLog
import app.rcstext.utils.copyText
import java.util.Locale
import kotlin.concurrent.thread

private fun Activity.wantedLanguage(): String = app.settings.translateTo.ifEmpty { Locale.getDefault().language }

/** [work] runs on a thread of its own, [onDone] back here with its result, or null when it failed. */
private fun <T : Any> Activity.inBackground(what: String, work: () -> T, onDone: (T?) -> Unit) {
    thread {
        val result = runCatching(work).onFailure { EventLog.addError(what, it) }.getOrNull()
        runOnUiThread { if (!isDestroyed) onDone(result) }
    }
}

private class Found(val from: String?, val missing: List<String>)

/** Shows [text] in the user's language. Asks before the first download of a language. */
fun Activity.translate(text: String) {
    val to = wantedLanguage()
    inBackground("looking at a language", {
        val languages = Languages(this)
        val from = languages.translatable(languages.languageOf(text))
        Found(from, if (from == null || from == to) emptyList() else listOf(from, to) - languages.downloaded() - ENGLISH)
    }) { found ->
        val from = found?.from
        when {
            found == null -> showToast("Translating didn't work")
            from == null -> chooseLanguage("Which language is it?", "") { chosen -> translateFrom(text, chosen, to, listOf(chosen, to) - ENGLISH) }
            from == to -> showToast("Already in ${languageName(to)}", "OTHER", { chooseLanguage("Translate to", "") { app.settings.translateTo = it; translate(text) } })
            else -> translateFrom(text, from, to, found.missing)
        }
    }
}

private fun Activity.translateFrom(text: String, from: String, to: String, missing: List<String>) {
    if (from == to) return showToast("That's the same language")
    inBackground("looking for languages", { missing - Languages(this).downloaded() }) { needed ->
        if (needed.isNullOrEmpty()) return@inBackground showTranslation(text, from, to)
        val names = needed.joinToString(" and ", transform = ::languageName)
        confirm("Download $names?", "About ${30 * needed.size} MB from Google, once. From then on it is translated on this phone, and what you translate never leaves it.", "Download") {
            showToast("Downloading $names")
            inBackground("downloading a language", { Languages(this).run { needed.forEach(::download) } }) { done ->
                if (done == null) showToast("The download didn't work. Is there internet?") else showTranslation(text, from, to)
            }
        }
    }
}

private fun Activity.showTranslation(text: String, from: String, to: String) = inBackground("translating", { Languages(this).translate(text, from, to) }) { translated ->
    if (translated == null) return@inBackground showToast("Translating didn't work")
    val palette = currentPalette()
    val page = column().apply {
        setPadding(dp(20), 0, dp(20), dp(8))
        addView(label(translated, 18, palette.text).apply { setTextIsSelectable(true) })
        addView(label(text, 14, palette.dimText).apply { setPadding(0, dp(14), 0, 0) })
    }
    showDialog("${languageName(from)} to ${languageName(to)}", ScrollView(this).apply { addView(page) }, okayText = "COPY", cancelText = "CLOSE") { copyText(translated); showToast("Copied") }
}

fun Activity.chooseLanguage(title: String, current: String, onChosen: (String) -> Unit) =
    inBackground("listing languages", { Languages(this).all.sortedBy(::languageName) }) { all ->
        if (all != null) choose(title, all.map(::languageName), all.indexOf(current)) { onChosen(all[it]) }
    }

fun Activity.translationRows(page: SettingsPage) {
    page.row("Translate To", languageName(wantedLanguage()), "For Translate behind a message. It happens on this phone.") {
        chooseLanguage("Translate to", wantedLanguage()) { app.settings.translateTo = it; recreate() }
    }
    page.row("Downloaded Languages", summary = "About 30 MB each. Tap to delete one.") {
        inBackground("listing languages", { (Languages(this).downloaded() - ENGLISH).sortedBy(::languageName) }) { languages ->
            if (languages.isNullOrEmpty()) return@inBackground showToast("None yet")
            choose("Delete a language", languages.map(::languageName), -1) { index ->
                inBackground("deleting a language", { Languages(this).remove(languages[index]) }) { showToast(if (it == null) "That didn't work" else "Deleted") }
            }
        }
    }
}

/** Part of the kit itself. */
private const val ENGLISH = "en"
