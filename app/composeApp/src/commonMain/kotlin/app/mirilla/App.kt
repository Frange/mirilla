package app.mirilla

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Colores sobrios, al estilo de las apps de Apple: negro suave, grises y un azul claro como acento. */
private val MirillaColors = darkColorScheme(
    primary = Color(0xFF0A84FF), onPrimary = Color.White,
    secondaryContainer = Color(0xFF3A3A3C), onSecondaryContainer = Color.White,
    background = Color(0xFF000000), onBackground = Color.White,
    surface = Color(0xFF1C1C1E), onSurface = Color.White,
    surfaceVariant = Color(0xFF2C2C2E), onSurfaceVariant = Color(0xFFD1D1D6),
)

@Composable
fun App() {
    MaterialTheme(colorScheme = MirillaColors) {
        Surface(Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxSize()) {
            var config by remember { mutableStateOf(ConfigStore.load()) }
            var editing by remember { mutableStateOf(config.host.isBlank()) }
            // En el wifi de casa, la conexión de la cámara se pide sola a los servidores
            LaunchedEffect(Unit) {
                val home = runCatching { fetchHomeConfig() }.getOrNull() ?: return@LaunchedEffect
                if (home != config) {
                    if (config.host.isBlank()) editing = false
                    ConfigStore.save(home)
                    config = home
                }
            }
            if (editing) {
                Box(Modifier.safeDrawingPadding()) {
                    SettingsScreen(
                        initial = config,
                        onCancel = if (config.host.isBlank()) null else ({ editing = false }),
                        onSave = {
                            ConfigStore.save(it)
                            config = it
                            editing = false
                        },
                    )
                }
            } else {
                LiveScreen(config, onSettings = { editing = true })
            }
            UpdateBanner(Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(8.dp))
          }
        }
    }
}

@Composable
internal fun LiveScreen(config: CameraConfig, onSettings: () -> Unit) {
    var quality by remember { mutableStateOf(ConfigStore.quality) }
    var reconnect by remember { mutableIntStateOf(0) }
    var fullscreen by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(ConfigStore.muted) }
    var full by remember { mutableStateOf(ConfigStore.fullMode) }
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
            delay(if (lost) 4_000 else if (controller.unstable) 2_000 else 10_000)
        }
    }

    var notice by remember { mutableStateOf("") }
    val alerts = rememberAlerts { notice = it }  // al abrir la app, el móvil se da de alta solo en los servidores de casa

    val video: @Composable (Modifier) -> Unit = { modifier ->
        VideoArea(
            config, quality, reconnect, muted, controller, full, { videoBroken = it },  // arrastrar para mover: solo en modo debug
            onDoubleTap = { fullscreen = !fullscreen }, modifier,
        )
    }
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        ControlPanel(
            controller, videoBroken, full, alerts,
            notice, modifier,
        )
    }

    Fullscreen(fullscreen, onExit = { fullscreen = false })
    val bar: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BarButton(if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, if (muted) "Sin sonido" else "Sonido") {
                muted = !muted
                ConfigStore.muted = muted
            }
            BarButton(Icons.Filled.Hd, quality.label) {
                quality = if (quality == Quality.HD) Quality.SD else Quality.HD
                ConfigStore.quality = quality
            }
            BarButton(Icons.Filled.Settings, "Ajustes", onSettings)
        }
    }
    LiveLayout(
        fullscreen,
        video = { video(Modifier.fillMaxSize()) },
        panel = { panel(Modifier.fillMaxSize()) },
        bar = bar,
        modifier = if (fullscreen) Modifier else Modifier.safeDrawingPadding(),
    )
}

@Composable
private fun RowScope.BarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, Modifier.weight(1f), shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, Modifier.size(32.dp))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        }
    }
}
