package org.ushastoe.atvremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.ushastoe.atvremote.RemoteAction

/**
 * The buttons themselves. Shared by both transports so the remote feels identical
 * whichever way the commands travel.
 */
@Composable
fun ColumnScope.RemotePad(onAction: (RemoteAction) -> Unit) {
    KeyRow {
        IconKey(
            icon = MediaIcon.Power,
            onPress = { onAction(RemoteAction.Power) },
            modifier = Modifier.weight(1f).height(56.dp),
            container = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
        LabelKey("Тихо", { onAction(RemoteAction.Mute) }, Modifier.weight(1f).height(56.dp))
        LabelKey("Поиск", { onAction(RemoteAction.Search) }, Modifier.weight(1f).height(56.dp))
        LabelKey("Настр.", { onAction(RemoteAction.Settings) }, Modifier.weight(1f).height(56.dp))
    }

    DPad(
        onDirection = { arrow ->
            onAction(
                when (arrow) {
                    Arrow.Up -> RemoteAction.Up
                    Arrow.Down -> RemoteAction.Down
                    Arrow.Left -> RemoteAction.Left
                    Arrow.Right -> RemoteAction.Right
                }
            )
        },
        onCenter = { onAction(RemoteAction.Ok) },
        modifier = Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(0.9f).sizeIn(maxWidth = 340.dp),
    )

    KeyRow {
        LabelKey("Назад", { onAction(RemoteAction.Back) }, Modifier.weight(1f).height(56.dp))
        LabelKey("Дом", { onAction(RemoteAction.Home) }, Modifier.weight(1f).height(56.dp))
        LabelKey("Апп", { onAction(RemoteAction.Apps) }, Modifier.weight(1f).height(56.dp))
        LabelKey("Меню", { onAction(RemoteAction.Menu) }, Modifier.weight(1f).height(56.dp))
    }

    KeyRow {
        IconKey(MediaIcon.Rewind, { onAction(RemoteAction.Rewind) }, Modifier.weight(1f).height(56.dp))
        IconKey(
            icon = MediaIcon.PlayPause,
            onPress = { onAction(RemoteAction.PlayPause) },
            modifier = Modifier.weight(1.4f).height(56.dp),
            container = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        IconKey(MediaIcon.Forward, { onAction(RemoteAction.Forward) }, Modifier.weight(1f).height(56.dp))
    }

    KeyRow {
        LabelKey("Громче", { onAction(RemoteAction.VolumeUp) }, Modifier.weight(1f).height(56.dp), repeat = true)
        LabelKey("Тише", { onAction(RemoteAction.VolumeDown) }, Modifier.weight(1f).height(56.dp), repeat = true)
    }
}

/** Standard vertical layout shared by the remote screens. */
@Composable
fun RemoteColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}
