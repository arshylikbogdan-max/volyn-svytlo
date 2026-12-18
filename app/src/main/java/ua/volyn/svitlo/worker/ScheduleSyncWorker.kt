package ua.volyn.svitlo.worker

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
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.notifications.NotificationHelper
import ua.volyn.svitlo.tile.SvitloTileService
import ua.volyn.svitlo.widget.WidgetUpdateManager
import java.util.concurrent.TimeUnit

class ScheduleSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = ScheduleRepository(applicationContext)
        val settings = repo.loadSettings()
        val fetchOutcome = repo.fetchLatestSchedule()

        val fetched = fetchOutcome.getOrNull()
        val schedule = fetched?.schedule ?: repo.loadCachedSchedule()
        val changed = fetched?.changed == true
        val diffSummary = fetched?.diffSummary

        if (changed && settings.notifyOnUpdate &&
            !ScheduleCalculator.isQuietTime(ScheduleCalculator.nowKyiv(), settings)
        ) {
            val bodyText = if (!diffSummary.isNullOrBlank()) {
                diffSummary
            } else if (schedule.tomorrow.available) {
                "Доступний оновлений графік (включно з даними на завтра)."
            } else {
                "Волиньобленерго оновило графік відключень на сьогодні."
            }
            NotificationHelper.showNotification(
                context = applicationContext,
                channelId = NotificationHelper.CHANNEL_UPDATES,
                title = "🔄 Графік відключень оновлено",
                body = bodyText,
                notificationId = 1001
            )
        }

        NotificationHelper.scheduleUpcomingAlarms(applicationContext, schedule, settings)
        NotificationHelper.updatePersistentNotification(applicationContext, schedule, settings)
        NotificationHelper.checkProactiveBatteryWarning(applicationContext, schedule, settings, repo)
        WidgetUpdateManager.updateAllWidgets(applicationContext)
        SvitloTileService.requestTileUpdate(applicationContext)

        return if (fetchOutcome.isSuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "volyn_svitlo_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "volyn_svitlo_immediate_sync"

        fun enqueuePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<ScheduleSyncWorker>(
                15, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<ScheduleSyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
