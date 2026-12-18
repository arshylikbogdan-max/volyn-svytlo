@file:OptIn(ExperimentalMaterial3Api::class)

package ua.volyn.svitlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import ua.volyn.svitlo.data.slotToTime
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
    isRefreshing: Boolean,
    isOfflineMode: Boolean,
    lastDiffText: String?,
    onDismissDiff: () -> Unit,
    onRefresh: () -> Unit,
    onSelectQueue: (String) -> Unit,
    onOpenQueueManager: () -> Unit,
    onShareSchedule: () -> Unit
) {
    var selectedDayIndex by remember { mutableIntStateOf(0) } // 0 = сьогодні, 1 = завтра
    var showPowerOnMode by remember { mutableStateOf(false) } // false = відключення, true = коли є світло
    var inspectedSlot by remember(selectedDayIndex, settings.selectedQueueCode) { mutableStateOf<Int?>(null) }

    val activeQueue = settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
        ?: settings.savedQueues.first()

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Збережені підчерги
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

            // 2. Банер останніх змін графіка (Було / Стало)
            if (!lastDiffText.isNullOrBlank()) {
                item {
                    DiffBannerCard(
                        diffText = lastDiffText,
                        onDismiss = onDismissDiff
                    )
                }
            }

            // 3. Головна картка статусу + живий таймер
            item {
                HeroStatusCard(
                    schedule = schedule,
                    activeQueue = activeQueue,
                    status = status,
                    nowEpochMillis = nowEpochMillis,
                    isOfflineMode = isOfflineMode
                )
            }

            // 4. Короткі метрики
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

            // 5. Перемикач Сьогодні / Завтра + компактна кнопка Поділитися (без переносу слова)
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
                                Text(
                                    text = "Сьогодні (${ScheduleCalculator.formatDateUk(schedule.today.date).take(5)})",
                                    maxLines = 1
                                )
                            }
                        )
                        FilterChip(
                            selected = selectedDayIndex == 1,
                            onClick = { selectedDayIndex = 1 },
                            label = {
                                Text(
                                    text = "Завтра (${ScheduleCalculator.formatDateUk(schedule.tomorrow.date).take(5)})",
                                    maxLines = 1
                                )
                            }
                        )
                    }

                    FilledTonalIconButton(onClick = onShareSchedule) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Поділитися графіком",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // 6. Інтерактивна 24-годинна шкала
            item {
                val isToday = selectedDayIndex == 0
                val dayAvailable = if (isToday) schedule.today.available else schedule.tomorrow.available
                val slots = if (isToday) status.todaySlots else status.tomorrowSlots

                Timeline24Card(
                    slots = slots,
                    currentSlotIndex = if (isToday) status.currentSlotIndex else -1,
                    available = dayAvailable,
                    inspectedSlot = inspectedSlot,
                    onSlotClick = { idx ->
                        inspectedSlot = if (inspectedSlot == idx) null else idx
                    }
                )
            }

            // 7. Список слотів: перемикач Відключення / Коли є світло
            item {
                val isToday = selectedDayIndex == 0
                val dayAvailable = if (isToday) schedule.today.available else schedule.tomorrow.available
                val intervals = if (isToday) status.intervalsToday else status.intervalsTomorrow
                val onWindows = if (isToday) status.onWindowsToday else status.onWindowsTomorrow

                IntervalsListCard(
                    dayLabel = if (isToday) "сьогодні" else "завтра",
                    available = dayAvailable,
                    intervals = intervals,
                    onWindows = onWindows,
                    showPowerOnMode = showPowerOnMode,
                    onToggleMode = { showPowerOnMode = it }
                )
            }

            // 8. Порівняння всіх збережених підчерг (коли їх 2 і більше)
            if (settings.savedQueues.size >= 2) {
                item {
                    val isToday = selectedDayIndex == 0
                    val daySchedule = if (isToday) schedule.today else schedule.tomorrow
                    QueueComparisonCard(
                        savedQueues = settings.savedQueues,
                        selectedQueueCode = activeQueue.code,
                        daySchedule = daySchedule,
                        currentSlotIndex = if (isToday) status.currentSlotIndex else -1,
                        onSelectQueue = onSelectQueue
                    )
                }
            }

            // 9. Джерело та час синхронізації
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
}

