package app.rcstext.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone
import app.rcstext.model.Contact
import app.rcstext.utils.EventLog
import app.rcstext.utils.normalizeAddress
import java.util.concurrent.Executors

/** The phone's own contacts, kept in memory. Read only. They only ever go to the user's own computer, once they reply from there. */
class ContactBook(private val context: Context) {
    private val thread = Executors.newSingleThreadExecutor()
    private val mainThread = Handler(Looper.getMainLooper())
    @Volatile private var byAddress: Map<String, Contact> = emptyMap()

    /** Sorted by name. Set on the main thread. */
    @Volatile var all: List<Contact> = emptyList()
        private set

    /** For a one-to-one chat, whose address key is that person's number. */
    fun find(addressKey: String): Contact? = byAddress[addressKey]

    /** False until the contacts have been read, or when we may not read them. Until then nobody counts as unknown. */
    fun isUnknown(addressKey: String): Boolean = byAddress.isNotEmpty() && addressKey.isNotEmpty() && addressKey !in byAddress

    /** [onRead] comes every time, also when nothing changed or the contacts may not be read. */
    fun refresh(onRead: () -> Unit = {}, onChanged: () -> Unit) = thread.execute {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return@execute mainThread.post(onRead).let {}
        val contacts = runCatching(::read).getOrElse { EventLog.addError("reading contacts", it); return@execute }
        // Someone saved twice should get the entry that has a picture.
        val lookup = contacts.sortedBy { it.photoUri.isNotEmpty() }.associateBy { normalizeAddress(it.address) }
        mainThread.post {
            if (contacts == all) return@post onRead()
            all = contacts
            byAddress = lookup
            EventLog.add("contacts: ${contacts.size} numbers, ${contacts.count { it.photoUri.isNotEmpty() }} with a picture")
            onChanged()
            onRead()
        }
    }

    private fun read(): List<Contact> {
        val columns = arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.NORMALIZED_NUMBER, Phone.TYPE, Phone.LABEL, Phone.PHOTO_URI)
        val contacts = ArrayList<Contact>()
        context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, Phone.SORT_KEY_PRIMARY)?.use { row ->
            while (row.moveToNext()) {
                val number = row.getString(2) ?: row.getString(1) ?: continue
                contacts += Contact(
                    name = row.getString(0) ?: number, address = number,
                    label = Phone.getTypeLabel(context.resources, row.getInt(3), row.getString(4)).toString(),
                    photoUri = row.getString(5).orEmpty(),
                    isMobile = row.getInt(3) == Phone.TYPE_MOBILE || row.getInt(3) == Phone.TYPE_WORK_MOBILE,
                )
            }
        }
        return contacts.distinctBy { it.name to normalizeAddress(it.address) }
    }
}
