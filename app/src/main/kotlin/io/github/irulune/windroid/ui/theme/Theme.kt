package io.github.irulune.windroid.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Kept for existing source compatibility while moving UI accent toward crisp ASW monochrome.
val WinDroidTeal = Color(0xFF151A20)
val WinDroidMint = Color(0xFFEAEFF4)
val WinDroidSlate = Color(0xFF12161B)
val WinDroidSurfaceDark = Color(0xFF0A0D10)
val WinDroidCardDark = Color(0xFF161B22)
val WinDroidAmber = Color(0xFFD7BA7D)
val WinDroidCoral = Color(0xFFE06C75)

// ASW & macOS-inspired window chrome colors
val AswObsidian = Color(0xFF0A0D10)
val AswChromeDark = Color(0xFF1B2027)
val AswChromeLight = Color(0xFFEFF2F5)
val AswWindowBgDark = Color(0xFF11151A)
val AswWindowBgLight = Color(0xFFFDFEFE)
val TrafficCloseRed = Color(0xFFFF5F57)
val TrafficMinYellow = Color(0xFFFEBC2E)
val TrafficMaxGreen = Color(0xFF28C840)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF2F5F8),
    onPrimary = Color(0xFF0A0D10),
    primaryContainer = Color(0xFF222831),
    onPrimaryContainer = Color(0xFFF2F5F8),
    secondary = Color(0xFFB4BFC9),
    onSecondary = Color(0xFF0E1318),
    background = AswObsidian,
    onBackground = Color(0xFFECEFF3),
    surface = AswObsidian,
    onSurface = Color(0xFFECEFF3),
    surfaceVariant = WinDroidCardDark,
    onSurfaceVariant = Color(0xFFA7B2BD),
    error = WinDroidCoral,
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF11151B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1E6EC),
    onPrimaryContainer = Color(0xFF11151B),
    secondary = Color(0xFF4F5B66),
    onSecondary = Color.White,
    background = Color(0xFFF5F7F9),
    onBackground = Color(0xFF11151B),
    surface = Color.White,
    onSurface = Color(0xFF11151B),
    surfaceVariant = Color(0xFFE8EDF2),
    onSurfaceVariant = Color(0xFF47535E),
    error = Color(0xFFBA1A1A),
)

@Composable
fun AswTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}

@Composable
fun WinDroidTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) = AswTheme(darkTheme = darkTheme, content = content)
