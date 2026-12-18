package app.dualaudio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.dualaudio.ui.theme.TactileColors
import kotlin.math.roundToInt

/** Material icon outlines, drawn from path data so the app needs no icon library. */
internal object AppIcons {
    val Headphones = icon("M12 1c-4.97 0-9 4.03-9 9v7c0 1.66 1.34 3 3 3h3v-8H5v-2c0-3.87 3.13-7 7-7s7 3.13 7 7v2h-4v8h3c1.66 0 3-1.34 3-3v-7c0-4.97-4.03-9-9-9z")
    val Phone = icon("M17 1.01L7 1c-1.1 0-2 .9-2 2v18c0 1.1.9 2 2 2h10c1.1 0 2-.9 2-2V3c0-1.1-.9-1.99-2-1.99zM17 19H7V5h10v14z")
    val Settings = icon("M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z")
    val Play = icon("M8 5v14l11-7z")
    val Pause = icon("M6 19h4V5H6v14zm8-14v14h4V5h-4z")
    val Stop = icon("M6 6h12v12H6z")
    val Add = icon("M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val Back = icon("M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z", autoMirror = true)
    val Forward = icon("M10 6L8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z", autoMirror = true)
    val Music = icon("M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z")
    val Volume = icon("M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z")
    val Muted = icon("M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z")
    val Moon = icon("M12 3c-4.97 0-9 4.03-9 9s4.03 9 9 9 9-4.03 9-9c0-.46-.04-.92-.1-1.36-.98 1.37-2.58 2.26-4.4 2.26-2.98 0-5.4-2.42-5.4-5.4 0-1.81.89-3.42 2.26-4.4-.44-.06-.9-.1-1.36-.1z")
    val Timer = icon("M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z")

    private fun icon(path: String, autoMirror: Boolean = false): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror
        ).addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black)).build()
}

/** The one-sentence answer to "what is happening?" at the top of every tab. */
@Composable
internal fun Headline(title: String, body: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            color = TactileColors.Ink,
            modifier = Modifier.semantics { heading() }
        )
        if (body != null) {
            Text(text = body, style = MaterialTheme.typography.bodyLarge, color = TactileColors.InkMuted)
        }
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, TactileColors.Border),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

/** A tappable row with a title, an explanation and an optional action word on the right. */
@Composable
internal fun ActionRow(
    icon: ImageVector,
    title: String,
    body: String,
    action: String? = null,
    onClick: (() -> Unit)? = null
) {
    Surface(
        onClick = onClick ?: {},
        enabled = onClick != null,
        shape = RoundedCornerShape(20.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, TactileColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(icon, contentDescription = null, tint = TactileColors.InkMuted)
            TitleAndBody(title, body, Modifier.weight(1f))
            when {
                action != null -> Text(
                    text = action,
                    style = MaterialTheme.typography.labelLarge,
                    color = TactileColors.Orange
                )
                onClick != null -> Icon(AppIcons.Forward, contentDescription = null, tint = TactileColors.InkMuted)
            }
        }
    }
}

@Composable
internal fun TitleAndBody(title: String, body: String?, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = TactileColors.Ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (body != null) {
            Text(text = body, style = MaterialTheme.typography.bodyMedium, color = TactileColors.InkMuted)
        }
    }
}

/** Something the user should fix, with the button that fixes it. */
@Composable
internal fun Notice(text: String, action: String? = null, onClick: () -> Unit = {}) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = TactileColors.OrangeSoft,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(text = text, style = MaterialTheme.typography.bodyLarge, color = TactileColors.OrangeInk)
            if (action != null) SecondaryButton(text = action, onClick = onClick)
        }
    }
}

@Composable
internal fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    stop: Boolean = false
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (stop) TactileColors.Ink else TactileColors.Orange,
            contentColor = if (stop) TactileColors.OnInk else TactileColors.OnOrange
        ),
        modifier = modifier.fillMaxWidth().heightIn(min = 58.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, TactileColors.BorderStrong),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = TactileColors.Surface,
            contentColor = TactileColors.Ink
        ),
        // Narrow sides, so short labels stay on one line with large text.
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun IconBadge(icon: ImageVector, color: Color, size: Dp = 40.dp) {
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(color.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(size * 0.55f))
    }
}

/** Mute button, slider and number for one listener. Above 100% the sound is boosted. */
@Composable
internal fun VolumeRow(name: String, percent: Int, max: Int, color: Color, onChange: (Int) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    var beforeMute by rememberSaveable { mutableIntStateOf(80) }
    val value = dragged ?: percent.coerceIn(0, max).toFloat()
    val shown = value.roundToInt()

    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = {
                if (shown > 0) beforeMute = shown
                onChange(if (shown > 0) 0 else beforeMute)
            }
        ) {
            Icon(
                imageVector = if (shown == 0) AppIcons.Muted else AppIcons.Volume,
                contentDescription = if (shown == 0) "Unmute $name" else "Mute $name",
                tint = if (shown == 0) TactileColors.Orange else TactileColors.InkMuted
            )
        }
        Slider(
            value = value,
            onValueChange = {
                dragged = it
                onChange(it.roundToInt())
            },
            onValueChangeFinished = { dragged = null },
            valueRange = 0f..max.toFloat(),
            colors = sliderColors(color),
            modifier = Modifier.weight(1f).semantics { contentDescription = "$name volume" }
        )
        Text(
            text = "$shown%",
            style = MaterialTheme.typography.labelMedium,
            color = if (shown > 100) TactileColors.Orange else TactileColors.InkMuted,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 48.dp)
        )
    }
}

@Composable
internal fun sliderColors(color: Color) = SliderDefaults.colors(
    thumbColor = color,
    activeTrackColor = color,
    inactiveTrackColor = TactileColors.WellDeep
)
