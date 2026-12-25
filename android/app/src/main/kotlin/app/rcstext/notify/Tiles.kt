package app.rcstext.notify

import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.rcstext.R
import app.rcstext.app
import app.rcstext.ui.NewChatActivity
import app.rcstext.utils.clockLabel

/** In the panel that is pulled down from the top. */
class NewMessageTile : TileService() {
    override fun onStartListening() { qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() } }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    override fun onClick() = unlockAndRun {
        val target = Intent(this, NewChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startActivityAndCollapse(PendingIntent.getActivity(this, 0, target, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        else startActivityAndCollapse(target)
    }
}

/** Turns the sound of all alerts off until the end of the quiet hours, or on again during them. */
class QuietTile : TileService() {
    override fun onStartListening() = show()
    override fun onClick() { app.settings.toggleQuiet(); show() }

    private fun show() {
        val settings = app.settings
        val isQuiet = settings.isQuietNow()
        qsTile?.apply {
            state = if (isQuiet) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = if (isQuiet) "Until ${clockLabel(settings.quietEnd)}" else "Off"
            updateTile()
        }
    }
}

/** Android asks the user itself. */
fun Activity.offerTile(tile: Class<out TileService>, name: String, icon: Int, onAnswer: (String) -> Unit) =
    getSystemService(StatusBarManager::class.java).requestAddTileService(ComponentName(this, tile), name, Icon.createWithResource(this, icon), mainExecutor) { answer ->
        when (answer) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> onAnswer("Added")
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> onAnswer("It's there already")
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
            else -> onAnswer("Pull down the panel and add it with the pencil")
        }
    }
