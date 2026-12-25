package app.rcstext.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.rcstext.app
import app.rcstext.data.FolderBackupResult
import app.rcstext.ui.BackupActivity
import app.rcstext.utils.EventLog
import kotlin.concurrent.thread

/** Backs up to the chosen folder once a day, while the phone charges. */
class BackupJob : JobService() {
    @Volatile private var isStopped = false

    override fun onStartJob(job: JobParameters): Boolean {
        val settings = app.settings
        val folder = settings.backupFolder ?: return false
        if (System.currentTimeMillis() - settings.lastFolderBackupAt < EVERY_MS || !BackupActivity.claim()) return false
        thread {
            val result = try { app.repository.writeToFolder(folder, { isStopped }) { _, _ -> } } finally { BackupActivity.release() }
            EventLog.add("daily backup: $result")
            settings.noteFolderBackup(result)
            if (result == FolderBackupResult.FAILED) app.notifier.showBackupProblem() else app.notifier.hideBackupProblem()
            if (!isStopped) jobFinished(job, result == FolderBackupResult.FAILED)
        }
        return true
    }

    /** Android ends a job after some minutes. What is left is copied the next time. */
    override fun onStopJob(job: JobParameters): Boolean { isStopped = true; return true }

    companion object {
        private const val ID = 3
        private const val EVERY_MS = 20 * 3_600_000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (context.app.settings.backupFolder == null) return scheduler.cancel(ID)
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(JobInfo.Builder(ID, ComponentName(context, BackupJob::class.java)).setPeriodic(6 * 3_600_000L).setRequiresCharging(true).setPersisted(true).build())
        }
    }
}
