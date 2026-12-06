package com.dakotaridge.evs.controller

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
        // Android's own bars (Back, Home, Recents, or the gesture bar) stay on screen, light
        // on a dark backing so they show on the app's dark background; the app keeps clear of them.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.argb(0xCC, 0x0B, 0x11, 0x20)),
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = true
        showSystemBars()
        readShare(intent)
        setContent {
            val ui by vm.uiState.collectAsStateWithLifecycle()
            EvsTheme { ControlScreen(ui, vm, shared, vm.errors) }
        }
    }

    override fun onResume() { super.onResume(); showSystemBars(); TabletLock.apply(this) }

    private var powerWatcher: android.content.BroadcastReceiver? = null
    override fun onStart() { super.onStart(); powerWatcher = TabletLock.powerWatcher(this) }
    override fun onStop() { super.onStop(); powerWatcher?.let { runCatching { unregisterReceiver(it) } }; powerWatcher = null }

    /** Some tablets hide the navigation bar for "full screen" apps: this app isn't one. */
    private fun showSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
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
