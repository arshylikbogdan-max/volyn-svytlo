package ua.volyn.svitlo.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import ua.volyn.svitlo.MainActivity
import ua.volyn.svitlo.R
import ua.volyn.svitlo.data.AppSettings
import ua.volyn.svitlo.data.SavedQueue
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleData
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.data.SlotState
import ua.volyn.svitlo.data.WidgetConfig

object WidgetUpdateManager {

    const val ACTION_WIDGET_REFRESH = "ua.volyn.svitlo.ACTION_WIDGET_REFRESH"

    private const val COLOR_ON = 0xFF22C55E.toInt()
    private const val COLOR_OFF = 0xFFEF4444.toInt()
    private const val COLOR_MAYBE = 0xFFF59E0B.toInt()
    private const val COLOR_UNKNOWN = 0xFF64748B.toInt()

    data class StylePalette(
        val bgRes: Int,
        val pillRes: Int,
        val textPrimary: Int,
        val textSecondary: Int
    )

    fun resolvePalette(context: Context, style: Int): StylePalette {
        return when (style) {
            1 -> StylePalette(
                bgRes = R.drawable.widget_bg_light,
                pillRes = R.drawable.widget_pill_light,
                textPrimary = 0xFF0F172A.toInt(),
                textSecondary = 0xFF475569.toInt()
            )
            2 -> StylePalette(
                bgRes = R.drawable.widget_bg_system,
                pillRes = R.drawable.widget_pill_system,
                textPrimary = ContextCompat.getColor(context, R.color.widget_sys_text_primary),
                textSecondary = ContextCompat.getColor(context, R.color.widget_sys_text_secondary)
            )
            3 -> StylePalette(
                bgRes = R.drawable.widget_bg_glass,
                pillRes = R.drawable.widget_pill_glass,
                textPrimary = 0xFFFFFFFF.toInt(),
                textSecondary = 0xFFE2E8F0.toInt()
            )
            else -> StylePalette(
                bgRes = R.drawable.widget_bg_dark,
                pillRes = R.drawable.widget_pill_dark,
                textPrimary = 0xFFFFFFFF.toInt(),
                textSecondary = 0xFF94A3B8.toInt()
            )
        }
    }

    fun resolveQueue(settings: AppSettings, config: WidgetConfig): SavedQueue {
        if (config.queueCode.isNotBlank()) {
            settings.savedQueues.firstOrNull { it.code == config.queueCode }?.let { return it }
            return SavedQueue(code = config.queueCode, label = "Підчерга ${config.queueCode}")
        }
        return settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
            ?: settings.savedQueues.first()
    }

    fun updateAllWidgets(context: Context) {
        val manager = AppWidgetManager.getInstance(context)

        val compactIds = manager.getAppWidgetIds(ComponentName(context, SvitloWidgetProvider::class.java))
        compactIds.forEach { updateCompactWidget(context, manager, it) }

        val heroIds = manager.getAppWidgetIds(ComponentName(context, SvitloHeroWidgetProvider::class.java))
        heroIds.forEach { updateHeroWidget(context, manager, it) }

        val timelineIds = manager.getAppWidgetIds(ComponentName(context, SvitloTimelineWidgetProvider::class.java))
        timelineIds.forEach { updateTimelineWidget(context, manager, it) }

        val multiIds = manager.getAppWidgetIds(ComponentName(context, SvitloMultiWidgetProvider::class.java))
        multiIds.forEach { updateMultiWidget(context, manager, it) }
    }

    private fun attachCommonClicks(
        context: Context,
        views: RemoteViews,
        appWidgetId: Int,
        providerClass: Class<*>
    ) {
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

        val refreshIntent = Intent(context, providerClass).apply {
            action = ACTION_WIDGET_REFRESH
        }
        val refreshPending = PendingIntent.getBroadcast(
            context,
            appWidgetId + 3000,
            refreshIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPending)
    }

    private fun statusVisuals(state: SlotState, available: Boolean): QuadVisual {
        if (!available) {
            return QuadVisual(
                dotRes = R.drawable.widget_dot_maybe,
                circleRes = R.drawable.widget_circle_maybe,
                iconRes = R.drawable.ic_help_maybe,
                accentColor = COLOR_UNKNOWN,
                headline = "Очікування"
            )
        }
        return when (state) {
            SlotState.ON -> QuadVisual(
                dotRes = R.drawable.widget_dot_on,
                circleRes = R.drawable.widget_circle_on,
                iconRes = R.drawable.ic_bolt_on,
                accentColor = COLOR_ON,
                headline = "Світло є"
            )
            SlotState.OFF -> QuadVisual(
                dotRes = R.drawable.widget_dot_off,
                circleRes = R.drawable.widget_circle_off,
                iconRes = R.drawable.ic_power_off,
                accentColor = COLOR_OFF,
                headline = "Відключення"
            )
            SlotState.MAYBE -> QuadVisual(
                dotRes = R.drawable.widget_dot_maybe,
                circleRes = R.drawable.widget_circle_maybe,
                iconRes = R.drawable.ic_help_maybe,
                accentColor = COLOR_MAYBE,
                headline = "Можливе відкл."
            )
        }
    }

