package app.rcstext.ui

import android.app.Activity
import android.widget.ScrollView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.utils.ChatFilter

/** Hands over the new folder's name, or tells what is wrong with it. */
fun Activity.askFolderName(title: String, current: String, onDone: (String) -> Unit) = askText(title, current) { typed ->
    val name = typed.replace('\n', ' ').trim().take(24)
    val taken = (app.settings.folders + ChatFilter.Kind.entries.map { it.label }).filter { it != current }
    when {
        name.isEmpty() || name == current -> Unit
        taken.any { it.equals(name, ignoreCase = true) } -> showToast("There is one with that name")
        else -> onDone(name)
    }
}

fun Activity.addFolder(onDone: (String) -> Unit) = askFolderName("New folder", "") { name -> app.settings.folders += name; onDone(name) }

/** One switch for every folder. A chat can be in several. */
fun Activity.chooseFolders(chats: List<Conversation>, onDone: () -> Unit) {
    val palette = currentPalette()
    val ids = chats.map { it.id }
    val rows = column()
    app.settings.folders.forEach { folder ->
        val count = chats.count { folder in it.folders }
        rows.addView(checkRow(palette, folder, if (count in 1 until chats.size) "$count of ${chats.size}" else "", count == chats.size) { app.repository.setFolder(ids, folder, it) })
    }
    rows.addView(label("+  New folder", 16, palette.highlight).apply {
        setPadding(dp(20), dp(14), dp(20), dp(14))
        background = rippleRow(palette)
        setOnClickListener { addFolder { name -> app.repository.setFolder(ids, name, true); dialogs[rows]?.dismiss(); onDone() } }
    })
    dialogs[rows] = showDialog("Folders", ScrollView(this).apply { addView(rows) }, cancelText = "DONE").apply { setOnDismissListener { dialogs.remove(rows); onDone() } }
}

private val dialogs = java.util.WeakHashMap<android.view.View, android.app.Dialog>()

/** Behind holding a folder's chip. */
fun Activity.showFolderActions(folder: String, onChanged: (String?) -> Unit) = showActions(folder, listOf(
    BarAction(R.drawable.ic_new, "Rename") {
        askFolderName("Folder name", folder) { name ->
            app.repository.renameFolder(folder, name)
            app.settings.folders = app.settings.folders.map { if (it == folder) name else it }
            onChanged(name)
        }
    },
    BarAction(R.drawable.ic_delete, "Delete the folder") {
        confirm("Delete $folder?", "Only the folder goes. Its chats stay where they are.", "Delete") {
            app.repository.renameFolder(folder, null)
            app.settings.folders -= folder
            onChanged(null)
        }
    },
))
