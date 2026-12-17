package app.dualaudio.ui.theme

import androidx.compose.ui.graphics.Color

/** The app's colours: ink and orange from the launcher icon, in a light and a dark version. */
object TactileColors {
    /** Set when the activity is created; Android recreates it when the phone switches theme. */
    var dark = false

    private fun pick(light: Long, darkValue: Long) = Color(if (dark) darkValue else light)

    // Surfaces
    val Background get() = pick(0xFFF2F3F5, 0xFF0F1215)
    val Surface get() = pick(0xFFFFFFFF, 0xFF1A1E23)
    val SurfaceElevated get() = pick(0xFFFFFFFF, 0xFF21262C)
    val WellDeep get() = pick(0xFFE4E7EA, 0xFF2C3239)
    val Border get() = pick(0xFFDCE0E4, 0xFF2C3239)
    val BorderStrong get() = pick(0xFF9AA1AA, 0xFF5E6772)

    // Text
    val Ink get() = pick(0xFF15181C, 0xFFF1F3F5)
    val OnInk get() = pick(0xFFFFFFFF, 0xFF15181C)
    val InkMuted get() = pick(0xFF565D66, 0xFFA9B1BB)

    // Accents
    val Orange get() = pick(0xFFCF4417, 0xFFFF7F4D)
    val OnOrange get() = pick(0xFFFFFFFF, 0xFF1D0A02)
    val OrangeSoft get() = pick(0xFFFCE8DF, 0xFF3A2015)
    val OrangeInk get() = pick(0xFF7A2A10, 0xFFFFC7AF)
    val Green get() = pick(0xFF1F7A48, 0xFF62CE90)
    val GreenSoft get() = pick(0xFFDDF1E5, 0xFF173525)
    val GreenInk get() = pick(0xFF155C35, 0xFFA9E7C3)
}
