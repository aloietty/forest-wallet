package com.bitcoinwallet.studio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.bitcoinwallet.studio.ui.ProjectListScreen
import com.bitcoinwallet.studio.ui.ProjectScreen
import com.bitcoinwallet.studio.ui.StudioPalette
import com.bitcoinwallet.studio.ui.StudioTheme
import com.bitcoinwallet.studio.ui.StudioThemeStore
import com.bitcoinwallet.studio.ui.StudioLockScreen
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StudioThemeStore.selected.value = StudioPalette.fromId(
            getSharedPreferences("studio_settings", MODE_PRIVATE).getString("palette", null)
        )
        val store = ProjectStore(filesDir)
        setContent {
            StudioTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    StudioAppRoot(store, filesDir)
                }
            }
        }
    }
}

@Composable
private fun StudioAppRoot(store: ProjectStore, filesDir: File) {
    var lock by remember { mutableStateOf(StudioSecurity.initialLockState(filesDir)) }
    var screen by remember { mutableStateOf<Screen>(Screen.List) }

    // Re-lock when the app goes to the background (if configured).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && lock.enabled && lock.lockOnBackground) {
                lock = lock.copy(locked = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (lock.enabled && lock.locked) {
        StudioLockScreen(
            isPin = lock.type == "pin",
            onVerify = { StudioSecurity.verify(filesDir, it) },
            onUnlock = { lock = lock.copy(locked = false) },
        )
        return
    }

    fun securityChanged() {
        lock = StudioSecurity.initialLockState(filesDir).copy(locked = false)
    }

    when (val s = screen) {
        is Screen.List -> ProjectListScreen(
            store,
            filesDir = filesDir,
            onOpen = { screen = Screen.Project(it) },
            onSecurityChanged = { securityChanged() },
        )
        is Screen.Project -> ProjectScreen(store, s.id, onBack = { screen = Screen.List })
    }
}

private sealed interface Screen {
    data object List : Screen
    data class Project(val id: String) : Screen
}
