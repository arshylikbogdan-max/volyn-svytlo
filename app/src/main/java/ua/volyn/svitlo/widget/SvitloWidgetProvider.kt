package ua.volyn.svitlo.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import ua.volyn.svitlo.MainActivity
import ua.volyn.svitlo.R
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.data.SlotState
import ua.volyn.svitlo.worker.ScheduleSyncWorker

class SvitloWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { widgetId ->
            updateWidget(context, appWidgetManager, widgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            ScheduleSyncWorker.enqueueImmediate(context)
            updateAllWidgets(context)
        }
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "ua.volyn.svitlo.ACTION_WIDGET_REFRESH"

        fun updateAllWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, SvitloWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            ids.forEach { id ->
                updateWidget(context, manager, id)
            }
        }

        private fun updateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val repo = ScheduleRepository(context)
            val settings = repo.loadSettings()
            val schedule = repo.loadCachedSchedule()
            val activeQueue = settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
                ?: settings.savedQueues.first()

            val now = ScheduleCalculator.nowKyiv()
            val status = ScheduleCalculator.calculateLiveStatus(schedule, activeQueue.code, now)

            val views = RemoteViews(context.packageName, R.layout.widget_svitlo)
            views.setTextViewText(
                R.id.widget_queue_title,
                "${activeQueue.label} • ${activeQueue.code}"
            )

            val (dotRes, statusLabel) = when (status.currentState) {
                SlotState.ON -> R.drawable.widget_dot_on to "Світло є"
                SlotState.OFF -> R.drawable.widget_dot_off to "Відключення"
                SlotState.MAYBE -> R.drawable.widget_dot_maybe to "Можливе відкл."
            }
            views.setImageViewResource(R.id.widget_status_dot, dotRes)
            views.setTextViewText(R.id.widget_status_text, statusLabel)

            val nextMillis = status.nextChangeEpochMillis
            val nextTimeLabel = status.nextChangeTimeLabel
            val nextState = status.nextState
            val nextLine = if (!schedule.today.available) {
                "Графік ще не завантажено"
            } else if (nextMillis != null && nextTimeLabel != null && nextState != null) {
                val remain = ScheduleCalculator.formatShortDuration(
                    nextMillis - now.toInstant().toEpochMilli()
                )
                val verb = when (nextState) {
                    SlotState.OFF -> "Вимкнення"
                    SlotState.MAYBE -> "Можливе відкл."
                    SlotState.ON -> "Світло"
                }
                val dayHint = if (status.nextChangeIsTomorrow) " завтра" else ""
                "$verb$dayHint о $nextTimeLabel • через $remain"
            } else {
                "Змін до кінця доби немає"
            }
            views.setTextViewText(R.id.widget_next_event, nextLine)

            val footerText = "Без світла: ${ScheduleCalculator.formatHours(status.offHoursToday)} • Оновл. ${ScheduleCalculator.formatSyncMillis(repo.getLastSyncMillis())}"
            views.setTextViewText(R.id.widget_footer, footerText)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                appWidgetId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPending)

            val refreshIntent = Intent(context, SvitloWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                appWidgetId + 1000,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPending)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
