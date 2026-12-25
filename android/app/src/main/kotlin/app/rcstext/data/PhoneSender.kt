package app.rcstext.data

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import app.rcstext.notify.SentByPhoneReceiver
import app.rcstext.utils.MmsPart
import app.rcstext.utils.writeMms
import java.io.File
import java.util.UUID

/**
 * Sends SMS and MMS through the phone itself, for when Google Messages can't. Android files what was sent with the phone's
 * other messages, from where HistoryImporter picks it up. [SentByPhoneReceiver] hears how it went.
 */
class PhoneSender(private val context: Context) {
    private val folder = File(context.cacheDir, "mms")

    fun canSend(): Boolean = context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** For the log: Android shows one SMS switch, but reading and sending are allowed separately. */
    fun describePermission(): String {
        fun state(permission: String) = if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) "yes" else "no"
        val exempt = runCatching { context.packageManager.getWhitelistedRestrictedPermissions(context.packageName, PackageManager.FLAG_PERMISSION_WHITELIST_INSTALLER) }.getOrNull()
        val installer = when { exempt == null -> "unknown"; Manifest.permission.SEND_SMS in exempt -> "yes"; else -> "no" }
        return "read ${state(Manifest.permission.READ_SMS)}, send ${state(Manifest.permission.SEND_SMS)}, receive ${state(Manifest.permission.RECEIVE_SMS)}, installer allows sending $installer"
    }

    private fun manager(simId: Int): SmsManager = context.getSystemService(SmsManager::class.java).let { if (simId > 0) it.createForSubscriptionId(simId) else it }

    fun sendSms(messageId: String, address: String, text: String, simId: Int) {
        val manager = manager(simId)
        val parts = manager.divideMessage(text)
        val results = ArrayList(parts.indices.map { resultIntent(messageId, it, isLast = it == parts.lastIndex) })
        manager.sendMultipartTextMessage(address, null, parts, results, null)
    }

    /** The largest MMS the carrier takes, a little less to leave room for the headers. */
    fun largestMms(simId: Int): Long {
        val limit = manager(simId).carrierConfigValues?.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE) ?: 0
        return (if (limit > 0) limit else USUAL_MMS_LIMIT) * 95L / 100
    }

    fun sendMms(messageId: String, addresses: List<String>, parts: List<MmsPart>, simId: Int) {
        val file = File(folder.apply { mkdirs() }, "$messageId.pdu")
        file.writeBytes(writeMms("T" + UUID.randomUUID().toString().take(8), addresses, parts))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        PHONE_PACKAGES.forEach { runCatching { context.grantUriPermission(it, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        manager(simId).sendMultimediaMessage(context, uri, null, null, resultIntent(messageId, 0, isLast = true))
    }

    fun cleanUp(messageId: String) { File(folder, "$messageId.pdu").delete() }

    private fun resultIntent(messageId: String, part: Int, isLast: Boolean): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, SentByPhoneReceiver::class.java).setData(Uri.fromParts("sent", "$messageId/$part", null))
            .putExtra(SentByPhoneReceiver.EXTRA_MESSAGE, messageId).putExtra(SentByPhoneReceiver.EXTRA_IS_LAST, isLast),
        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val USUAL_MMS_LIMIT = 300 * 1024
        val PHONE_PACKAGES = listOf("com.android.phone", "com.android.mms.service")
    }
}
