package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun App() {
    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(Modifier.fillMaxSize()) {
            var config by remember { mutableStateOf(ConfigStore.load()) }
            var editing by remember { mutableStateOf(config.host.isBlank()) }
            if (editing) {
                SettingsScreen(
                    initial = config,
                    onCancel = if (config.host.isBlank()) null else ({ editing = false }),
                    onSave = {
                        ConfigStore.save(it)
                        config = it
                        editing = false
                    },
                )
            } else {
                LiveScreen(config, onSettings = { editing = true })
            }
        }
    }
}

@Composable
private fun LiveScreen(config: CameraConfig, onSettings: () -> Unit) {
    var quality by remember { mutableStateOf(Quality.HD) }
    var reconnect by remember { mutableIntStateOf(0) }
    var muted by remember { mutableStateOf(ConfigStore.muted) }
    var appClock by remember { mutableStateOf(ConfigStore.appClock) }
    val scope = rememberCoroutineScope()
    val controller = remember(config) {
        if (config.canControl) CameraController(createCameraControl(config.host, config.deviceId, config.localKey), scope) else null
    }
    var videoBroken by remember(config) { mutableStateOf(false) }
    // Se comprueba la cámara cada poco, para esconder o recuperar los botones solos
    LaunchedEffect(controller) {
        if (controller == null) return@LaunchedEffect
        var lost = false
        while (true) {
            controller.sync()
            if (controller.connected == true && lost) reconnect++  // ha vuelto: se reabre el vídeo
            lost = controller.connected == false
            delay(if (lost) 4_000 else 10_000)
        }
    }

    var notice by remember { mutableStateOf("") }
    val alerts = rememberAlerts { notice = it }

    val video: @Composable (Modifier) -> Unit = { modifier ->
        VideoArea(config, quality, reconnect, muted, appClock, controller, { videoBroken = it }, modifier)
    }
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        ControlPanel(
            controller, videoBroken, appClock,
            onAppClock = { appClock = it; ConfigStore.appClock = it },
            alerts, notice, modifier,
        )
    }

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > 800.dp) {
                Row(Modifier.fillMaxSize()) {
                    video(Modifier.weight(1f).fillMaxHeight())
                    panel(Modifier.width(360.dp).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    video(Modifier.weight(0.8f).fillMaxWidth())
                    panel(Modifier.weight(1.2f).fillMaxWidth())
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            BarButton(if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, if (muted) "Sin sonido" else "Sonido") {
                muted = !muted
                ConfigStore.muted = muted
            }
            BarButton(Icons.Filled.Hd, quality.label) { quality = if (quality == Quality.HD) Quality.SD else Quality.HD }
            BarButton(Icons.Filled.Refresh, "Reconectar") { reconnect++ }
            BarButton(Icons.Filled.Settings, "Ajustes", onSettings)
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, Modifier.size(28.dp))
            Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall)
        }
    }
}
