package app.rcstext.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.rcstext.app
import app.rcstext.utils.EventLog
import kotlin.concurrent.thread

/** Reads the words in all pictures while the phone charges. Years of them take a few evenings at most. */
class PictureTextJob : JobService() {
    @Volatile private var isStopped = false

    override fun onStartJob(job: JobParameters): Boolean {
        if (!app.settings.readsPictures) return false
        thread {
            val count = app.repository.pictures.readSome(Int.MAX_VALUE) { isStopped }
            if (count > 0) EventLog.add("pictures read: $count")
            if (!isStopped) jobFinished(job, false)
        }
        return true
    }

    override fun onStopJob(job: JobParameters): Boolean { isStopped = true; return true }

    companion object {
        private const val ID = 5

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!context.app.settings.readsPictures) return scheduler.cancel(ID)
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(JobInfo.Builder(ID, ComponentName(context, PictureTextJob::class.java)).setPeriodic(6 * 3_600_000L).setRequiresCharging(true).setPersisted(true).build())
        }
    }
}
