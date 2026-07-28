package org.ushastoe.atvremote.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ushastoe.atvremote.RemoteViewModel

@Composable
fun RemoteApp(viewModel: RemoteViewModel = viewModel()) {
    val host by viewModel.host.collectAsStateWithLifecycle()
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val currentHost = host
        when {
            currentHost == null -> DevicesScreen(
                devices = devices,
                onConnect = viewModel::connect,
            )

            else -> RemoteScreen(
                state = connection,
                host = currentHost,
                onAction = viewModel::sendAction,
                onEdit = viewModel::typeEdit,
                onRetry = viewModel::retry,
                onDisconnect = viewModel::disconnect,
            )
        }
    }

    message?.let { text ->
        AlertDialog(
            onDismissRequest = viewModel::dismissMessage,
            title = { Text("Не получилось") },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = viewModel::dismissMessage) { Text("Понятно") } },
        )
    }
}
