package com.winoid.desktop.apps.x11

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.winoid.desktop.apps.x11.integration.X11Integration

/** XP desktop content. The desktop owns outer chrome, bounds, minimize and focus. */
@Composable
fun WinoidX11Content(
    modifier: Modifier = Modifier,
    onClose: () -> Unit = {},
    onFullscreen: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    X11Integration.initialize(context)
    DisposableEffect(Unit) {
        onDispose {
            // Minimize/unmount only detaches rendering. Explicit closeWindow ends the session.
            X11FitClient.stop()
        }
    }
    Box(modifier.fillMaxSize()) {
        X11DisplayLayer(
            embedded = true,
            onClose = onClose,
            onFullscreen = onFullscreen
        )
        X11SettingsDialog()
    }
}

/** Alias for simple native overlay hosts. */
@Composable
fun X11WindowContent(modifier: Modifier = Modifier) = WinoidX11Content(modifier)
