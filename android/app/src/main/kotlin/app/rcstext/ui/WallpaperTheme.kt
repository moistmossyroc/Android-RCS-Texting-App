package app.rcstext.ui

import android.R.color
import android.content.Context
import app.rcstext.utils.mixColors

/** Android works these colors out from the phone's wallpaper, or from the palette picked in its settings. */
fun Context.themeFromWallpaper(isLight: Boolean): LookTheme {
    val black = 0xFF000000.toInt()
    return if (isLight) LookTheme("My Wallpaper", getColor(color.system_accent1_600), getColor(color.system_accent3_600), getColor(color.system_neutral1_50), getColor(color.system_accent1_600), getColor(color.system_accent2_100))
    else LookTheme("My Wallpaper", getColor(color.system_accent1_600), getColor(color.system_accent3_300), mixColors(getColor(color.system_neutral1_900), black, 0.45f), getColor(color.system_accent1_600), getColor(color.system_accent2_700))
}

/** Takes over new wallpaper colors. Colors changed by hand stay until the wallpaper changes. True when it did. */
fun AppSettings.followWallpaper(context: Context): Boolean {
    val used = wallpaperTheme ?: return false
    if (autoTheme != AutoTheme.OFF) return false
    val fresh = context.themeFromWallpaper(palette(context.resources.configuration).isLight)
    if (fresh == used) return false
    useTheme(fresh)
    wallpaperTheme = fresh
    return true
}
