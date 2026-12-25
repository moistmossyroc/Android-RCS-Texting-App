package app.rcstext.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.rcstext.app
import app.rcstext.data.ComputerResult
import app.rcstext.ui.BackupActivity
import app.rcstext.utils.EventLog
import kotlin.concurrent.thread

/** Brings the copy on the home computer up to date once a day, while the phone charges on Wi-Fi. */
class ComputerBackupJob : JobService() {
    @Volatile private var isStopped = false

    override fun onStartJob(job: JobParameters): Boolean {
        val settings = app.settings
        val computer = settings.homeComputer ?: return false
        if (System.currentTimeMillis() - settings.lastComputerBackupAt < EVERY_MS || !BackupActivity.claim()) return false
        thread {
            val result = try { app.repository.writeToComputer(computer, { isStopped }) { _, _ -> } } finally { BackupActivity.release() }
            EventLog.add("home computer backup: $result")
            settings.noteComputerBackup(result)
            if (result == ComputerResult.DONE) app.notifier.hideBackupProblem()
            else if (isWorthTelling(result, settings.lastComputerBackupAt, System.currentTimeMillis())) app.notifier.showComputerProblem(result.problem)
            if (!isStopped) jobFinished(job, false) // the next turn is in a few hours
        }
        return true
    }

    /** Android ends a job after some minutes. What is left is sent the next time. */
    override fun onStopJob(job: JobParameters): Boolean { isStopped = true; return true }

    companion object {
        private const val ID = 6
        private const val EVERY_MS = 20 * 3_600_000L
        private const val PATIENCE_MS = 3 * 86_400_000L

        /** Charging somewhere else, or with the computer off, is normal for a few days. */
        fun isWorthTelling(result: ComputerResult, lastBackupAt: Long, now: Long): Boolean = when (result) {
            ComputerResult.DONE, ComputerResult.STOPPED -> false
            ComputerResult.NOT_PAIRED, ComputerResult.FULL -> true
            else -> lastBackupAt > 0 && now - lastBackupAt > PATIENCE_MS
        }

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (context.app.settings.homeComputer == null) return scheduler.cancel(ID)
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(ID, ComponentName(context, ComputerBackupJob::class.java)).setPeriodic(4 * 3_600_000L)
                    .setRequiresCharging(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPersisted(true).build(),
            )
        }
    }
}
