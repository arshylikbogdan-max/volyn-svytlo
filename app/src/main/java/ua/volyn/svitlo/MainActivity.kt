package ua.volyn.svitlo

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ua.volyn.svitlo.notifications.NotificationHelper
import ua.volyn.svitlo.ui.MainApp
import ua.volyn.svitlo.worker.ScheduleSyncWorker

class MainActivity : ComponentActivity() {

    private var hasNotifPermission by mutableStateOf(true)

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        NotificationHelper.ensureChannels(this)
        ScheduleSyncWorker.enqueuePeriodic(this)

        hasNotifPermission = NotificationHelper.hasNotificationPermission(this)
        if (!hasNotifPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            MainApp(
                hasNotificationPermission = hasNotifPermission,
                onRequestNotificationPermission = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        hasNotifPermission = NotificationHelper.hasNotificationPermission(this)
    }
}
