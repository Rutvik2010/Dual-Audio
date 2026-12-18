package app.dualaudio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
fun DualAudioTheme(content: @Composable () -> Unit) {
    val base = if (TactileColors.dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colorScheme = base.copy(
            primary = TactileColors.Orange,
            onPrimary = TactileColors.OnOrange,
            primaryContainer = TactileColors.OrangeSoft,
            onPrimaryContainer = TactileColors.OrangeInk,
            secondaryContainer = TactileColors.OrangeSoft,
            onSecondaryContainer = TactileColors.OrangeInk,
            error = TactileColors.Orange,
            background = TactileColors.Background,
            onBackground = TactileColors.Ink,
            surface = TactileColors.Surface,
            onSurface = TactileColors.Ink,
            surfaceVariant = TactileColors.WellDeep,
            onSurfaceVariant = TactileColors.InkMuted,
            surfaceContainer = TactileColors.Surface,
            outline = TactileColors.BorderStrong,
            outlineVariant = TactileColors.Border
        ),
        typography = AppTypography,
        content = content
    )
}

private val AppTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 35.sp,
        letterSpacing = (-0.5).sp
    ),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 27.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 16.sp)
)

// Keeps digits from jumping around while a value changes.
val Mono = FontFamily.Monospace
