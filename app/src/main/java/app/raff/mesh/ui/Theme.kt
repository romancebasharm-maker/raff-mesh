package app.raff.mesh.ui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import app.raff.mesh.R

val Paper = Color(0xFFF7F5EF)
val Low = Color(0xFFEFEBE2)
val Ink = Color(0xFF2E2521)
val Mute = Color(0xFF6B6058)
val Wine = Color(0xFF7A1F2B)
val Rose = Color(0xFFF6DEDC)
val DeepRose = Color(0xFFEFC9C7)
val Ok = Color(0xFF2F6D53)

private val Plex = FontFamily(
    Font(R.font.plex_regular, FontWeight.Normal), Font(R.font.plex_medium, FontWeight.Medium),
    Font(R.font.plex_semibold, FontWeight.SemiBold), Font(R.font.plex_bold, FontWeight.Bold),
)

private fun style(size: TextUnit, line: TextUnit, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Plex, fontSize = size, lineHeight = line, fontWeight = weight)

@Composable
fun RaffTheme(content: @Composable () -> Unit) = MaterialExpressiveTheme(
    colorScheme = lightColorScheme(
        primary = Wine, onPrimary = Color.White, primaryContainer = Rose, onPrimaryContainer = Wine,
        secondary = Wine, onSecondary = Color.White, secondaryContainer = Rose, onSecondaryContainer = Wine,
        background = Paper, onBackground = Ink, surface = Paper, onSurface = Ink,
        surfaceVariant = Low, onSurfaceVariant = Mute, surfaceContainer = Low, surfaceContainerHighest = Low,
        outline = Mute, outlineVariant = Low, error = Color(0xFF9B2C1F), onError = Color.White,
    ),
    motionScheme = MotionScheme.expressive(),
    typography = Typography(
        displaySmall = style(34.sp, 46.sp, FontWeight.Bold),
        headlineSmall = style(22.sp, 32.sp, FontWeight.Bold),
        titleMedium = style(17.sp, 26.sp, FontWeight.SemiBold),
        titleSmall = style(15.sp, 22.sp, FontWeight.SemiBold),
        bodyLarge = style(16.sp, 26.sp),
        bodyMedium = style(15.sp, 23.sp),
        bodySmall = style(13.sp, 20.sp),
        labelLarge = style(16.sp, 24.sp, FontWeight.SemiBold),
        labelMedium = style(13.sp, 19.sp, FontWeight.Medium),
        labelSmall = style(12.sp, 17.sp, FontWeight.Medium),
    ),
    content = content,
)
