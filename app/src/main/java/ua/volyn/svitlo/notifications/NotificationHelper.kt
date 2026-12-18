package ua.volyn.svitlo.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import ua.volyn.svitlo.MainActivity
import ua.volyn.svitlo.R
import ua.volyn.svitlo.data.AppSettings
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleData
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.data.SlotState
import ua.volyn.svitlo.data.slotToTime

object NotificationHelper {

    const val CHANNEL_ALERTS = "volyn_outage_alerts"
    const val CHANNEL_UPDATES = "volyn_schedule_updates"
    const val CHANNEL_PERSISTENT = "volyn_persistent_timer"
    const val ACTION_OUTAGE_ALARM = "ua.volyn.svitlo.ACTION_OUTAGE_ALARM"

    const val EXTRA_TITLE = "extra_title"
    const val EXTRA_BODY = "extra_body"
    const val EXTRA_NOTIF_ID = "extra_notif_id"
    const val EXTRA_IS_GOING_OFF = "extra_is_going_off"
    const val EXTRA_EVENT_TIME = "extra_event_time"

    private const val PERSISTENT_NOTIFICATION_ID = 7777
    private const val ALARM_BASE_REQUEST_CODE = 5100

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS,
            "Попередження про відключення",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Нагадування перед вимкненням, увімкненням та низьким зарядом батареї"
            enableVibration(true)
        }

        val updatesChannel = NotificationChannel(
            CHANNEL_UPDATES,
            "Оновлення графіка",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Сповіщення, коли Волиньобленерго змінює графік"
        }

        val persistentChannel = NotificationChannel(
            CHANNEL_PERSISTENT,
            "Закріплений таймер світла",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Тихе постійне сповіщення зі статусом і зворотним відліком"
            setShowBadge(false)
        }

        manager.createNotificationChannel(alertsChannel)
        manager.createNotificationChannel(updatesChannel)
        manager.createNotificationChannel(persistentChannel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun getBatteryInfo(context: Context): Pair<Int, Boolean> {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        var pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        var charging = bm.isCharging

        if (pct !in 0..100) {
            val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (statusIntent != null) {
                val level = statusIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = statusIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                if (level >= 0 && scale > 0) {
                    pct = (level * 100) / scale
                }
                val st = statusIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            }
        }
        return pct.coerceIn(0, 100) to charging
    }

    fun showNotification(
        context: Context,
        channelId: String,
        title: String,
        body: String,
        notificationId: Int
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .setPriority(
                if (channelId == CHANNEL_ALERTS) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_DEFAULT
                }
            )
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(notificationId, notification)
    }

    fun updatePersistentNotification(
        context: Context,
        schedule: ScheduleData,
        settings: AppSettings
    ) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!settings.persistentNotificationEnabled || !hasNotificationPermission(context)) {
            manager.cancel(PERSISTENT_NOTIFICATION_ID)
            return
        }

        ensureChannels(context)
        val activeQueue = settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
            ?: settings.savedQueues.first()
        val now = ScheduleCalculator.nowKyiv()
        val status = ScheduleCalculator.calculateLiveStatus(schedule, activeQueue.code, now)

        val stateTitle = when {
            !schedule.today.available -> "Очікування даних"
            status.currentState == SlotState.ON -> "Світло є"
            status.currentState == SlotState.OFF -> "Відключення"
            else -> "Можливе відключення"
        }

        val title = "${activeQueue.label} (${activeQueue.code}) • $stateTitle"
        val nextMillis = status.nextChangeEpochMillis
        val nextLabel = status.nextChangeTimeLabel
        val nextState = status.nextState

        val subtitle = if (!schedule.today.available) {
            "Графік ще не завантажено"
        } else if (nextMillis != null && nextLabel != null && nextState != null) {
            val action = when (nextState) {
                SlotState.OFF -> "Вимкнення"
                SlotState.MAYBE -> "Можливе відкл."
                SlotState.ON -> "Увімкнення"
            }
            val dayPart = if (status.nextChangeIsTomorrow) " завтра" else ""
            "$action$dayPart о $nextLabel • Без світла сьогодні: ${ScheduleCalculator.formatHours(status.offHoursToday)}"
        } else {
            "Змін до кінця доби немає • Без світла: ${ScheduleCalculator.formatHours(status.offHoursToday)}"
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            77,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_PERSISTENT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (schedule.today.available && nextMillis != null && nextMillis > System.currentTimeMillis()) {
            builder
                .setShowWhen(true)
                .setWhen(nextMillis)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
        }

        manager.notify(PERSISTENT_NOTIFICATION_ID, builder.build())
    }

    fun checkProactiveBatteryWarning(
        context: Context,
        schedule: ScheduleData,
        settings: AppSettings,
        repo: ScheduleRepository
    ) {
        if (!settings.batteryAlertEnabled || !schedule.today.available) return
        val now = ScheduleCalculator.nowKyiv()
        if (ScheduleCalculator.isQuietTime(now, settings)) return

        val (pct, isCharging) = getBatteryInfo(context)
        if (isCharging || pct > settings.batteryThresholdPercent) return

        val activeQueue = settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
            ?: settings.savedQueues.first()
        val status = ScheduleCalculator.calculateLiveStatus(schedule, activeQueue.code, now)

        val nextMillis = status.nextChangeEpochMillis ?: return
        val nextLabel = status.nextChangeTimeLabel ?: return
        val goingOff = status.currentState == SlotState.ON &&
            (status.nextState == SlotState.OFF || status.nextState == SlotState.MAYBE)

        if (!goingOff) return

        val minutesUntil = (nextMillis - now.toInstant().toEpochMilli()) / 60_000L
        if (minutesUntil in 5L..60L) {
            val alertKey = "${schedule.today.date}_${activeQueue.code}_$nextLabel"
            if (repo.getLastBatteryAlertKey() == alertKey) return
            repo.setLastBatteryAlertKey(alertKey)

            showNotification(
                context = context,
                channelId = CHANNEL_ALERTS,
                title = "🔋 Заряд $pct% перед вимкненням о $nextLabel",
                body = "${activeQueue.label} (${activeQueue.code}): світло зникне через ~$minutesUntil хв. Встигніть підзарядити телефон!",
                notificationId = 3050
            )
        }
    }

    fun scheduleUpcomingAlarms(
        context: Context,
        schedule: ScheduleData,
        settings: AppSettings
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        cancelAllScheduledAlarms(context, alarmManager)

        if (!settings.notifyBeforeOff && !settings.notifyBeforeOn) return
        if (!schedule.today.available && !schedule.tomorrow.available) return

        val now = ScheduleCalculator.nowKyiv()
        val nowMillis = now.toInstant().toEpochMilli()
        val todayMidnight = now.toLocalDate().atStartOfDay(ScheduleCalculator.KYIV_ZONE)
        val leadMillis = settings.leadMinutes.coerceIn(5, 120) * 60_000L

        var alarmIndex = 0
        val maxAlarms = 40

        settings.savedQueues.filter { it.notifyEnabled }.forEach { queue ->
            val todaySlots = schedule.today.queues[queue.code]?.takeIf { it.size == 48 }
                ?: List(48) { 0 }
            val tomorrowSlots = schedule.tomorrow.queues[queue.code]?.takeIf { it.size == 48 }
                ?: List(48) { 0 }

            val combined = buildList {
                addAll(todaySlots)
                if (schedule.tomorrow.available) {
                    addAll(tomorrowSlots)
                }
            }

            for (slot in 1 until combined.size) {
                if (alarmIndex >= maxAlarms) break
                val prev = SlotState.fromCode(combined[slot - 1])
                val curr = SlotState.fromCode(combined[slot])
                if (prev == curr) continue

                val isGoingOff = prev == SlotState.ON && (curr == SlotState.OFF || curr == SlotState.MAYBE)
                val isGoingOn = (prev == SlotState.OFF || prev == SlotState.MAYBE) && curr == SlotState.ON

                if (isGoingOff && !settings.notifyBeforeOff) continue
                if (isGoingOn && !settings.notifyBeforeOn) continue
                if (!isGoingOff && !isGoingOn) continue

                val transitionTime = todayMidnight.plusMinutes(slot * 30L)
                val triggerMillis = transitionTime.toInstant().toEpochMilli() - leadMillis
                if (triggerMillis <= nowMillis + 5_000L) continue
                if (triggerMillis > nowMillis + 24 * 3_600_000L) continue

                val timeStr = slotToTime(slot % 48)
                val title = if (isGoingOff) {
                    val kind = if (curr == SlotState.MAYBE) "можливе відключення" else "відключення"
                    "⚡ ${queue.label} (${queue.code}): $kind через ${settings.leadMinutes} хв"
                } else {
                    "💡 ${queue.label} (${queue.code}): світло через ${settings.leadMinutes} хв"
                }

                val body = if (isGoingOff) {
                    "О $timeStr очікується перерва електропостачання. Встигніть зберегти роботу та зарядити пристрої."
                } else {
                    "О $timeStr заплановано відновлення електропостачання."
                }

                val requestCode = ALARM_BASE_REQUEST_CODE + alarmIndex
                val intent = Intent(context, AlarmBroadcastReceiver::class.java).apply {
                    action = ACTION_OUTAGE_ALARM
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_BODY, body)
                    putExtra(EXTRA_NOTIF_ID, 2000 + alarmIndex)
                    putExtra(EXTRA_IS_GOING_OFF, isGoingOff)
                    putExtra(EXTRA_EVENT_TIME, timeStr)
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    alarmManager.canScheduleExactAlarms()
                } else {
                    true
                }

                try {
                    if (canExact) {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            triggerMillis,
                            pendingIntent
                        )
                    } else {
                        alarmManager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP,
                            triggerMillis,
                            pendingIntent
                        )
                    }
                } catch (_: SecurityException) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerMillis,
                        pendingIntent
                    )
                }

                alarmIndex++
            }
        }
    }

    private fun cancelAllScheduledAlarms(context: Context, alarmManager: AlarmManager) {
        for (i in 0 until 40) {
            val intent = Intent(context, AlarmBroadcastReceiver::class.java).apply {
                action = ACTION_OUTAGE_ALARM
            }
            val pi = PendingIntent.getBroadcast(
                context,
                ALARM_BASE_REQUEST_CODE + i,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                alarmManager.cancel(pi)
                pi.cancel()
            }
        }
    }
}
