package app.dualaudio.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Hardware dark color scheme — no dynamic color, forced dark
private val DarkColorScheme = darkColorScheme(
    primary = HardwareColors.Amber,
    primaryContainer = HardwareColors.AmberDim,
    onPrimary = HardwareColors.TextOnAccent,
    onPrimaryContainer = HardwareColors.TextPrimary,
    secondary = HardwareColors.Green,
    secondaryContainer = HardwareColors.GreenDim,
    onSecondary = HardwareColors.TextOnAccent,
    onSecondaryContainer = HardwareColors.TextPrimary,
    tertiary = HardwareColors.Blue,
    tertiaryContainer = HardwareColors.BlueDim,
    onTertiary = HardwareColors.TextOnAccent,
    onTertiaryContainer = HardwareColors.TextPrimary,
    error = HardwareColors.Red,
    errorContainer = HardwareColors.RedDim,
    onError = Color.White,
    onErrorContainer = HardwareColors.TextPrimary,
    background = HardwareColors.Background,
    onBackground = HardwareColors.TextPrimary,
    surface = HardwareColors.Panel,
    onSurface = HardwareColors.TextPrimary,
    surfaceVariant = HardwareColors.PanelElevated,
    onSurfaceVariant = HardwareColors.TextSecondary,
    outline = HardwareColors.Hairline,
    outlineVariant = HardwareColors.Hairline.copy(alpha = 0.6f),
    scrim = Color.Black,
    inverseSurface = HardwareColors.SilverPanel,
    inverseOnSurface = HardwareColors.SilverTextPrimary,
    inversePrimary = HardwareColors.Amber
)

// Tactile Field Gear warm putty color scheme
private val TactileColorScheme = lightColorScheme(
    primary = TactileColors.Orange,
    primaryContainer = TactileColors.OrangeSoft,
    onPrimary = Color.White,
    onPrimaryContainer = TactileColors.OrangeInk,
    secondary = TactileColors.Green,
    secondaryContainer = TactileColors.GreenSoft,
    onSecondary = Color.White,
    onSecondaryContainer = TactileColors.GreenInk,
    tertiary = TactileColors.Ink,
    tertiaryContainer = TactileColors.Well,
    onTertiary = TactileColors.SurfaceElevated,
    onTertiaryContainer = TactileColors.Ink,
    error = TactileColors.Orange,
    errorContainer = TactileColors.OrangeSoft,
    onError = Color.White,
    onErrorContainer = TactileColors.OrangeInk,
    background = TactileColors.Background,
    onBackground = TactileColors.Ink,
    surface = TactileColors.Surface,
    onSurface = TactileColors.Ink,
    surfaceVariant = TactileColors.Well,
    onSurfaceVariant = TactileColors.InkMuted,
    outline = TactileColors.BorderStrong,
    outlineVariant = TactileColors.Border,
    scrim = Color.Black,
    inverseSurface = TactileColors.Ink,
    inverseOnSurface = TactileColors.SurfaceElevated,
    inversePrimary = TactileColors.Orange
)

@Composable
fun DualAudioTheme(
    darkTheme: Boolean = false,       // Default to Tactile Field Gear warm putty palette
    dynamicColor: Boolean = false,    // No Material You theming
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else TactileColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

// Mono-space numerals + Inter for UI — no serif, no rounded
val Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 44.sp,
        letterSpacing = (-0.02).sp
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        letterSpacing = (-0.015).sp
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        letterSpacing = 0.sp
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 24.sp,
        letterSpacing = 0.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        letterSpacing = 0.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        letterSpacing = 0.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        letterSpacing = 0.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        letterSpacing = 0.015.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        letterSpacing = 0.1.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 0.15.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 8.sp,
        letterSpacing = 0.2.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        letterSpacing = 0.02.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        letterSpacing = 0.02.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp,
        letterSpacing = 0.03.sp
    )
)

// Monospace style for numerals (VU meter, timers, versions, dB)
val Mono = FontFamily.Monospace