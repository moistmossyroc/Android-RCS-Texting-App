package app.rcstext.notify

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rcstext.app

/** Rings when a reminder is due. After a restart the repository sets the alarm again as soon as the app runs. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = context.app.repository.showDueReminders()
    companion object { fun setAlarm(context: Context, time: Long?) = context.setAlarm(ReminderReceiver::class.java, time) }
}

/** Looks whether an RCS message has arrived by now. */
class DeliveryCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        context.app.repository.checkDelivery(onDone = pending::finish)
    }
    companion object { fun setAlarm(context: Context, time: Long?) = context.setAlarm(DeliveryCheckReceiver::class.java, time) }
}

/** Rings an alert again that is still in the drawer. The alert itself is what is remembered, so nothing about it is stored. */
class AlertRepeatReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        val left = intent.getIntExtra(EXTRA_LEFT, 0)
        val postedAt = intent.getLongExtra(EXTRA_POSTED, 0)
        val manager = context.getSystemService(NotificationManager::class.java)
        val alert = manager.activeNotifications.firstOrNull { it.id == id && it.tag == null }?.notification ?: return
        if (alert.extras.getLong(EXTRA_POSTED) != postedAt) return // a newer message in the same chat repeats by itself
        manager.notify(id, alert)
        if (left > 1) schedule(context, id, postedAt, left - 1)
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_LEFT = "left"
        /** Also in the alert, to tell it from a later one with the same id. */
        const val EXTRA_POSTED = "app.rcstext.POSTED"

        fun schedule(context: Context, id: Int, postedAt: Long, times: Int) {
            val target = Intent(context, AlertRepeatReceiver::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_LEFT, times).putExtra(EXTRA_POSTED, postedAt)
            val pending = PendingIntent.getBroadcast(context, id, target, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(AlarmManager::class.java)
                .setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + context.app.settings.alertRepeatMinutes * 60_000L, pending)
        }
    }
}

/** One alarm for each kind of receiver. Null takes it away. */
private fun Context.setAlarm(receiver: Class<out BroadcastReceiver>, time: Long?) {
    val alarms = getSystemService(AlarmManager::class.java)
    val intent = PendingIntent.getBroadcast(this, 0, Intent(this, receiver), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    if (time == null) alarms.cancel(intent) else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent)
}
