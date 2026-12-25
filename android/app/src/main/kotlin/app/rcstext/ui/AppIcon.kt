package app.rcstext.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import app.rcstext.R

/** Each is an activity-alias in the manifest, and exactly one is on. Android remembers which, also through updates. */
enum class AppIcon(val label: String, private val alias: String, val picture: Int) {
    MOSSY("Mossy rock", "ConversationListActivity", R.mipmap.ic_launcher),
    THEMED("Your phone's colors", "ThemedIcon", R.mipmap.ic_launcher_themed);

    private fun component(context: Context) = ComponentName(context, "app.rcstext.ui.$alias")

    companion object {
        fun current(context: Context): AppIcon =
            if (context.packageManager.getComponentEnabledSetting(THEMED.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) THEMED else MOSSY

        /** The new one goes on first, so the app is never without an icon. */
        fun use(context: Context, icon: AppIcon) = entries.sortedByDescending { it == icon }.forEach {
            val state = if (it == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            context.packageManager.setComponentEnabledSetting(it.component(context), state, PackageManager.DONT_KILL_APP)
        }
    }
}
