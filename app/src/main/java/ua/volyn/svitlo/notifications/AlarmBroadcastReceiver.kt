package ua.volyn.svitlo.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.worker.ScheduleSyncWorker

class AlarmBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            NotificationHelper.ACTION_OUTAGE_ALARM -> {
                val repo = ScheduleRepository(context)
                val settings = repo.loadSettings()
                if (ScheduleCalculator.isQuietTime(ScheduleCalculator.nowKyiv(), settings)) {
                    return
                }
                val title = intent.getStringExtra(NotificationHelper.EXTRA_TITLE)
                    ?: "Волинь Світло"
                val body = intent.getStringExtra(NotificationHelper.EXTRA_BODY)
                    ?: "Перевірте графік відключень"
                val notifId = intent.getIntExtra(NotificationHelper.EXTRA_NOTIF_ID, 2001)

                NotificationHelper.showNotification(
                    context = context,
                    channelId = NotificationHelper.CHANNEL_ALERTS,
                    title = title,
                    body = body,
                    notificationId = notifId
                )
            }

            Intent.ACTION_BOOT_COMPLETED -> {
                val repo = ScheduleRepository(context)
                val settings = repo.loadSettings()
                val cached = repo.loadCachedSchedule()
                NotificationHelper.scheduleUpcomingAlarms(context, cached, settings)
                ScheduleSyncWorker.enqueuePeriodic(context)
            }
        }
    }
}
