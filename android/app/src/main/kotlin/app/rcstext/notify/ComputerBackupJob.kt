package app.rcstext.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import app.rcstext.app
import app.rcstext.data.ComputerResult
import app.rcstext.data.HomeComputer
import app.rcstext.ui.BackupActivity
import app.rcstext.utils.EventLog
import kotlin.concurrent.thread

/**
 * Brings the copy on the home computer up to date: once a day, on Wi-Fi unless the computer can be reached from anywhere, or right when the user asks. The second kind may run
 * for hours with the app closed, and shows a notification meanwhile.
 */
class ComputerBackupJob : JobService() {
    private class Run(val jobId: Int) { @Volatile var isStopped = false }

    @Volatile private var run: Run? = null

    override fun onStartJob(job: JobParameters): Boolean {
        val settings = app.settings
        val computer = settings.homeComputer ?: return false
        val isAsked = job.jobId == NOW
        if (isAsked) showInNotification(job, 0, 0) // Android wants one at once, even when it ends right away
        if (!isAsked && System.currentTimeMillis() - settings.lastComputerBackupAt < EVERY_MS || !BackupActivity.claim()) return false
        val current = Run(job.jobId).also { run = it }
        report(0 to 0)
        thread {
            val result = try { backUp(computer, current, job, isAsked) } finally { BackupActivity.release() }
            EventLog.add("home computer backup: $result")
            settings.noteComputerBackup(result)
            if (result == ComputerResult.DONE) app.notifier.hideBackupProblem()
            else if (isAsked && result != ComputerResult.STOPPED || isWorthTelling(result, settings.lastComputerBackupAt, System.currentTimeMillis())) app.notifier.showComputerProblem(result.problem)
            report(null)
            if (!current.isStopped) jobFinished(job, false) // the daily one has its next turn in a few hours
        }
        return true
    }

    private fun backUp(computer: HomeComputer, current: Run, job: JobParameters, isAsked: Boolean): ComputerResult {
        var shownAt = 0L
        return app.repository.writeToComputer(computer, { current.isStopped }) { done, total ->
            val now = System.currentTimeMillis()
            if (now - shownAt > SHOW_EVERY_MS || done == total) {
                shownAt = now
                report(done to total)
                if (isAsked && !current.isStopped) showInNotification(job, done, total)
            }
        }
    }

    private fun showInNotification(job: JobParameters, done: Int, total: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            setNotification(job, NOTIFICATION, app.notifier.computerProgress(done, total), JOB_END_NOTIFICATION_POLICY_REMOVE)
    }

    /** The network went, or time is up. True: go on from there when it can. */
    override fun onStopJob(job: JobParameters): Boolean {
        run?.takeIf { it.jobId == job.jobId }?.isStopped = true
        return job.stopReason != JobParameters.STOP_REASON_USER
    }

    companion object {
        private const val DAILY = 6
        private const val NOW = 7
        private const val NOTIFICATION = 8
        private const val SHOW_EVERY_MS = 1000L
        private const val EVERY_MS = 20 * 3_600_000L
        private const val PATIENCE_MS = 3 * 86_400_000L

        /** Files on the computer and files in all, 0 of 0 at the start. Null when none is running. */
        @Volatile var progress: Pair<Int, Int>? = null
            private set
        /** For the page that shows it, if it is open. Called on any thread. */
        @Volatile var onProgress: (() -> Unit)? = null

        private fun report(now: Pair<Int, Int>?) { progress = now; onProgress?.invoke() }

        /** Charging somewhere else, or with the computer off, is normal for a few days. */
        fun isWorthTelling(result: ComputerResult, lastBackupAt: Long, now: Long): Boolean = when (result) {
            ComputerResult.DONE, ComputerResult.STOPPED -> false
            ComputerResult.NOT_PAIRED, ComputerResult.FULL -> true
            else -> lastBackupAt > 0 && now - lastBackupAt > PATIENCE_MS
        }

        private fun builder(context: Context, id: Int) = JobInfo.Builder(id, ComponentName(context, ComputerBackupJob::class.java))

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (context.app.settings.homeComputer == null) { scheduler.cancel(NOW); return scheduler.cancel(DAILY) }
            val network = if (context.app.settings.homeComputer?.outside.isNullOrEmpty()) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_NOT_ROAMING
            @Suppress("DEPRECATION") // still says what was asked for
            if (scheduler.getPendingJob(DAILY)?.let { !it.isRequireCharging && it.networkType == network } == true) return // before 0.39 it waited for the charger too
            scheduler.schedule(
                builder(context, DAILY).setPeriodic(4 * 3_600_000L).setRequiresBatteryNotLow(true)
                    .setRequiredNetworkType(network).setPersisted(true).build(),
            )
        }

        /** Only while the app is on the screen: Android doesn't allow it otherwise. */
        fun runNow(context: Context) {
            val job = builder(context, NOW).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) job.setUserInitiated(true)
            context.getSystemService(JobScheduler::class.java).schedule(job.build())
        }
    }
}