@Composable
private fun DiffBannerCard(
    diffText: String,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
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
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Графік змінився (Було / Стало)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Закрити",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = diffText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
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
                            text = schedule.statusMessage.ifBlank { "Потягніть вниз, щоб оновити" },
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
    available: Boolean,
    inspectedSlot: Int?,
    onSlotClick: (Int) -> Unit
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Шкала на 24 години",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (available) {
                    Text(
                        text = "Натисніть на слот",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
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
                    val isSelected = i == inspectedSlot
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(cellColor)
                            .then(
                                if (isSelected) {
                                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary)
                                } else if (isNow) {
                                    Modifier.border(2.dp, Color.White)
                                } else {
                                    Modifier
                                }
                            )
                            .clickable(enabled = available) { onSlotClick(i) }
                    )
                }
            }

            if (available && inspectedSlot != null && inspectedSlot in 0..47) {
                val st = SlotState.fromCode(slots.getOrElse(inspectedSlot) { 0 })
                val (label, tint) = when (st) {
                    SlotState.ON -> "Світло є" to StatusOnColor
                    SlotState.OFF -> "Відключення" to StatusOffColor
                    SlotState.MAYBE -> "Можливе відключення" to StatusMaybeColor
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${slotToTime(inspectedSlot)} – ${slotToTime(inspectedSlot + 1)}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            color = tint,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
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
    dayLabel: String,
    available: Boolean,
    intervals: List<OutageInterval>,
    onWindows: List<OutageInterval>,
    showPowerOnMode: Boolean,
    onToggleMode: (Boolean) -> Unit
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !showPowerOnMode,
                    onClick = { onToggleMode(false) },
                    label = { Text("Відключення") }
                )
                FilterChip(
                    selected = showPowerOnMode,
                    onClick = { onToggleMode(true) },
                    label = { Text("Коли є світло") }
                )
            }

            if (!available) {
                Text(
                    text = "Дані на $dayLabel ще не опубліковані. Щойно вони з'являться — парсер підтягне їх автоматично.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val activeList = if (showPowerOnMode) onWindows else intervals
                if (activeList.isEmpty()) {
                    Text(
                        text = if (showPowerOnMode) {
                            "Немає годин зі світлом за графіком."
                        } else {
                            "Відключень на $dayLabel не заплановано — світло має бути весь день."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (showPowerOnMode) StatusOffColor else StatusOnColor,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    activeList.forEachIndexed { index, interval ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                        val (dotColor, stateText) = when (interval.state) {
                            SlotState.ON -> StatusOnColor to "Світло є"
                            SlotState.MAYBE -> StatusMaybeColor to "Можливе"
                            SlotState.OFF -> StatusOffColor to "Відключення"
                        }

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
}

@Composable
private fun QueueComparisonCard(
    savedQueues: List<SavedQueue>,
    selectedQueueCode: String,
    daySchedule: ua.volyn.svitlo.data.DaySchedule,
    currentSlotIndex: Int,
    onSelectQueue: (String) -> Unit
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Порівняння підчерг",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            savedQueues.forEach { queue ->
                val slots = daySchedule.queues[queue.code]?.takeIf { it.size == 48 } ?: List(48) { 0 }
                val offHours = slots.count { it == SlotState.OFF.code } * 0.5
                val isSelected = queue.code == selectedQueueCode

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectQueue(queue.code) }
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${queue.label} • ${queue.code}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (daySchedule.available) {
                                "Без світла: ${ScheduleCalculator.formatHours(offHours)}"
                            } else {
                                "Очікується"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(RoundedCornerShape(5.dp)),
                        horizontalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        for (i in 0 until 48) {
                            val code = if (daySchedule.available) slots[i] else -1
                            val color = when (code) {
                                SlotState.ON.code -> StatusOnColor
                                SlotState.OFF.code -> StatusOffColor
                                SlotState.MAYBE.code -> StatusMaybeColor
                                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .background(color)
                                    .then(
                                        if (i == currentSlotIndex) {
                                            Modifier.border(1.5.dp, Color.White)
                                        } else {
                                            Modifier
                                        }
                                    )
                            )
                        }
                    }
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
        }
    }
}
