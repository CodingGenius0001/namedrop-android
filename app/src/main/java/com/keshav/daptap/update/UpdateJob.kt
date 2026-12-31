package com.keshav.daptap.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.keshav.daptap.DapTapApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Looks for a new DapTap with the app closed, and notifies once per version. Every 15 minutes is the most often
 * Android allows; it stretches that while the phone lies idle. Each run is one small request.
 */
class UpdateJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as DapTapApp
        work = app.scope.launch {
            val result = runCatching { app.updater.checkAndNotify() }.getOrElse { "failed (${it.javaClass.simpleName})" }
            app.engine.log("background update check: $result")
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false // the next period looks again
    }

    companion object {
        private const val ID = 4_1002
        private const val PERIOD_MS = 15 * 60_000L

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            runCatching {
                js.schedule(JobInfo.Builder(ID, ComponentName(context, UpdateJob::class.java))
                    .setPeriodic(PERIOD_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build())
            }
        }
    }
}
