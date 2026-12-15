package app.dualaudio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.dualaudio.data.AppUpdate
import app.dualaudio.data.UpdateState
import app.dualaudio.ui.theme.TactileColors

/** Offers a new version, then shows the download. Android's own screen asks for the final install. */
@Composable
fun UpdateDialog(state: UpdateState, onUpdate: (AppUpdate) -> Unit, onLater: () -> Unit) {
    val update = when (state) {
        is UpdateState.Available -> state.update
        is UpdateState.Downloading -> state.update
        is UpdateState.Failed -> state.update
        is UpdateState.ReadyToInstall, UpdateState.None -> return
    }
    val downloading = state as? UpdateState.Downloading

    AlertDialog(
        onDismissRequest = { if (downloading == null) onLater() },
        containerColor = TactileColors.SurfaceElevated,
        titleContentColor = TactileColors.Ink,
        textContentColor = TactileColors.InkMuted,
        title = { Text(if (downloading != null) "Downloading update" else "New version available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    downloading != null -> {
                        Text("Dual Audio ${update.version} · ${downloading.percent}%")
                        LinearProgressIndicator(
                            progress = { downloading.percent / 100f },
                            color = TactileColors.Orange,
                            trackColor = TactileColors.WellDeep,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    state is UpdateState.Failed -> Text(state.message)
                    else -> Text(
                        "Dual Audio ${update.version} is ready to download " +
                            "(${(update.sizeBytes + 500_000) / 1_000_000} MB). " +
                            "Android will ask you to confirm before installing it."
                    )
                }
            }
        },
        confirmButton = {
            if (downloading == null) {
                TextButton(onClick = { onUpdate(update) }) {
                    Text(if (state is UpdateState.Failed) "Try again" else "Update", color = TactileColors.Orange)
                }
            }
        },
        dismissButton = {
            if (downloading == null) {
                TextButton(onClick = onLater) { Text("Later", color = TactileColors.Ink) }
            }
        }
    )
}
