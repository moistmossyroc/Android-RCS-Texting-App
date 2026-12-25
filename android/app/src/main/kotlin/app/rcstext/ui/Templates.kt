package app.rcstext.ui

import android.app.Activity
import android.text.TextUtils
import android.view.View
import app.rcstext.R
import app.rcstext.app

private fun Activity.templateLine(text: String): View = label(text, 17, currentPalette().text).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }

/** Puts a ready-made text into the message being written. */
fun Activity.chooseTemplate(onChosen: (String) -> Unit) {
    val templates = app.settings.templates
    if (templates.isEmpty()) return addTemplate { onChosen(it) }
    choosePreviewed("Templates", templates + "", null, { if (it.isEmpty()) label("Change this list", 17, currentPalette().highlight) else templateLine(it) }) {
        if (it.isEmpty()) editTemplates() else onChosen(it)
    }
}

fun Activity.editTemplates() {
    val templates = app.settings.templates
    choosePreviewed("Edit templates", listOf(-1) + templates.indices, null, { if (it < 0) label("Add a template", 17, currentPalette().highlight) else templateLine(templates[it]) }) { index ->
        if (index < 0) addTemplate { editTemplates() } else changeTemplate(index)
    }
}

private fun Activity.addTemplate(onAdded: (String) -> Unit) = askText("New template", "") { text ->
    if (text.isEmpty()) return@askText
    app.settings.templates += text
    onAdded(text)
}

private fun Activity.changeTemplate(index: Int) {
    fun save(change: MutableList<String>.() -> Unit) { app.settings.templates = app.settings.templates.toMutableList().apply(change); editTemplates() }
    showActions("Template", listOfNotNull(
        BarAction(R.drawable.ic_template, "Change text") { askText("Template", app.settings.templates[index]) { text -> save { if (text.isEmpty()) removeAt(index) else set(index, text) } } },
        BarAction(R.drawable.ic_pin, "Move to the top") { save { add(0, removeAt(index)) } }.takeIf { index > 0 },
        BarAction(R.drawable.ic_delete, "Delete") { save { removeAt(index) } },
    ))
}
