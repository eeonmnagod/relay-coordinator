package com.discom.relaycoordinator

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.discom.relaycoordinator.ui.RelayCoordinatorApp
import com.discom.relaycoordinator.ui.theme.RelayCoordinatorTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RelayCoordinatorTheme {
                RelayCoordinatorApp()
            }
        }
    }
}
