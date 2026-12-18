package ua.volyn.svitlo.tile

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import ua.volyn.svitlo.data.ScheduleCalculator
import ua.volyn.svitlo.data.ScheduleRepository
import ua.volyn.svitlo.data.SlotState
import ua.volyn.svitlo.worker.ScheduleSyncWorker

class SvitloTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        ScheduleSyncWorker.enqueueImmediate(this)
        refreshTileState()
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val repo = ScheduleRepository(this)
        val settings = repo.loadSettings()
        val schedule = repo.loadCachedSchedule()
        val activeQueue = settings.savedQueues.firstOrNull { it.code == settings.selectedQueueCode }
            ?: settings.savedQueues.first()

        val now = ScheduleCalculator.nowKyiv()
        val status = ScheduleCalculator.calculateLiveStatus(schedule, activeQueue.code, now)

        if (!schedule.today.available) {
            tile.state = Tile.STATE_INACTIVE
            tile.label = "${activeQueue.code} • Немає даних"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "Натисніть для оновлення"
            }
        } else {
            val stateWord = when (status.currentState) {
                SlotState.ON -> "Світло є"
                SlotState.OFF -> "Вимкнено"
                SlotState.MAYBE -> "Можливе"
            }
            tile.state = if (status.currentState == SlotState.ON) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = "${activeQueue.code} • $stateWord"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val nextMillis = status.nextChangeEpochMillis
                val nextLabel = status.nextChangeTimeLabel
                tile.subtitle = if (nextMillis != null && nextLabel != null) {
                    val shortRemain = ScheduleCalculator.formatShortDuration(
                        nextMillis - now.toInstant().toEpochMilli()
                    )
                    "до $nextLabel ($shortRemain)"
                } else {
                    "Змін немає"
                }
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, SvitloTileService::class.java)
                )
            } catch (_: Exception) {
                // Ігноруємо, якщо плитка ще не додана користувачем
            }
        }
    }
}
