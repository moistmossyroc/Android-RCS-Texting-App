package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.utils.readableTextColor

/** Ready-made looks and the user's own. Each card is drawn in the theme it stands for. */
class ThemesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = currentPalette()
        val settings = app.settings
        val current = settings.currentTheme("", palette)
        val grid = column().apply { setPadding(dp(10), dp(10), dp(10), dp(24)) }
        val fromWallpaper = themeFromWallpaper(palette.isLight)
        (listOf(fromWallpaper) + settings.ownThemes + LookTheme.ALL).chunked(2).forEach { pair ->
            grid.addView(row().apply {
                pair.forEach { theme -> addView(card(theme, isOwn = theme in settings.ownThemes, isFromWallpaper = theme === fromWallpaper, isCurrent = theme.copy(name = "") == current), cardSize()) }
                if (pair.size == 1) addView(View(context), cardSize())
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val toolbar = pageToolbar(palette, "Themes", BarAction(R.drawable.ic_done, "Save this look", ::saveCurrent))
        setScreen(palette, toolbar, ScrollView(this).apply { id = R.id.settings_scroll; addView(grid) })
    }

    private fun cardSize() = LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }

    private fun card(theme: LookTheme, isOwn: Boolean, isFromWallpaper: Boolean, isCurrent: Boolean): View = column().apply {
        val look = app.settings.paletteOf(theme)
        val received = theme.received.takeIf { it != 0 } ?: look.accent
        val sent = theme.sent.takeIf { it != 0 } ?: defaultSentColor(look)
        val colors = BubbleColors(received, sent, readableTextColor(received), readableTextColor(sent))
        val shape = app.settings.bubbleShape
        background = roundedShape(look.background, dp(14).toFloat()).apply { setStroke(dp(if (isCurrent) 3 else 1), if (isCurrent) currentPalette().highlight else 0x66808080) }
        clipToOutline = true
        contentDescription = theme.name + if (isCurrent) ", in use" else ""
        addView(label(theme.name, 15, look.onAccent, singleLine = true).apply { background = barBackground(look.accent, look.background); setPadding(dp(12), dp(9), dp(12), dp(9)) }, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(column().apply {
            setPadding(dp(8), dp(9), dp(8), dp(9))
            addView(previewBubble("Lunch?", 13, colors, shape, true), LinearLayout.LayoutParams(WRAP, WRAP))
            addView(previewBubble("On my way", 13, colors, shape, false), LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END; topMargin = dp(5) })
            addView(label(if (isFromWallpaper) "Follows your phone" else if (isOwn) "Yours, hold to delete" else "Second color", 12, look.highlight).apply { setPadding(dp(6), dp(7), 0, 0) })
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        setOnClickListener {
            app.settings.useTheme(theme)
            app.settings.wallpaperTheme = theme.takeIf { isFromWallpaper && app.settings.autoTheme == AutoTheme.OFF }
            recreate()
        }
        if (isOwn) setOnLongClickListener {
            confirm("Delete this theme?", "${theme.name} is removed from this list. The colors in use stay.", "Delete") { app.settings.ownThemes -= theme; recreate() }
            true
        }
    }

    private fun saveCurrent() = askText("Name for this look", "") { name ->
        if (name.isEmpty()) return@askText showToast("Give it a name first")
        app.settings.ownThemes = listOf(app.settings.currentTheme(name, currentPalette())) + app.settings.ownThemes.filter { it.name != name }
        recreate()
    }
}