    private data class QuadVisual(
        val dotRes: Int,
        val circleRes: Int,
        val iconRes: Int,
        val accentColor: Int,
        val headline: String
    )

    fun updateCompactWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
        val repo = ScheduleRepository(context)
        val settings = repo.loadSettings()
        val schedule = repo.loadCachedSchedule()
        val config = repo.loadWidgetConfig(appWidgetId)
        val palette = resolvePalette(context, config.style)
        val queue = resolveQueue(settings, config)

        val now = ScheduleCalculator.nowKyiv()
        val status = ScheduleCalculator.calculateLiveStatus(schedule, queue.code, now)
        val vis = statusVisuals(status.currentState, schedule.today.available)

        val views = RemoteViews(context.packageName, R.layout.widget_svitlo)
        views.setInt(R.id.widget_root, "setBackgroundResource", palette.bgRes)
        views.setInt(R.id.widget_timer_pill, "setBackgroundResource", palette.pillRes)

        views.setImageViewResource(R.id.widget_status_dot, vis.dotRes)
        views.setInt(R.id.widget_icon_circle, "setBackgroundResource", vis.circleRes)
        views.setImageViewResource(R.id.widget_status_icon, vis.iconRes)

        views.setTextViewText(R.id.widget_queue_title, "${queue.label} • ${queue.code}")
        views.setTextColor(R.id.widget_queue_title, palette.textSecondary)

        views.setTextViewText(R.id.widget_status_text, vis.headline)
        views.setTextColor(R.id.widget_status_text, palette.textPrimary)

        val nextMillis = status.nextChangeEpochMillis
        val nextLabel = status.nextChangeTimeLabel
        val nextState = status.nextState

        val subLine = if (!schedule.today.available) {
            "Натисніть ↻"
        } else if (nextLabel != null && nextState != null) {
            val prefix = if (nextState == SlotState.ON) "Світло о" else "До"
            "$prefix $nextLabel"
        } else {
            "Без змін сьогодні"
        }
        views.setTextViewText(R.id.widget_next_event, subLine)
        views.setTextColor(R.id.widget_next_event, palette.textSecondary)
        views.setTextColor(R.id.widget_timer_label, palette.textSecondary)

        if (schedule.today.available && nextMillis != null && nextMillis > now.toInstant().toEpochMilli()) {
            val remaining = nextMillis - now.toInstant().toEpochMilli()
            views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
            views.setViewVisibility(R.id.widget_static_timer, View.GONE)
            views.setChronometerCountDown(R.id.widget_chronometer, true)
            views.setChronometer(
                R.id.widget_chronometer,
                SystemClock.elapsedRealtime() + remaining,
                null,
                true
            )
            views.setTextColor(R.id.widget_chronometer, vis.accentColor)
        } else {
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
            views.setViewVisibility(R.id.widget_static_timer, View.VISIBLE)
            views.setTextViewText(
                R.id.widget_static_timer,
                if (schedule.today.available) "Без відкл." else "—"
            )
            views.setTextColor(R.id.widget_static_timer, palette.textSecondary)
        }

