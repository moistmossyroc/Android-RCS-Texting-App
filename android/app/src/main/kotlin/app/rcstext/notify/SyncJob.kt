package app.rcstext.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import app.rcstext.app
import app.rcstext.utils.EventLog

/**
 * New messages wake the app by their notification. This catches what comes without one, such as a message sent from
 * Google Messages itself, a few times a day.
 */
class SyncJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
        app.repository.checkHealth() // also when the pairing is gone
        app.repository.checkForMissing()
        app.repository.deleteOldCodes()
        app.repository.emptyOldTrash()
        if (!app.repository.isPaired) return false
        EventLog.add("regular check")
        app.repository.onWakeUp()
        Handler(Looper.getMainLooper()).postDelayed({ jobFinished(job, false) }, SYNC_TIME_MS)
        return true
    }

    override fun onStopJob(job: JobParameters) = false

    companion object {
        private const val ID = 1
        private const val EVERY_MS = 6 * 3_600_000L
        private const val SYNC_TIME_MS = 60_000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(JobInfo.Builder(ID, ComponentName(context, SyncJob::class.java)).setPeriodic(EVERY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }
    }
}
