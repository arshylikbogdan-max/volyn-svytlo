package ua.volyn.svitlo.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.worker.ScheduleSyncWorker

class SvitloTimelineWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { WidgetUpdateManager.updateTimelineWidget(context, appWidgetManager, it) }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val repo = ScheduleRepository(context)
        appWidgetIds.forEach { repo.deleteWidgetConfig(it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == WidgetUpdateManager.ACTION_WIDGET_REFRESH) {
            ScheduleSyncWorker.enqueueImmediate(context)
            WidgetUpdateManager.updateAllWidgets(context)
        }
    }
}
