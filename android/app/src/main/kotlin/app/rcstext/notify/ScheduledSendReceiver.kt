package app.rcstext.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rcstext.app

/** Wakes the app when a scheduled message is due, and after the phone restarts, which clears all alarms. */
class ScheduledSendReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { context.app.repository.sendDue() }

    companion object {
        fun setAlarm(context: Context, time: Long?) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val intent = PendingIntent.getBroadcast(
                context, 0, Intent(context, ScheduledSendReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            if (time == null) alarms.cancel(intent)
            else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent)
        }
    }
}
