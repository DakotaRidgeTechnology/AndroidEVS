package com.dakotaridge.evs.controller

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: ControllerViewModel by viewModels()
    /** Text shared into the app from YouTube, Chrome and so on. */
    private val shared = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readShare(intent)
        setContent {
            val ui by vm.uiState.collectAsStateWithLifecycle()
            MaterialTheme(colorScheme = darkColorScheme()) { ControlScreen(ui, vm, shared, vm.errors) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readShare(intent)
    }

    private fun readShare(intent: Intent?) {
        // Installer shortcut: adb shell am start -n <pkg>/.MainActivity --es hub ws://10.0.0.5:8080/ws
        intent?.getStringExtra("hub")?.let { vm.hubLocator.setManual(it) }
        if (intent?.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT)?.let { shared.value = it }
    }
}
