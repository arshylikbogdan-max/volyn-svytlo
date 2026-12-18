package ua.volyn.svitlo.data

import java.util.Locale

val ALL_SUBQUEUES: List<String> = listOf(
    "1.1", "1.2",
    "2.1", "2.2",
    "3.1", "3.2",
    "4.1", "4.2",
    "5.1", "5.2",
    "6.1", "6.2"
)

enum class SlotState(val code: Int) {
    ON(0),
    OFF(1),
    MAYBE(2);

    companion object {
        fun fromCode(code: Int): SlotState = when (code) {
            1 -> OFF
            2 -> MAYBE
            else -> ON
        }
    }
}

data class OfficialImage(
    val title: String,
    val url: String
)

data class DaySchedule(
    val date: String,
    val label: String,
    val available: Boolean,
    val queues: Map<String, List<Int>>
)

data class ScheduleData(
    val region: String,
    val operator: String,
    val sourceUrl: String,
    val dataSource: String,
    val updatedAt: String,
    val statusMessage: String,
    val officialImages: List<OfficialImage>,
    val today: DaySchedule,
    val tomorrow: DaySchedule
)

data class SavedQueue(
    val code: String,
    val label: String,
    val notifyEnabled: Boolean = true
)

data class AppSettings(
    val dataUrl: String,
    val savedQueues: List<SavedQueue>,
    val selectedQueueCode: String,
    val leadMinutes: Int = 15,
    val notifyBeforeOff: Boolean = true,
    val notifyBeforeOn: Boolean = true,
    val notifyOnUpdate: Boolean = true,
    val quietHoursEnabled: Boolean = true,
    val quietStartHour: Int = 23,
    val quietEndHour: Int = 7,
    val themeMode: Int = 0,
    val batteryAlertEnabled: Boolean = true,
    val batteryThresholdPercent: Int = 40,
    val persistentNotificationEnabled: Boolean = false
)

data class WidgetConfig(
    val queueCode: String = "", // порожній рядок = активна підчерга в додатку
    val style: Int = 0          // 0=Темна, 1=Світла, 2=Системна, 3=Напівпрозоре скло
)

data class OutageInterval(
    val startSlot: Int,
    val endSlot: Int,
    val state: SlotState
) {
    val durationHours: Double
        get() = (endSlot - startSlot) * 0.5

    fun formattedRange(): String {
        return "${slotToTime(startSlot)} – ${slotToTime(endSlot)}"
    }

    fun formattedDuration(): String {
        val hours = durationHours
        return if (hours % 1.0 == 0.0) {
            "${hours.toInt()} год"
        } else {
            String.format(Locale.US, "%.1f год", hours)
        }
    }
}

data class LiveQueueStatus(
    val currentState: SlotState,
    val currentSlotIndex: Int,
    val nextChangeEpochMillis: Long?,
    val nextChangeTimeLabel: String?,
    val nextChangeIsTomorrow: Boolean,
    val nextState: SlotState?,
    val offHoursToday: Double,
    val maybeHoursToday: Double,
    val offHoursTomorrow: Double,
    val intervalsToday: List<OutageInterval>,
    val intervalsTomorrow: List<OutageInterval>,
    val onWindowsToday: List<OutageInterval>,
    val onWindowsTomorrow: List<OutageInterval>,
    val todaySlots: List<Int>,
    val tomorrowSlots: List<Int>
)

data class FetchResult(
    val schedule: ScheduleData,
    val changed: Boolean,
    val diffSummary: String?,
    val fromCache: Boolean
)

fun slotToTime(slotIndex: Int): String {
    val clamped = slotIndex.coerceIn(0, 48)
    val hour = clamped / 2
    val minute = if (clamped % 2 == 1) 30 else 0
    return String.format(Locale.US, "%02d:%02d", hour, minute)
}
