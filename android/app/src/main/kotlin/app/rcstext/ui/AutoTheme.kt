package app.rcstext.ui

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.rcstext.app
import app.rcstext.notify.ChatsWidget
import app.rcstext.utils.clockLabel
import app.rcstext.utils.isNight
import app.rcstext.utils.minutesNow
import java.time.LocalTime

/** Stored by position. */
enum class AutoTheme(val label: String) { OFF("Off"), ANDROID("With Android's dark mode"), HOURS("At set times") }

/**
 * Switches between the day and the night theme before a screen is drawn. Screens already open notice the change by
 * AppSettings.version.
 */
object DayAndNight : Application.ActivityLifecycleCallbacks {
    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = follow(activity)
    override fun onActivityPreStarted(activity: Activity) = follow(activity)

    private fun follow(activity: Activity) {
        activity.app.settings.followTime()
        if (activity.app.settings.followDayAndNight(activity.resources.configuration) || activity.app.settings.followWallpaper(activity)) ChatsWidget.refresh(activity) }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

private fun AppSettings.isNightNow(configuration: Configuration): Boolean = when (autoTheme) {
    AutoTheme.OFF -> isNightThemeInUse
    AutoTheme.ANDROID -> configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    AutoTheme.HOURS -> isNight(minutesNow(), nightStart, nightEnd)
}

/** Colors changed by hand belong to the theme in use, so they are still there the next day. True when it switched. */
fun AppSettings.followDayAndNight(configuration: Configuration): Boolean {
    val isNight = isNightNow(configuration)
    if (isNight == isNightThemeInUse) return false
    keepThemeInUse(palette(configuration))
    isNightThemeInUse = isNight
    useTheme(dayOrNightTheme(isNight))
    return true
}

private fun AppSettings.keepThemeInUse(palette: Palette) {
    val stored = dayOrNightTheme(isNightThemeInUse)
    val shown = currentTheme(stored.name, palette)
    if (shown != stored) setDayOrNightTheme(isNightThemeInUse, shown.copy(name = (LookTheme.ALL + ownThemes).firstOrNull { it.copy(name = "") == shown.copy(name = "") }?.name ?: "Yours"))
}

/** The look in use now becomes the day's or the night's, depending on how light it is. */
fun AppSettings.startDayAndNight(way: AutoTheme, palette: Palette) {
    if (autoTheme == AutoTheme.OFF && way != AutoTheme.OFF) isNightThemeInUse = !palette.isLight
    if (way != AutoTheme.OFF) { keepThemeInUse(palette); wallpaperTheme = null }
    autoTheme = way
}

fun Activity.dayAndNightRows(page: SettingsPage) {
    val settings = app.settings
    val palette = currentPalette()
    page.choice("Day and Night", AutoTheme.entries, settings.autoTheme, { it.label }, "One theme for the day, another for the night.", shortName = { if (it == AutoTheme.OFF) "Off" else "On" }) {
        settings.startDayAndNight(it, palette)
    }
    if (settings.autoTheme == AutoTheme.OFF) return
    listOf(false to "Day Theme", true to "Night Theme").forEach { (isNight, title) ->
        val isInUse = isNight == settings.isNightThemeInUse
        page.row(title, settings.dayOrNightTheme(isNight).name, if (isInUse) "In use now. Colors you change go into it." else "") {
            choosePreviewed(title, settings.ownThemes + LookTheme.ALL, settings.dayOrNightTheme(isNight), { themeSample(it) }) { theme ->
                settings.setDayOrNightTheme(isNight, theme)
                if (isInUse) settings.useTheme(theme)
                recreate()
            }
        }
    }
    if (settings.autoTheme != AutoTheme.HOURS) return
    page.row("Night Starts", clockLabel(settings.nightStart)) { chooseClock("Night Starts", settings.nightStart) { settings.nightStart = it; recreate() } }
    page.row("Night Ends", clockLabel(settings.nightEnd)) { chooseClock("Night Ends", settings.nightEnd) { settings.nightEnd = it; recreate() } }
}

private fun Activity.themeSample(theme: LookTheme): View {
    val look = app.settings.paletteOf(theme)
    return row().apply {
        background = roundedShape(look.background, dp(10).toFloat()).apply { setStroke(dp(1), 0x66808080) }
        setPadding(dp(12), dp(10), dp(12), dp(10))
        listOf(look.accent, look.highlight).forEach { addView(View(context).apply { background = ovalShape(it) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) }) }
        addView(label(theme.name, 16, look.text).apply { setPadding(dp(8), 0, 0, 0) })
    }
}

/** A time of day, in minutes since midnight. */
fun Activity.chooseClock(title: String, current: Int, onChosen: (Int) -> Unit) {
    val palette = currentPalette()
    fun wheel(names: List<String>, first: Int) = WheelPicker(this, palette, names, first) {}
    val wheels = listOf(wheel(List(12) { if (it == 0) "12" else "$it" }, current / 60 % 12), wheel(List(60) { "%02d".format(it) }, current % 60), wheel(listOf("AM", "PM"), current / 720))
    val content = FrameLayout(this).apply {
        setPadding(dp(14), 0, dp(14), dp(8))
        addView(View(context).apply { background = roundedShape(palette.surface, dp(10).toFloat()) }, FrameLayout.LayoutParams(MATCH, dp(WheelPicker.ROW_DP), Gravity.CENTER))
        addView(row().apply { wheels.forEach { addView(it, LinearLayout.LayoutParams(0, dp(WheelPicker.ROW_DP * WheelPicker.ROWS), 1f)) } })
    }
    showDialog(title, content) { onChosen((wheels[2].chosen * 12 + wheels[0].chosen) * 60 + wheels[1].chosen) }
}
