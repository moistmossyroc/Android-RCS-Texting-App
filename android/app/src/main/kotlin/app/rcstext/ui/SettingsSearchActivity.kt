package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.notify.ComputerLineService
import app.rcstext.notify.PictureTextJob
import app.rcstext.utils.countOf

private const val EXTRA_SETTING = "setting"

/** Opens the page [entry] is on, scrolled to it. */
fun Activity.openSetting(entry: CatalogEntry) = startActivity(Intent(this, entry.place.screen).putExtra(EXTRA_SETTING, entry.title))

/** Only once, so the page stays where the user scrolled when it draws itself again. */
fun Activity.takeWantedSetting(): String? = intent.getStringExtra(EXTRA_SETTING)?.also { intent.removeExtra(EXTRA_SETTING) }

class SettingsSearchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = currentPalette()
        val results = column()
        val field = searchField(palette, "Search settings") { show(results, palette, it.text.toString().trim()) }
        val content = column().apply {
            addView(field, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(12), dp(10), dp(12), dp(8)) })
            addView(ScrollView(context).apply { addView(results) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setScreen(palette, pageToolbar(palette, "Search Settings"), content)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        field.requestFocus()
    }

    private fun show(results: LinearLayout, palette: Palette, typed: String) {
        results.removeAllViews()
        val found = findSettings(typed)
        found.forEach { entry -> results.addView(foundRow(palette, entry)) }
        if (found.isEmpty() && typed.isNotEmpty()) results.addView(label("Nothing found", 15, palette.dimText).apply { setPadding(dp(16), dp(24), dp(16), 0) })
    }

    private fun foundRow(palette: Palette, entry: CatalogEntry): View = column().apply {
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = rippleRow(palette)
        addView(label(entry.title, 17, palette.text))
        addView(label(listOfNotNull(entry.place.label, entry.value?.invoke(app.settings)).joinToString("  ·  "), 14, palette.dimText))
        setOnClickListener { openSetting(entry) }
    }
}

/** Everything that isn't as it came, each with a way back. */
class ChangedSettingsActivity : Activity() {
    private var shownVersion = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shownVersion = app.settings.version
        val changed = changedSettings(app.settings, AppSettings.untouched(this))
        val page = SettingsPage(this, "Changed Settings")
        page.row(if (changed.isEmpty()) "Nothing changed yet" else countOf(changed.size, "setting") + " changed", summary = "What you set for single chats isn't listed. It is on each chat's own page.")
        changed.groupBy { it.entry.place }.forEach { (place, ofPlace) ->
            page.section(place.label)
            ofPlace.forEach { one -> page.row(one.entry.title, summary = "${one.now}\nWas ${one.before}") { offer(one) } }
        }
        if (changed.isNotEmpty()) {
            page.section("All of Them")
            page.row("Back to How It Came", summary = "Every setting above. Messages, chats and what you set for single chats stay.") {
                confirm("Put back all of them?", "${countOf(changed.size, "setting")} go back to how they were in the beginning. This can't be undone.", "Put back") { putBack(changed.map { it.entry }) }
            }
        }
        page.show()
    }

    private fun offer(one: ChangedSetting) = showActions(one.entry.title, listOf(
        BarAction(R.drawable.ic_settings, "Open") { openSetting(one.entry) },
        BarAction(R.drawable.ic_reply, "Back to ${one.before}") { putBack(listOf(one.entry)) },
    ))

    private fun putBack(entries: List<CatalogEntry>) {
        app.settings.forget(entries.flatMap { it.keys.toList() })
        // These live outside the settings and have to hear of it.
        app.notifier.applyAlertSettings(null)
        app.notifier.showQuickCompose()
        PictureTextJob.schedule(this)
        ComputerLineService.update(this)
        recreate()
    }

    override fun onStart() {
        super.onStart()
        if (shownVersion != app.settings.version) recreate()
    }
}