        attachCommonClicks(context, views, appWidgetId, SvitloWidgetProvider::class.java)
        manager.updateAppWidget(appWidgetId, views)
    }

    fun updateHeroWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
        val repo = ScheduleRepository(context)
        val settings = repo.loadSettings()
        val schedule = repo.loadCachedSchedule()
        val config = repo.loadWidgetConfig(appWidgetId)
        val palette = resolvePalette(context, config.style)
        val queue = resolveQueue(settings, config)

        val now = ScheduleCalculator.nowKyiv()
        val status = ScheduleCalculator.calculateLiveStatus(schedule, queue.code, now)
        val vis = statusVisuals(status.currentState, schedule.today.available)

        val views = RemoteViews(context.packageName, R.layout.widget_hero)
        views.setInt(R.id.widget_root, "setBackgroundResource", palette.bgRes)
        views.setInt(R.id.widget_timer_pill, "setBackgroundResource", palette.pillRes)

        views.setImageViewResource(R.id.widget_status_dot, vis.dotRes)
        views.setInt(R.id.widget_icon_circle, "setBackgroundResource", vis.circleRes)
        views.setImageViewResource(R.id.widget_status_icon, vis.iconRes)

        views.setTextViewText(R.id.widget_queue_title, "${queue.label} • Підчерга ${queue.code}")
        views.setTextColor(R.id.widget_queue_title, palette.textSecondary)

        views.setTextViewText(R.id.widget_status_text, vis.headline)
        views.setTextColor(R.id.widget_status_text, palette.textPrimary)

        val nextMillis = status.nextChangeEpochMillis
        val nextLabel = status.nextChangeTimeLabel
        val nextState = status.nextState

        val subtitle = if (!schedule.today.available) {
            "Очікування публікації графіка"
        } else if (nextMillis != null && nextLabel != null && nextState != null) {
            val action = when (nextState) {
                SlotState.OFF -> "До вимкнення"
                SlotState.MAYBE -> "До можливого відкл."
                SlotState.ON -> "До увімкнення"
            }
            val dayPart = if (status.nextChangeIsTomorrow) " (завтра о $nextLabel)" else " (о $nextLabel)"
            "$action$dayPart"
        } else {
            "До кінця доби змін не заплановано"
        }

        views.setTextViewText(R.id.widget_next_event, subtitle)
        views.setTextColor(R.id.widget_next_event, palette.textSecondary)
        views.setTextColor(R.id.widget_timer_label, palette.textSecondary)

        if (schedule.today.available && nextMillis != null && nextMillis > now.toInstant().toEpochMilli()) {
            val remaining = nextMillis - now.toInstant().toEpochMilli()
            views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
            views.setViewVisibility(R.id.widget_static_timer, View.GONE)
            views.setChronometerCountDown(R.id.widget_chronometer, true)
            views.setChronometer(
                R.id.widget_chronometer,
                SystemClock.elapsedRealtime() + remaining,
                null,
                true
            )
            views.setTextColor(R.id.widget_chronometer, vis.accentColor)
        } else {
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
            views.setViewVisibility(R.id.widget_static_timer, View.VISIBLE)
            views.setTextViewText(
                R.id.widget_static_timer,
                if (schedule.today.available) "Без світла: ${ScheduleCalculator.formatHours(status.offHoursToday)}" else "Очікування"
            )
            views.setTextColor(R.id.widget_static_timer, palette.textSecondary)
        }

        attachCommonClicks(context, views, appWidgetId, SvitloHeroWidgetProvider::class.java)
        manager.updateAppWidget(appWidgetId, views)
    }

    fun updateTimelineWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
        val repo = ScheduleRepository(context)
        val settings = repo.loadSettings()
        val schedule = repo.loadCachedSchedule()
        val config = repo.loadWidgetConfig(appWidgetId)
        val palette = resolvePalette(context, config.style)
        val queue = resolveQueue(settings, config)

        val now = ScheduleCalculator.nowKyiv()
        val status = ScheduleCalculator.calculateLiveStatus(schedule, queue.code, now)
        val vis = statusVisuals(status.currentState, schedule.today.available)

        val views = RemoteViews(context.packageName, R.layout.widget_timeline)
        views.setInt(R.id.widget_root, "setBackgroundResource", palette.bgRes)
        views.setImageViewResource(R.id.widget_status_dot, vis.dotRes)

        views.setTextViewText(R.id.widget_queue_title, "${queue.label} • ${queue.code}")
        views.setTextColor(R.id.widget_queue_title, palette.textSecondary)

        views.setTextViewText(R.id.widget_status_text, vis.headline)
        views.setTextColor(R.id.widget_status_text, palette.textPrimary)

        val nextMillis = status.nextChangeEpochMillis
        val nextLabel = status.nextChangeTimeLabel
        val nextState = status.nextState

        val nextDesc = if (!schedule.today.available) {
            "Очікування даних"
        } else if (nextLabel != null && nextState != null) {
            val word = if (nextState == SlotState.ON) "Увімкнення" else "Вимкнення"
            "$word о $nextLabel"
        } else {
            "Без змін сьогодні"
        }
        views.setTextViewText(R.id.widget_next_event, nextDesc)
        views.setTextColor(R.id.widget_next_event, palette.textSecondary)

        if (schedule.today.available && nextMillis != null && nextMillis > now.toInstant().toEpochMilli()) {
            val remaining = nextMillis - now.toInstant().toEpochMilli()
            views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
            views.setChronometerCountDown(R.id.widget_chronometer, true)
            views.setChronometer(
                R.id.widget_chronometer,
                SystemClock.elapsedRealtime() + remaining,
                null,
                true
            )
            views.setTextColor(R.id.widget_chronometer, vis.accentColor)
        } else {
            views.setViewVisibility(R.id.widget_chronometer, View.GONE)
        }

        val barBitmap = renderTimelineBitmap(
            slots = status.todaySlots,
            currentSlot = status.currentSlotIndex,
            available = schedule.today.available
        )
        views.setImageViewBitmap(R.id.widget_timeline_img, barBitmap)

        listOf(
            R.id.widget_mark_0,
            R.id.widget_mark_6,
            R.id.widget_mark_12,
            R.id.widget_mark_18,
            R.id.widget_mark_24,
            R.id.widget_footer
        ).forEach { views.setTextColor(it, palette.textSecondary) }

        views.setTextViewText(
            R.id.widget_footer,
            "Без світла сьогодні: ${ScheduleCalculator.formatHours(status.offHoursToday)} • Оновл. ${ScheduleCalculator.formatShortTime(repo.getLastSyncMillis())}"
        )

        attachCommonClicks(context, views, appWidgetId, SvitloTimelineWidgetProvider::class.java)
        manager.updateAppWidget(appWidgetId, views)
    }

    fun updateMultiWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
        val repo = ScheduleRepository(context)
        val settings = repo.loadSettings()
        val schedule = repo.loadCachedSchedule()
        val config = repo.loadWidgetConfig(appWidgetId)
        val palette = resolvePalette(context, config.style)
        val now = ScheduleCalculator.nowKyiv()

        val views = RemoteViews(context.packageName, R.layout.widget_multi)
        views.setInt(R.id.widget_root, "setBackgroundResource", palette.bgRes)
        views.setTextColor(R.id.widget_multi_header, palette.textPrimary)
        views.setTextColor(R.id.widget_multi_sync, palette.textSecondary)
        views.setTextViewText(
            R.id.widget_multi_sync,
            ScheduleCalculator.formatShortTime(repo.getLastSyncMillis())
        )

        val rows = listOf(
            Triple(R.id.widget_row_1, R.id.widget_dot_1, R.id.widget_name_1 to R.id.widget_info_1),
            Triple(R.id.widget_row_2, R.id.widget_dot_2, R.id.widget_name_2 to R.id.widget_info_2),
            Triple(R.id.widget_row_3, R.id.widget_dot_3, R.id.widget_name_3 to R.id.widget_info_3)
        )

        val queuesToDisplay = settings.savedQueues.take(3)
        rows.forEachIndexed { idx, (rowId, dotId, textIds) ->
            val (nameId, infoId) = textIds
            if (idx < queuesToDisplay.size) {
                val q = queuesToDisplay[idx]
                val st = ScheduleCalculator.calculateLiveStatus(schedule, q.code, now)
                val vis = statusVisuals(st.currentState, schedule.today.available)

                views.setViewVisibility(rowId, View.VISIBLE)
                views.setInt(rowId, "setBackgroundResource", palette.pillRes)
                views.setImageViewResource(dotId, vis.dotRes)
                views.setTextViewText(nameId, "${q.label} • ${q.code}")
                views.setTextColor(nameId, palette.textPrimary)

                val info = if (!schedule.today.available) {
                    "Очікування"
                } else {
                    val shortState = when (st.currentState) {
                        SlotState.ON -> "Є"
                        SlotState.OFF -> "Немає"
                        SlotState.MAYBE -> "Можливе"
                    }
                    val nextLabel = st.nextChangeTimeLabel
                    if (nextLabel != null) {
                        "$shortState • до $nextLabel"
                    } else {
                        "$shortState • весь день"
                    }
                }
                views.setTextViewText(infoId, info)
                views.setTextColor(infoId, vis.accentColor)
            } else {
                views.setViewVisibility(rowId, View.GONE)
            }
        }

        attachCommonClicks(context, views, appWidgetId, SvitloMultiWidgetProvider::class.java)
        manager.updateAppWidget(appWidgetId, views)
    }

    private fun renderTimelineBitmap(
        slots: List<Int>,
        currentSlot: Int,
        available: Boolean
    ): Bitmap {
        val width = 960
        val height = 72
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val gap = 3f
        val cellWidth = (width - gap * 47f) / 48f
        val radius = 5f

        for (i in 0 until 48) {
            val left = i * (cellWidth + gap)
            val right = left + cellWidth
            val code = if (available && i < slots.size) slots[i] else -1
            paint.style = Paint.Style.FILL
            paint.color = when (code) {
                SlotState.ON.code -> COLOR_ON
                SlotState.OFF.code -> COLOR_OFF
                SlotState.MAYBE.code -> COLOR_MAYBE
                else -> 0x5594A3B8
            }
            val rect = RectF(left, 6f, right, height - 6f)
            canvas.drawRoundRect(rect, radius, radius, paint)

            if (i == currentSlot) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 5f
                paint.color = Color.WHITE
                canvas.drawRoundRect(RectF(left + 1f, 3f, right - 1f, height - 3f), radius, radius, paint)
            }
        }
        return bmp
    }
}
