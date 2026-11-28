package app.dualaudio.ui.theme

import androidx.compose.ui.graphics.Color

// Tactile Field Gear palette — warm matte putty, recessed wells, crisp ink, single burnt-orange accent
object TactileColors {
    // Surfaces
    val Background = Color(0xFFECE9E1)        // Warm matte putty
    val Surface = Color(0xFFF4F2EC)           // Raised control panel
    val SurfaceElevated = Color(0xFFFAF8F4)   // Active toggle / fader thumb
    val Well = Color(0xFFE3E0D6)              // Recessed schematic / ruler well
    val WellDeep = Color(0xFFDFDCD2)          // Segmented track / dock background
    val Dock = Color(0xFFE5E2D9)              // Bottom transport bar

    // Borders / Hairlines
    val Border = Color(0xFFD2CEC3)
    val BorderStrong = Color(0xFFCCC7BB)
    val Divider = Color(0xFFE0DDD4)
    val TrackInactive = Color(0xFFD8D4CA)
    val MeterUnlit = Color(0xFFBEB9AD)

    // Ink / Text
    val Ink = Color(0xFF181715)               // Primary ink & dark CTA
    val InkMuted = Color(0xFF6E6A61)          // Secondary labels
    val InkSubtle = Color(0xFF8A857B)         // Scale ticks & micro readouts

    // Functional Accents (only 2 chromatic accents)
    val Orange = Color(0xFFD94E1F)            // Primary start CTA, BT boost, sync needle
    val OrangeSoft = Color(0xFFF7ECE8)        // Warning banner fill
    val OrangeBorder = Color(0xFFDFB9AC)
    val OrangeInk = Color(0xFF7F2912)

    val Green = Color(0xFF2E7D4F)             // Connected hardware dot
    val GreenSoft = Color(0xFFD7E8DC)         // LIVE badge background
    val GreenInk = Color(0xFF1D5E36)
}

// Legacy hardware palette preserved so existing screen sections compile between migration steps
object HardwareColors {

    // Base surfaces
    val Background = Color(0xFF0B0B0C)
    val Panel = Color(0xFF111112)
    val PanelElevated = Color(0xFF18181A)
    val Hairline = Color(0xFF2A2A2C)

    // Text
    val TextPrimary = Color(0xFFF2EFE9)
    val TextSecondary = Color(0xFF8E8B86)
    val TextMuted = Color(0xFF5C5A57)
    val TextOnAccent = Color(0xFF0A0A0A)

    // Accent
    val Amber = Color(0xFFE7B54A)
    val AmberDim = Color(0xFFE7B54A).copy(alpha = 0.12f)
    val AmberHot = Color(0xFFF0C76A)

    // Status LEDs
    val Green = Color(0xFF8FE0A2)
    val GreenDim = Color(0xFF8FE0A2).copy(alpha = 0.12f)
    val Red = Color(0xFFE4574B)
    val RedDim = Color(0xFFE4574B).copy(alpha = 0.12f)
    val Blue = Color(0xFF7FC0E8)
    val BlueDim = Color(0xFF7FC0E8).copy(alpha = 0.12f)

    // Meter segments
    val MeterLow = Color(0xFF8FE0A2)
    val MeterMid = Color(0xFFF0C76A)
    val MeterHigh = Color(0xFFE4574B)

    // Silver theme
    val SilverBackground = Color(0xFFE7E1D6)
    val SilverPanel = Color(0xFFFAF8F2)
    val SilverHairline = Color(0xFFDAD4C8)
    val SilverTextPrimary = Color(0xFF141210)
    val SilverTextSecondary = Color(0xFF6E6A63)
    val SilverTextMuted = Color(0xFF9E9A93)
}
