package ua.volyn.svitlo.data

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object ScheduleCalculator {

    val KYIV_ZONE: ZoneId = ZoneId.of("Europe/Kyiv")

    fun nowKyiv(): ZonedDateTime = ZonedDateTime.now(KYIV_ZONE)

    fun extractIntervals(slots: List<Int>): List<OutageInterval> {
        if (slots.size < 48) return emptyList()
        val result = mutableListOf<OutageInterval>()
        var idx = 0
        while (idx < 48) {
            val state = SlotState.fromCode(slots[idx])
            if (state != SlotState.ON) {
                val start = idx
                while (idx < 48 && SlotState.fromCode(slots[idx]) == state) {
                    idx++
                }
                result.add(OutageInterval(startSlot = start, endSlot = idx, state = state))
            } else {
                idx++
            }
        }
        return result
    }

    fun extractPowerOnWindows(slots: List<Int>): List<OutageInterval> {
        if (slots.size < 48) return emptyList()
        val result = mutableListOf<OutageInterval>()
        var idx = 0
        while (idx < 48) {
            val state = SlotState.fromCode(slots[idx])
            if (state == SlotState.ON) {
                val start = idx
                while (idx < 48 && SlotState.fromCode(slots[idx]) == SlotState.ON) {
                    idx++
                }
                result.add(OutageInterval(startSlot = start, endSlot = idx, state = SlotState.ON))
            } else {
                idx++
            }
        }
        return result
    }

    fun calculateLiveStatus(
        schedule: ScheduleData,
        queueCode: String,
        now: ZonedDateTime = nowKyiv()
    ): LiveQueueStatus {
        val todaySlots = schedule.today.queues[queueCode]?.takeIf { it.size == 48 }
            ?: List(48) { 0 }
        val tomorrowSlots = schedule.tomorrow.queues[queueCode]?.takeIf { it.size == 48 }
            ?: List(48) { 0 }

        val currentSlot = (now.hour * 2 + if (now.minute >= 30) 1 else 0).coerceIn(0, 47)
        val currentState = SlotState.fromCode(todaySlots[currentSlot])

        val todayMidnight = now.toLocalDate().atStartOfDay(KYIV_ZONE)

        var nextChangeMillis: Long? = null
        var nextChangeLabel: String? = null
        var nextChangeTomorrow = false
        var nextState: SlotState? = null

        for (slot in (currentSlot + 1) until 48) {
            val state = SlotState.fromCode(todaySlots[slot])
            if (state != currentState) {
                val targetTime = todayMidnight.plusMinutes(slot * 30L)
                nextChangeMillis = targetTime.toInstant().toEpochMilli()
                nextChangeLabel = slotToTime(slot)
                nextState = state
                break
            }
        }

        if (nextChangeMillis == null && schedule.tomorrow.available) {
            val tomorrowMidnight = todayMidnight.plusDays(1)
            for (slot in 0 until 48) {
                val state = SlotState.fromCode(tomorrowSlots[slot])
                if (state != currentState) {
                    val targetTime = tomorrowMidnight.plusMinutes(slot * 30L)
                    nextChangeMillis = targetTime.toInstant().toEpochMilli()
                    nextChangeLabel = slotToTime(slot)
                    nextChangeTomorrow = true
                    nextState = state
                    break
                }
            }
        }

        val offToday = todaySlots.count { it == SlotState.OFF.code } * 0.5
        val maybeToday = todaySlots.count { it == SlotState.MAYBE.code } * 0.5
        val offTomorrow = tomorrowSlots.count { it == SlotState.OFF.code } * 0.5

        return LiveQueueStatus(
            currentState = currentState,
            currentSlotIndex = currentSlot,
            nextChangeEpochMillis = nextChangeMillis,
            nextChangeTimeLabel = nextChangeLabel,
            nextChangeIsTomorrow = nextChangeTomorrow,
            nextState = nextState,
            offHoursToday = offToday,
            maybeHoursToday = maybeToday,
            offHoursTomorrow = offTomorrow,
            intervalsToday = extractIntervals(todaySlots),
            intervalsTomorrow = extractIntervals(tomorrowSlots),
            onWindowsToday = extractPowerOnWindows(todaySlots),
            onWindowsTomorrow = extractPowerOnWindows(tomorrowSlots),
            todaySlots = todaySlots,
            tomorrowSlots = tomorrowSlots
        )
    }

    fun computeScheduleDiff(
        oldSchedule: ScheduleData?,
        newSchedule: ScheduleData,
        savedQueues: List<SavedQueue>
    ): String? {
        if (oldSchedule == null) return null
        val lines = mutableListOf<String>()

        fun compareDay(oldDay: DaySchedule, newDay: DaySchedule, dayTitle: String) {
            if (!newDay.available) return
            if (oldDay.date != newDay.date || !oldDay.available) {
                if (dayTitle == "завтра") {
                    lines.add("З'явився графік на завтра (${formatDateUk(newDay.date).take(5)})")
                }
                return
            }
            savedQueues.forEach { q ->
                val oldSlots = oldDay.queues[q.code] ?: List(48) { 0 }
                val newSlots = newDay.queues[q.code] ?: List(48) { 0 }
                if (oldSlots != newSlots) {
                    val oldIntervals = extractIntervals(oldSlots)
                    val newIntervals = extractIntervals(newSlots)
                    val oldStr = if (oldIntervals.isEmpty()) "без відкл." else oldIntervals.joinToString(", ") { it.formattedRange() }
                    val newStr = if (newIntervals.isEmpty()) "без відкл." else newIntervals.joinToString(", ") { it.formattedRange() }
                    lines.add("${q.label} (${q.code}) на $dayTitle:\nБуло: $oldStr\nСтало: $newStr")
                }
            }
        }

        compareDay(oldSchedule.today, newSchedule.today, "сьогодні")
        compareDay(oldSchedule.tomorrow, newSchedule.tomorrow, "завтра")

        return if (lines.isEmpty()) null else lines.joinToString("\n\n")
    }

    fun formatCountdown(millisRemaining: Long): String {
        val totalSeconds = (millisRemaining / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun formatShortDuration(millisRemaining: Long): String {
        val totalMinutes = ((millisRemaining + 59_999L) / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours}г ${minutes}хв"
            hours > 0L -> "${hours}г"
            else -> "${minutes}хв"
        }
    }

    fun formatHours(hours: Double): String {
        return if (hours % 1.0 == 0.0) {
            "${hours.toInt()} год"
        } else {
            String.format(Locale.US, "%.1f год", hours)
        }
    }

    fun formatDateUk(isoDate: String): String {
        return try {
            val date = LocalDate.parse(isoDate)
            date.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        } catch (_: Exception) {
            isoDate
        }
    }

    fun formatUpdatedAt(isoDateTime: String): String {
        return try {
            val dt = OffsetDateTime.parse(isoDateTime).atZoneSameInstant(KYIV_ZONE)
            dt.format(DateTimeFormatter.ofPattern("dd.MM о HH:mm"))
        } catch (_: Exception) {
            isoDateTime
        }
    }

    fun formatSyncMillis(epochMillis: Long): String {
        if (epochMillis <= 0L) return "ще не оновлювалося"
        val dt = Instant.ofEpochMilli(epochMillis).atZone(KYIV_ZONE)
        return dt.format(DateTimeFormatter.ofPattern("HH:mm (dd.MM)"))
    }

    fun formatShortTime(epochMillis: Long): String {
        if (epochMillis <= 0L) return "—"
        val dt = Instant.ofEpochMilli(epochMillis).atZone(KYIV_ZONE)
        return dt.format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    fun isQuietTime(now: ZonedDateTime, settings: AppSettings): Boolean {
        if (!settings.quietHoursEnabled) return false
        val currentHour = now.hour
        val start = settings.quietStartHour.coerceIn(0, 23)
        val end = settings.quietEndHour.coerceIn(0, 23)
        if (start == end) return false
        return if (start > end) {
            currentHour >= start || currentHour < end
        } else {
            currentHour in start until end
        }
    }

    fun buildShareText(
        schedule: ScheduleData,
        queue: SavedQueue,
        status: LiveQueueStatus
    ): String {
        val sb = StringBuilder()
        sb.appendLine("⚡ Графік відключень (Волиньобленерго)")
        sb.appendLine("Підчерга: ${queue.code} (${queue.label})")
        sb.appendLine()
        sb.appendLine("📅 Сьогодні (${formatDateUk(schedule.today.date)}):")
        if (!schedule.today.available) {
            sb.appendLine("• Графік ще не опубліковано")
        } else if (status.intervalsToday.isEmpty()) {
            sb.appendLine("• Відключень не заплановано ✅")
        } else {
            status.intervalsToday.forEach { interval ->
                val tag = if (interval.state == SlotState.MAYBE) " (можливе)" else ""
                sb.appendLine("• ${interval.formattedRange()} (${interval.formattedDuration()})$tag")
            }
            sb.appendLine("Разом без світла: ${formatHours(status.offHoursToday)}")
        }

        if (schedule.tomorrow.available) {
            sb.appendLine()
            sb.appendLine("📅 Завтра (${formatDateUk(schedule.tomorrow.date)}):")
            if (status.intervalsTomorrow.isEmpty()) {
                sb.appendLine("• Відключень не заплановано ✅")
            } else {
                status.intervalsTomorrow.forEach { interval ->
                    val tag = if (interval.state == SlotState.MAYBE) " (можливе)" else ""
                    sb.appendLine("• ${interval.formattedRange()} (${interval.formattedDuration()})$tag")
                }
                sb.appendLine("Разом без світла: ${formatHours(status.offHoursTomorrow)}")
            }
        }

        sb.appendLine()
        sb.append("Оновлено: ${formatUpdatedAt(schedule.updatedAt)}")
        return sb.toString()
    }
}
