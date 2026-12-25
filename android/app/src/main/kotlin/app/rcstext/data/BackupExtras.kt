package app.rcstext.data

import android.content.Context
import app.rcstext.app
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val SETTINGS = "settings.json"
private const val LOOK = "look/"
private const val PICTURES = "wallpaper" // how the names of all chat backgrounds start

private fun waiting(context: Context) = File(context.cacheDir, "restored-look")

/** Settings and chat backgrounds, next to the messages in every backup. */
internal fun writeExtras(context: Context, zip: ZipOutputStream) {
    zip.putNextEntry(ZipEntry(SETTINGS))
    zip.write(context.app.settings.exported().toByteArray())
    zip.closeEntry()
    context.filesDir.listFiles { file -> file.isFile && file.name.startsWith(PICTURES) }.orEmpty().forEach { file ->
        zip.putNextEntry(ZipEntry(LOOK + file.name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
}

/** Only put aside, because the user is asked first. False when the entry is something else. */
internal fun readExtra(context: Context, name: String, input: InputStream): Boolean {
    val fileName = File(name).name
    if (name != SETTINGS && !(name.startsWith(LOOK) && fileName.startsWith(PICTURES))) return false
    File(waiting(context).apply { mkdirs() }, fileName).outputStream().use { input.copyTo(it) }
    return true
}

fun hasRestoredLook(context: Context): Boolean = File(waiting(context), SETTINGS).exists()
fun forgetRestoredLook(context: Context) { waiting(context).deleteRecursively() }

fun useRestoredLook(context: Context) {
    val folder = waiting(context)
    folder.listFiles { file -> file.name.startsWith(PICTURES) }.orEmpty().forEach { it.copyTo(File(context.filesDir, it.name), overwrite = true) }
    context.app.settings.useExported(File(folder, SETTINGS).readText())
    forgetRestoredLook(context)
}
