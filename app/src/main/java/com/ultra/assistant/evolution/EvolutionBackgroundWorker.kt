package com.ultra.assistant.evolution

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ultra.assistant.UltraRuntime
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker executing ULTRA AI's periodic and resumable autonomous self-analysis
 * cycles safely in the background with battery and network constraints.
 */
class EvolutionBackgroundWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = UltraRuntime.autonomousDevelopmentManager(applicationContext)
        val result = runCatching {
            manager.runEvolutionCycle(proposeDraftPr = false, respectPowerGuards = true)
        }
        return if (result.isSuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "ultra_autonomous_evolution_periodic"
        private const val IMMEDIATE_WORK_NAME = "ultra_autonomous_evolution_resume"

        fun schedulePeriodic(context: Context, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<EvolutionBackgroundWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    req
                )
            }
        }

        fun enqueueResumeIfNeeded(context: Context, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
                .build()
            val req = OneTimeWorkRequestBuilder<EvolutionBackgroundWorker>()
                .setConstraints(constraints)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    IMMEDIATE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    req
                )
            }
        }
    }
}
