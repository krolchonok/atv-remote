package org.ushastoe.atvremote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.ushastoe.atvremote.ui.AtvRemoteTheme
import org.ushastoe.atvremote.ui.RemoteApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AtvRemoteTheme {
                RemoteApp()
            }
        }
    }
}
