package ua.volyn.svitlo.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val StatusOnColor = Color(0xFF22C55E)
val StatusOffColor = Color(0xFFEF4444)
val StatusMaybeColor = Color(0xFFF59E0B)

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFFFACC15),
    onPrimary = Color(0xFF1C1917),
    primaryContainer = Color(0xFF3F3507),
    onPrimaryContainer = Color(0xFFFEF08A),
    secondary = Color(0xFF94A3B8),
    background = Color(0xFF0B1120),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B)
)

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFFCA8A04),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFEF9C3),
    onPrimaryContainer = Color(0xFF422006),
    secondary = Color(0xFF475569),
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE2E8F0)
)

@Composable
fun VolynSvitloTheme(
    themeMode: Int,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }

    val context = LocalContext.current
    val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (darkTheme) FallbackDarkColors else FallbackLightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
