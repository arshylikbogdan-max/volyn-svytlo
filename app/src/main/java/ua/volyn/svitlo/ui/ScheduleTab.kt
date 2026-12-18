@file:OptIn(ExperimentalMaterial3Api::class)

package ua.volyn.svitlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.PowerOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ua.volyn.svitlo.data.AppSettings
import ua.volyn.svitlo.data.LiveQueueStatus
import ua.volyn.svitlo.data.OutageInterval
import ua.volyn.svitlo.data.SavedQueue
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleData
import ua.volyn.svitlo.data.SlotState
import ua.volyn.svitlo.ui.theme.StatusMaybeColor
import ua.volyn.svitlo.ui.theme.StatusOffColor
import ua.volyn.svitlo.ui.theme.StatusOnColor

@Composable
fun ScheduleTab(
    schedule: ScheduleData,
    settings: AppSettings,
    status: LiveQueueStatus,
    nowEpochMillis: Long,
    lastSyncMillis: Long,
    isOfflineMode: Boolean,
    onSelectQueue: (String) -> Unit,
    onOpenQueueManager: () -> Unit,
    onShareSchedule: () -> Unit
) {
    var selectedDayIndex by remember { mutableIntStateOf(0) }
    val activeQueue = settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
        ?: settings.savedQueues.first()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(settings.savedQueues, key = { it.code }) { queue ->
                    FilterChip(
                        selected = queue.code == activeQueue.code,
                        onClick = { onSelectQueue(queue.code) },
                        label = { Text("${queue.label} • ${queue.code}") }
                    )
                }
                item {
                    AssistChip(
                        onClick = onOpenQueueManager,
                        label = { Text("Підчерги") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                }
            }
        }

        item {
            HeroStatusCard(
                schedule = schedule,
                activeQueue = activeQueue,
                status = status,
                nowEpochMillis = nowEpochMillis,
                isOfflineMode = isOfflineMode
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricMiniCard(
                    modifier = Modifier.weight(1f),
                    title = "Без світла сьогодні",
                    value = ScheduleCalculator.formatHours(status.offHoursToday)
                )
                MetricMiniCard(
                    modifier = Modifier.weight(1f),
                    title = "Без світла завтра",
                    value = if (schedule.tomorrow.available) {
                        ScheduleCalculator.formatHours(status.offHoursTomorrow)
                    } else {
                        "Очікується"
                    }
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedDayIndex == 0,
                        onClick = { selectedDayIndex = 0 },
                        label = {
                            Text("Сьогодні (${ScheduleCalculator.formatDateUk(schedule.today.date).take(5)})")
                        }
                    )
                    FilterChip(
                        selected = selectedDayIndex == 1,
                        onClick = { selectedDayIndex = 1 },
                        label = {
                            Text("Завтра (${ScheduleCalculator.formatDateUk(schedule.tomorrow.date).take(5)})")
                        }
                    )
                }

                FilledTonalButton(
                    onClick = onShareSchedule,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Поділитися", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        item {
            val isToday = selectedDayIndex == 0
            val dayAvailable = if (isToday) schedule.today.available else schedule.tomorrow.available
            val slots = if (isToday) status.todaySlots else status.tomorrowSlots

            Timeline24Card(
                slots = slots,
                currentSlotIndex = if (isToday) status.currentSlotIndex else -1,
                available = dayAvailable
            )
        }

        item {
            val isToday = selectedDayIndex == 0
            val dayAvailable = if (isToday) schedule.today.available else schedule.tomorrow.available
            val intervals = if (isToday) status.intervalsToday else status.intervalsTomorrow

            IntervalsListCard(
                title = if (isToday) "Відключення на сьогодні" else "Відключення на завтра",
                available = dayAvailable,
                intervals = intervals
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Джерело: ${schedule.dataSource}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (schedule.updatedAt.isNotBlank()) {
                        Text(
                            text = "Оновлення графіка: ${ScheduleCalculator.formatUpdatedAt(schedule.updatedAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "Синхронізація телефону: ${ScheduleCalculator.formatSyncMillis(lastSyncMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroStatusCard(
    schedule: ScheduleData,
    activeQueue: SavedQueue,
    status: LiveQueueStatus,
    nowEpochMillis: Long,
    isOfflineMode: Boolean
) {
    val accent = when (status.currentState) {
        SlotState.ON -> StatusOnColor
        SlotState.OFF -> StatusOffColor
        SlotState.MAYBE -> StatusMaybeColor
    }
    val statusIcon = when (status.currentState) {
        SlotState.ON -> Icons.Rounded.Bolt
        SlotState.OFF -> Icons.Rounded.PowerOff
        SlotState.MAYBE -> Icons.Rounded.HelpOutline
    }
    val statusHeadline = when {
        !schedule.today.available -> "Очікування даних"
        status.currentState == SlotState.ON -> "Світло є"
        status.currentState == SlotState.OFF -> "Відключення"
        else -> "Можливе відключення"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (schedule.today.available) accent else MaterialTheme.colorScheme.outline)
                    )
                    Text(
                        text = "${activeQueue.label} • Підчерга ${activeQueue.code}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isOfflineMode) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudOff,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Офлайн-кеш",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.18f),
                    modifier = Modifier.size(52.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Column {
                    Text(
                        text = statusHeadline,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    val nextMillis = status.nextChangeEpochMillis
                    val nextLabel = status.nextChangeTimeLabel
                    val nextState = status.nextState

                    if (!schedule.today.available) {
                        Text(
                            text = schedule.statusMessage.ifBlank { "Натисніть «Оновити» у верхній панелі" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (nextMillis != null && nextLabel != null && nextState != null) {
                        val actionText = when (nextState) {
                            SlotState.OFF -> "До вимкнення"
                            SlotState.MAYBE -> "До можливого відкл."
                            SlotState.ON -> "До увімкнення"
                        }
                        val dayPart = if (status.nextChangeIsTomorrow) " (завтра о $nextLabel)" else " (о $nextLabel)"
                        Text(
                            text = "$actionText$dayPart",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "До кінця доби змін не заплановано",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            val nextMillis = status.nextChangeEpochMillis
            if (schedule.today.available && nextMillis != null) {
                val remaining = (nextMillis - nowEpochMillis).coerceAtLeast(0L)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Залишилось",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = ScheduleCalculator.formatCountdown(remaining),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricMiniCard(
    modifier: Modifier,
    title: String,
    value: String
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun Timeline24Card(
    slots: List<Int>,
    currentSlotIndex: Int,
    available: Boolean
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Шкала на 24 години",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .clip(RoundedCornerShape(8.dp)),
                horizontalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                for (i in 0 until 48) {
                    val code = if (available && i < slots.size) slots[i] else -1
                    val cellColor = when (code) {
                        SlotState.ON.code -> StatusOnColor
                        SlotState.OFF.code -> StatusOffColor
                        SlotState.MAYBE.code -> StatusMaybeColor
                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                    }
                    val isNow = i == currentSlotIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(cellColor)
                            .then(
                                if (isNow) {
                                    Modifier.border(2.dp, Color.White)
                                } else {
                                    Modifier
                                }
                            )
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf("00:00", "06:00", "12:00", "18:00", "24:00").forEach { mark ->
                    Text(
                        text = mark,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                LegendDot(color = StatusOnColor, label = "Світло є")
                LegendDot(color = StatusOffColor, label = "Відключення")
                LegendDot(color = StatusMaybeColor, label = "Можливе")
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun IntervalsListCard(
    title: String,
    available: Boolean,
    intervals: List<OutageInterval>
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (!available) {
                Text(
                    text = "Дані на цей день ще не опубліковані. Щойно вони з'являться — парсер підтягне їх автоматично.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (intervals.isEmpty()) {
                Text(
                    text = "Відключень не заплановано — світло має бути весь день.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = StatusOnColor,
                    fontWeight = FontWeight.Medium
                )
            } else {
                intervals.forEachIndexed { index, interval ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                    val dotColor = if (interval.state == SlotState.MAYBE) StatusMaybeColor else StatusOffColor
                    val stateText = if (interval.state == SlotState.MAYBE) "Можливе" else "Відключення"

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Column {
                                Text(
                                    text = interval.formattedRange(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stateText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = dotColor.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = interval.formattedDuration(),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = dotColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
