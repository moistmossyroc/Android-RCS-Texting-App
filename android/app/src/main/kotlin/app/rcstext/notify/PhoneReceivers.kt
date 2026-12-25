package app.rcstext.notify

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import app.rcstext.app
import app.rcstext.utils.EventLog

/**
 * Hears of every SMS from the phone itself, so they arrive whichever app is the default one and whether Google Messages
 * works or not. Only Android may send this, see the manifest.
 */
open class IncomingSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        context.app.repository.onPhoneMessage()
        PhoneCheckJob.schedule(context)
        Handler(Looper.getMainLooper()).postDelayed(pending::finish, KEEP_ALIVE_MS)
    }

    private companion object { const val KEEP_ALIVE_MS = 9_000L }
}

/** The same for MMS. A class of its own, because Android guards it with another permission. */
class IncomingMmsReceiver : IncomingSmsReceiver()

/** Hears whether what we sent through the phone went out. */
class SentByPhoneReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_MESSAGE) ?: return
        val isOkay = resultCode == Activity.RESULT_OK
        EventLog.add(if (isOkay) "sent by the phone" else "the phone couldn't send: $resultCode")
        context.app.repository.onSentByPhone(id, isOkay, isLast = intent.getBooleanExtra(EXTRA_IS_LAST, true))
    }

    companion object {
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_IS_LAST = "is_last"
    }
}

/** An MMS is only announced at first. By now the default app has fetched it. */
class PhoneCheckJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
        app.repository.onPhoneMessage()
        Handler(Looper.getMainLooper()).postDelayed({ jobFinished(job, false) }, 10_000)
        return true
    }

    override fun onStopJob(job: JobParameters) = false

    companion object {
        fun schedule(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(2, ComponentName(context, PhoneCheckJob::class.java)).setMinimumLatency(25_000).setOverrideDeadline(60_000).build(),
            )
        }
    }
}
