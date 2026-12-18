@file:OptIn(ExperimentalMaterial3Api::class)

package ua.volyn.svitlo.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ua.volyn.svitlo.BuildConfig
import ua.volyn.svitlo.data.AppSettings
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.notifications.NotificationHelper
import ua.volyn.svitlo.tile.SvitloTileService
import ua.volyn.svitlo.ui.theme.VolynSvitloTheme
import ua.volyn.svitlo.widget.WidgetUpdateManager

@Composable
fun MainApp(
    hasNotificationPermission: Boolean,
    onRequestNotificationPermission: () -> Unit
) {
    val context = LocalContext.current
    val repository = remember { ScheduleRepository(context) }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var settings by remember { mutableStateOf(repository.loadSettings()) }
    var schedule by remember { mutableStateOf(repository.loadCachedSchedule()) }
    var lastSyncMillis by remember { mutableLongStateOf(repository.getLastSyncMillis()) }
    var lastDiffText by remember { mutableStateOf(repository.getLastDiffText()) }
    var isRefreshing by remember { mutableStateOf(false) }
    var isOfflineMode by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var nowEpochMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    fun refreshSchedule(showToastOnError: Boolean) {
        scope.launch {
            isRefreshing = true
            val result = repository.fetchLatestSchedule()
            isRefreshing = false
            val fetched = result.getOrNull()
            if (fetched != null) {
                schedule = fetched.schedule
                lastSyncMillis = repository.getLastSyncMillis()
                lastDiffText = repository.getLastDiffText()
                isOfflineMode = false
                NotificationHelper.scheduleUpcomingAlarms(context, fetched.schedule, settings)
                NotificationHelper.updatePersistentNotification(context, fetched.schedule, settings)
                NotificationHelper.checkProactiveBatteryWarning(context, fetched.schedule, settings, repository)
                WidgetUpdateManager.updateAllWidgets(context)
                SvitloTileService.requestTileUpdate(context)
            } else {
                isOfflineMode = true
                if (showToastOnError) {
                    val reason = result.exceptionOrNull()?.message ?: "Немає з'єднання"
                    snackbarHostState.showSnackbar("Офлайн-режим: $reason")
                }
            }
        }
    }

    fun applySettings(updated: AppSettings) {
        settings = updated
        repository.saveSettings(updated)
        NotificationHelper.scheduleUpcomingAlarms(context, schedule, updated)
        NotificationHelper.updatePersistentNotification(context, schedule, updated)
        WidgetUpdateManager.updateAllWidgets(context)
        SvitloTileService.requestTileUpdate(context)
    }

    LaunchedEffect(Unit) {
        refreshSchedule(showToastOnError = false)
    }

    LaunchedEffect(Unit) {
        while (true) {
            nowEpochMillis = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val nowKyiv = remember(nowEpochMillis / 10_000L) {
        ScheduleCalculator.nowKyiv()
    }
    val liveStatus = remember(schedule, settings.selectedQueueCode, nowKyiv) {
        ScheduleCalculator.calculateLiveStatus(schedule, settings.selectedQueueCode, nowKyiv)
    }

    VolynSvitloTheme(themeMode = settings.themeMode) {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = when (selectedTab) {
                                0 -> "Волинь Світло"
                                1 -> "Офіційний графік"
                                else -> "Налаштування"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = { refreshSchedule(showToastOnError = true) },
                            enabled = !isRefreshing
                        ) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Оновити графік"
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.Bolt, contentDescription = null) },
                        label = { Text("Графік") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                        label = { Text("Офіційно") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                        label = { Text("Налаштування") }
                    )
                }
            }
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                when (selectedTab) {
                    0 -> ScheduleTab(
                        schedule = schedule,
                        settings = settings,
                        status = liveStatus,
                        nowEpochMillis = nowEpochMillis,
                        lastSyncMillis = lastSyncMillis,
                        isRefreshing = isRefreshing,
                        isOfflineMode = isOfflineMode,
                        lastDiffText = lastDiffText,
                        onDismissDiff = {
                            repository.clearLastDiff()
                            lastDiffText = null
                        },
                        onRefresh = { refreshSchedule(showToastOnError = true) },
                        onSelectQueue = { code ->
                            applySettings(settings.copy(selectedQueueCode = code))
                        },
                        onOpenQueueManager = { selectedTab = 2 },
                        onShareSchedule = {
                            val activeQueue = settings.savedQueues.firstOrNull {
                                it.code == settings.selectedQueueCode
                            } ?: settings.savedQueues.first()
                            val shareText = ScheduleCalculator.buildShareText(
                                schedule = schedule,
                                queue = activeQueue,
                                status = liveStatus
                            )
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Поділитися графіком"))
                        }
                    )

                    1 -> OfficialImageTab(
                        schedule = schedule,
                        repository = repository,
                        onOpenOfficialSite = {
                            val url = schedule.sourceUrl.ifBlank { BuildConfig.OFFICIAL_SITE_URL }
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            context.startActivity(intent)
                        }
                    )

                    else -> SettingsTab(
                        settings = settings,
                        hasNotificationPermission = hasNotificationPermission,
                        onUpdateSettings = { applySettings(it) },
                        onRequestNotificationPermission = onRequestNotificationPermission,
                        onSendTestNotification = {
                            if (!NotificationHelper.hasNotificationPermission(context)) {
                                onRequestNotificationPermission()
                            } else {
                                NotificationHelper.showNotification(
                                    context = context,
                                    channelId = NotificationHelper.CHANNEL_ALERTS,
                                    title = "⚡ Тестове сповіщення",
                                    body = "Сповіщення Волинь Світло v${BuildConfig.VERSION_NAME} працюють коректно!",
                                    notificationId = 9999
                                )
                            }
                        },
                        onRefreshNow = { refreshSchedule(showToastOnError = true) }
                    )
                }
            }
        }
    }
}
