@file:OptIn(ExperimentalMaterial3Api::class)

package ua.volyn.svitlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ua.volyn.svitlo.BuildConfig
import ua.volyn.svitlo.data.ALL_SUBQUEUES
import ua.volyn.svitlo.data.AppSettings
import ua.volyn.svitlo.data.SavedQueue
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    settings: AppSettings,
    hasNotificationPermission: Boolean,
    onUpdateSettings: (AppSettings) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onSendTestNotification: () -> Unit,
    onRefreshNow: () -> Unit
) {
    var showAddQueueDialog by remember { mutableStateOf(false) }
    var urlDraft by remember(settings.dataUrl) { mutableStateOf(settings.dataUrl) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Мої підчерги
        item {
            Card(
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
                            text = "Мої підчерги",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        FilledTonalButton(
                            onClick = { showAddQueueDialog = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Додати")
                        }
                    }

                    settings.savedQueues.forEachIndexed { idx, queue ->
                        if (idx > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${queue.label} • ${queue.code}",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = if (queue.notifyEnabled) "Сповіщення увімкнено" else "Без сповіщень",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            IconButton(
                                onClick = {
                                    val updated = settings.savedQueues.map {
                                        if (it.code == queue.code) it.copy(notifyEnabled = !it.notifyEnabled) else it
                                    }
                                    onUpdateSettings(settings.copy(savedQueues = updated))
                                }
                            ) {
                                Icon(
                                    imageVector = if (queue.notifyEnabled) {
                                        Icons.Rounded.NotificationsActive
                                    } else {
                                        Icons.Rounded.NotificationsOff
                                    },
                                    contentDescription = "Сповіщення для підчерги",
                                    tint = if (queue.notifyEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }

                            if (settings.savedQueues.size > 1) {
                                IconButton(
                                    onClick = {
                                        val remaining = settings.savedQueues.filterNot { it.code == queue.code }
                                        val nextSelected = if (settings.selectedQueueCode == queue.code) {
                                            remaining.first().code
                                        } else {
                                            settings.selectedQueueCode
                                        }
                                        onUpdateSettings(
                                            settings.copy(
                                                savedQueues = remaining,
                                                selectedQueueCode = nextSelected
                                            )
                                        )
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Видалити",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Сповіщення + Батарея + Закріплений таймер
        item {
            Card(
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
                        text = "Сповіщення та розумні нагадування",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (!hasNotificationPermission) {
                        Button(
                            onClick = onRequestNotificationPermission,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Дозволити сповіщення на телефоні")
                        }
                    }

                    Text(
                        text = "Попереджати заздалегідь за:",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(15, 30, 60).forEach { mins ->
                            FilterChip(
                                selected = settings.leadMinutes == mins,
                                onClick = { onUpdateSettings(settings.copy(leadMinutes = mins)) },
                                label = { Text("$mins хв") }
                            )
                        }
                    }

                    ToggleRow(
                        title = "Перед вимкненням світла",
                        checked = settings.notifyBeforeOff,
                        onCheckedChange = { onUpdateSettings(settings.copy(notifyBeforeOff = it)) }
                    )
                    ToggleRow(
                        title = "Перед увімкненням світла",
                        checked = settings.notifyBeforeOn,
                        onCheckedChange = { onUpdateSettings(settings.copy(notifyBeforeOn = it)) }
                    )
                    ToggleRow(
                        title = "Коли графік оновився (Було / Стало)",
                        checked = settings.notifyOnUpdate,
                        onCheckedChange = { onUpdateSettings(settings.copy(notifyOnUpdate = it)) }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    ToggleRow(
                        title = "Закріплене сповіщення з живим таймером",
                        checked = settings.persistentNotificationEnabled,
                        onCheckedChange = {
                            onUpdateSettings(settings.copy(persistentNotificationEnabled = it))
                        }
                    )
                    Text(
                        text = "Тихе постійне сповіщення на екрані блокування й у шторці зі зворотним відліком.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    ToggleRow(
                        title = "Нагадувати зарядити телефон перед вимкненням",
                        checked = settings.batteryAlertEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(batteryAlertEnabled = it)) }
                    )

                    if (settings.batteryAlertEnabled) {
                        Text(
                            text = "Поріг заряду для попередження:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(30, 40, 50, 60).forEach { pct ->
                                FilterChip(
                                    selected = settings.batteryThresholdPercent == pct,
                                    onClick = { onUpdateSettings(settings.copy(batteryThresholdPercent = pct)) },
                                    label = { Text("$pct%") }
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    val startStr = String.format(Locale.US, "%02d:00", settings.quietStartHour)
                    val endStr = String.format(Locale.US, "%02d:00", settings.quietEndHour)
                    ToggleRow(
                        title = "Тихі години ($startStr – $endStr)",
                        checked = settings.quietHoursEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(quietHoursEnabled = it)) }
                    )

                    if (settings.quietHoursEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val nextStart = (settings.quietStartHour + 1) % 24
                                    onUpdateSettings(settings.copy(quietStartHour = nextStart))
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("З $startStr")
                            }
                            OutlinedButton(
                                onClick = {
                                    val nextEnd = (settings.quietEndHour + 1) % 24
                                    onUpdateSettings(settings.copy(quietEndHour = nextEnd))
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("До $endStr")
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onSendTestNotification,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Надіслати тестове сповіщення")
                    }
                }
            }
        }

        // 3. Підказка про 4 віджети і плитку швидких налаштувань
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Віджети та шторка Android",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "• У меню віджетів Android доступно 4 варіанти: «Картка з таймером (4×2)», «Шкала 24 год + Таймер», «Компактний статус (2×2)» та «Мульти-підчерги».\n• Для кожного віджета можна обрати свою підчергу та стиль фону (темний, світлий, системний, прозоре скло).\n• У шторці швидких налаштувань (біля Wi-Fi) можна додати плитку «Волинь Світло».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 4. Тема оформлення
        item {
            Card(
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
                        text = "Тема оформлення",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "Системна", 1 to "Світла", 2 to "Темна").forEach { (mode, title) ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateSettings(settings.copy(themeMode = mode)) },
                                label = { Text(title) }
                            )
                        }
                    }
                }
            }
        }

        // 5. Джерело JSON (GitHub)
        item {
            Card(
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
                        text = "Посилання на JSON-графік (GitHub)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "При збірці через GitHub Actions підставляється автоматично. Версія додатка: ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Raw URL на data/schedule.json") }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onUpdateSettings(settings.copy(dataUrl = urlDraft.trim()))
                                onRefreshNow()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Зберегти й оновити")
                        }
                        if (BuildConfig.DEFAULT_SCHEDULE_URL.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    urlDraft = BuildConfig.DEFAULT_SCHEDULE_URL
                                    onUpdateSettings(settings.copy(dataUrl = BuildConfig.DEFAULT_SCHEDULE_URL))
                                    onRefreshNow()
                                }
                            ) {
                                Text("Скинути")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddQueueDialog) {
        AddQueueDialog(
            existingCodes = settings.savedQueues.map { it.code }.toSet(),
            onDismiss = { showAddQueueDialog = false },
            onAdd = { newQueue ->
                val updated = settings.savedQueues + newQueue
                onUpdateSettings(
                    settings.copy(
                        savedQueues = updated,
                        selectedQueueCode = newQueue.code
                    )
                )
                showAddQueueDialog = false
            }
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddQueueDialog(
    existingCodes: Set<String>,
    onDismiss: () -> Unit,
    onAdd: (SavedQueue) -> Unit
) {
    val available = ALL_SUBQUEUES.filterNot { it in existingCodes }
    var chosenCode by remember { mutableStateOf(available.firstOrNull() ?: "1.1") }
    var labelText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Додати підчергу") },
        text = {
            if (available.isEmpty()) {
                Text("Усі 12 підчерг вже додано.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Оберіть підчергу Волиньобленерго:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        available.forEach { code ->
                            FilterChip(
                                selected = chosenCode == code,
                                onClick = { chosenCode = code },
                                label = { Text(code) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = labelText,
                        onValueChange = { labelText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Назва (наприклад: Дім, Школа)") }
                    )
                }
            }
        },
        confirmButton = {
            if (available.isNotEmpty()) {
                TextButton(
                    onClick = {
                        val finalLabel = labelText.trim().ifBlank { "Черга $chosenCode" }
                        onAdd(SavedQueue(code = chosenCode, label = finalLabel, notifyEnabled = true))
                    }
                ) {
                    Text("Додати")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Скасувати")
            }
        }
    )
}
