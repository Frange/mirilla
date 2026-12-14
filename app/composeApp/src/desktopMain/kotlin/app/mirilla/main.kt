package app.mirilla

import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Mirilla",
        icon = painterResource("icon.png"),
        state = rememberWindowState(width = 1200.dp, height = 760.dp),
    ) {
        App()
    }
}
