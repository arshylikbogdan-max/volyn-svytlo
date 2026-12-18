package ua.volyn.svitlo.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.tile.SvitloTileService
import ua.volyn.svitlo.widget.WidgetUpdateManager
import ua.volyn.svitlo.worker.ScheduleSyncWorker

class AlarmBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            NotificationHelper.ACTION_OUTAGE_ALARM -> {
                val repo = ScheduleRepository(context)
                val settings = repo.loadSettings()
                val cached = repo.loadCachedSchedule()

                if (!ScheduleCalculator.isQuietTime(ScheduleCalculator.nowKyiv(), settings)) {
                    val title = intent.getStringExtra(NotificationHelper.EXTRA_TITLE)
                        ?: "Волинь Світло"
                    var body = intent.getStringExtra(NotificationHelper.EXTRA_BODY)
                        ?: "Перевірте графік відключень"
                    val notifId = intent.getIntExtra(NotificationHelper.EXTRA_NOTIF_ID, 2001)
                    val isGoingOff = intent.getBooleanExtra(NotificationHelper.EXTRA_IS_GOING_OFF, false)

                    if (isGoingOff && settings.batteryAlertEnabled) {
                        val (pct, charging) = NotificationHelper.getBatteryInfo(context)
                        if (!charging && pct <= settings.batteryThresholdPercent) {
                            body += "\n🔋 Увага: заряд телефону лише $pct% — поставте на зарядку!"
                        }
                    }

                    NotificationHelper.showNotification(
                        context = context,
                        channelId = NotificationHelper.CHANNEL_ALERTS,
                        title = title,
                        body = body,
                        notificationId = notifId
                    )
                }

                NotificationHelper.updatePersistentNotification(context, cached, settings)
                WidgetUpdateManager.updateAllWidgets(context)
                SvitloTileService.requestTileUpdate(context)
            }

            Intent.ACTION_BOOT_COMPLETED -> {
                val repo = ScheduleRepository(context)
                val settings = repo.loadSettings()
                val cached = repo.loadCachedSchedule()
                NotificationHelper.scheduleUpcomingAlarms(context, cached, settings)
                NotificationHelper.updatePersistentNotification(context, cached, settings)
                WidgetUpdateManager.updateAllWidgets(context)
                SvitloTileService.requestTileUpdate(context)
                ScheduleSyncWorker.enqueuePeriodic(context)
            }
        }
    }
}
