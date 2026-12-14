package app.mirilla

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Lo que la ventana (main.kt) necesita saber. */
internal object DesktopFullscreen {
    var active by mutableStateOf(false)
    var exit: () -> Unit = {}
}

@Composable
actual fun Fullscreen(active: Boolean, onExit: () -> Unit) {
    DisposableEffect(active) {
        DesktopFullscreen.active = active
        DesktopFullscreen.exit = onExit
        onDispose { DesktopFullscreen.active = false }
    }
}
