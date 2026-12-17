package app.mirilla

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

fun main() = application {
    ServerPreferred.wrap = { ServerControl(it) }  // los botones de la cámara pasan por los servidores de casa
    val state = rememberWindowState(width = 1200.dp, height = 760.dp)
    var before by remember { mutableStateOf<WindowPlacement?>(null) }
    LaunchedEffect(DesktopFullscreen.active) {
        if (DesktopFullscreen.active) {
            before = state.placement
            state.placement = WindowPlacement.Fullscreen
        } else {
            before?.let { state.placement = it }
            before = null
        }
    }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Mirilla",
        icon = painterResource("icon.png"),
        state = state,
        onPreviewKeyEvent = {
            val leave = it.key == Key.Escape && DesktopFullscreen.active
            if (leave) DesktopFullscreen.exit()
            leave
        },
    ) {
        // En el ordenador todo se ve pequeño: se amplía un tercio (iconos, botones y letras)
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density * 1.35f, density.fontScale)) {
            App()
        }
    }
}
