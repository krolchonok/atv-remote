package org.ushastoe.atvremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.ushastoe.atvremote.RemoteAction
import org.ushastoe.atvremote.adb.AdbRemote

@Composable
fun RemoteScreen(
    state: AdbRemote.State,
    host: String,
    onAction: (RemoteAction) -> Unit,
    onEdit: (deleteCount: Int, insert: String) -> Unit,
    onRetry: () -> Unit,
    onDisconnect: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var keyboardOpen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(state.deviceName ?: host, style = MaterialTheme.typography.titleMedium)
                        StatusLine(state)
                    }
                },
                actions = {
                    TextButton(
                        onClick = { keyboardOpen = true },
                        enabled = state.status == AdbRemote.Status.Connected,
                    ) { Text("Клавиатура") }
                    IconButton(onClick = { menuOpen = true }) {
                        Text("⋮", style = MaterialTheme.typography.titleLarge)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Другая приставка") },
                            onClick = { menuOpen = false; onDisconnect() },
                        )
                    }
                },
            )
        },
    ) { padding ->
        RemoteColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            if (state.status == AdbRemote.Status.Failed || state.status == AdbRemote.Status.AuthRequired) {
                TroubleCard(message = state.error, onRetry = onRetry)
            }

            RemotePad(onAction)
        }
    }

    if (keyboardOpen) {
        LiveKeyboardDialog(
            dropped = state.droppedCharacters,
            onEdit = onEdit,
            onEnter = { onAction(RemoteAction.Ok) },
            onDismiss = { keyboardOpen = false },
        )
    }
}

@Composable
private fun TroubleCard(message: String?, onRetry: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = message ?: "Нет связи с приставкой",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(onClick = onRetry) { Text("Повторить") }
        }
    }
}

@Composable
private fun StatusLine(state: AdbRemote.State) {
    val (color, label) = when (state.status) {
        AdbRemote.Status.Connected -> MaterialTheme.colorScheme.primary to "Подключено"
        AdbRemote.Status.Connecting -> MaterialTheme.colorScheme.tertiary to "Подключаюсь…"
        AdbRemote.Status.AuthRequired -> MaterialTheme.colorScheme.error to "Нужно разрешить отладку"
        AdbRemote.Status.Failed -> MaterialTheme.colorScheme.error to "Нет связи"
        AdbRemote.Status.Disconnected -> Color.Gray to "Отключено"
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatusDot(color)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Types straight onto the box as you go.
 *
 * The field keeps its own copy of what has been sent and forwards only the difference,
 * which is what makes autocorrect and word replacement work: the IME rewriting a whole
 * word simply becomes "delete N, insert M".
 */
@Composable
private fun LiveKeyboardDialog(
    dropped: Boolean,
    onEdit: (deleteCount: Int, insert: String) -> Unit,
    onEnter: () -> Unit,
    onDismiss: () -> Unit,
) {
    var sent by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboard?.show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Клавиатура") },
        text = {
            Column {
                Text(
                    text = "Печатается сразу на приставке. Откройте там поле ввода.\n" +
                        "Приставка принимает только латиницу, цифры и знаки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (dropped) {
                    Text(
                        text = "Кириллица пропущена — приставка её не поддерживает.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                OutlinedTextField(
                    value = sent,
                    onValueChange = { updated ->
                        val common = commonPrefixLength(sent, updated)
                        onEdit(sent.length - common, updated.substring(common))
                        sent = updated
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = {
                            onEnter()
                            // The box's field has taken the text; start counting afresh
                            // without sending backspaces for what is no longer there.
                            sent = ""
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .focusRequester(focusRequester),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } },
    )
}

private fun commonPrefixLength(before: String, after: String): Int {
    val limit = minOf(before.length, after.length)
    var i = 0
    while (i < limit && before[i] == after[i]) i++
    return i
}
