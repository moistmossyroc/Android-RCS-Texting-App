package app.rcstext.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import app.rcstext.R

/** Each is an activity-alias in the manifest, and exactly one is on. Android remembers which, also through updates. */
enum class AppIcon(val label: String, private val alias: String, val picture: Int) {
    MOSSY("Mossy rock", "ConversationListActivity", R.mipmap.ic_launcher),
    THEMED("Your phone's colors", "ThemedIcon", R.drawable.icon_themed),
    GREEN("Green", "GreenIcon", R.drawable.icon_green),
    BLUE("Blue", "BlueIcon", R.drawable.icon_blue),
    TEAL("Teal", "TealIcon", R.drawable.icon_teal),
    PURPLE("Purple", "PurpleIcon", R.drawable.icon_purple),
    PINK("Pink", "PinkIcon", R.drawable.icon_pink),
    RED("Red", "RedIcon", R.drawable.icon_red),
    GOLD("Gold", "GoldIcon", R.drawable.icon_gold),
    WHITE("White", "WhiteIcon", R.drawable.icon_white),
    BLACK("Black", "BlackIcon", R.drawable.icon_black);

    private fun component(context: Context) = ComponentName(context, "app.rcstext.ui.$alias")

    companion object {
        fun current(context: Context): AppIcon =
            entries.firstOrNull { context.packageManager.getComponentEnabledSetting(it.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED } ?: MOSSY

        /** The new one goes on first, so the app is never without an icon. */
        fun use(context: Context, icon: AppIcon) = entries.sortedByDescending { it == icon }.forEach {
            val state = if (it == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            context.packageManager.setComponentEnabledSetting(it.component(context), state, PackageManager.DONT_KILL_APP)
        }
    }
}
