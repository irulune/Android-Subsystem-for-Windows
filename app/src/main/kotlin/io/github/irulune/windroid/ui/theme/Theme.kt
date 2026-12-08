package io.github.irulune.windroid.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val WinDroidTeal = Color(0xFF0F4C5C)
val WinDroidMint = Color(0xFF7FE0C3)
val WinDroidSlate = Color(0xFF132229)
val WinDroidSurfaceDark = Color(0xFF0E171B)
val WinDroidCardDark = Color(0xFF17262D)
val WinDroidAmber = Color(0xFFFFB74D)
val WinDroidCoral = Color(0xFFEF5350)

private val DarkColors = darkColorScheme(
    primary = WinDroidMint,
    onPrimary = Color(0xFF05241D),
    primaryContainer = WinDroidTeal,
    onPrimaryContainer = Color(0xFFD7FFF3),
    secondary = Color(0xFF81C3D7),
    onSecondary = Color(0xFF062530),
    background = WinDroidSurfaceDark,
    onBackground = Color(0xFFE6F0F2),
    surface = WinDroidSurfaceDark,
    onSurface = Color(0xFFE6F0F2),
    surfaceVariant = WinDroidCardDark,
    onSurfaceVariant = Color(0xFFB3C5CB),
    error = WinDroidCoral,
)

private val LightColors = lightColorScheme(
    primary = WinDroidTeal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFF6EB),
    onPrimaryContainer = Color(0xFF072B35),
    secondary = Color(0xFF2B6F82),
    onSecondary = Color.White,
    background = Color(0xFFF4F8F9),
    onBackground = Color(0xFF102026),
    surface = Color.White,
    onSurface = Color(0xFF102026),
    surfaceVariant = Color(0xFFE3EEF1),
    onSurfaceVariant = Color(0xFF3E555E),
    error = Color(0xFFBA1A1A),
)

@Composable
fun WinDroidTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
