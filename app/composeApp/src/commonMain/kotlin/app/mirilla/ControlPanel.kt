package app.mirilla

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Nightlight
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Un botón de la rejilla. [help] se muestra debajo al pulsarlo. */
private class Tile(
    val icon: ImageVector,
    val label: String,
    val active: Boolean,
    val help: String,
    val onClick: () -> Unit,
)

@Composable
fun ControlPanel(
    controller: CameraController?,
    videoBroken: Boolean,
    alerts: Alerts?,
    notice: String,
    modifier: Modifier,
) {
    var help by remember { mutableStateOf("") }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (controller == null) {
            Text("Para mover la cámara y cambiar sus ajustes, rellena el Device ID y la local key en Ajustes.", Modifier.padding(8.dp))
        } else if (controller.connected == false || (videoBroken && !controller.privacy)) {
            Text(
                CONNECTION_ERROR, Modifier.padding(vertical = 32.dp),
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            )
        } else if (controller.connected == null) {
            Text("Conectando…", Modifier.padding(vertical = 32.dp))
        } else {
            PtzPad(onMove = controller::move, onStop = controller::stop, onRefresh = controller::refresh)
            TileGrid(tiles(controller, alerts) { help = it }, Modifier.fillMaxWidth())
            Text(
                notice.ifEmpty { help }.ifEmpty { "Arrastra el vídeo para mover la cámara. Doble toque o clic: pantalla completa" },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, minLines = 2, maxLines = 2,
            )
        }
        Text("Mirilla $APP_VERSION", style = MaterialTheme.typography.labelSmall)
    }
}

/** Solo aparecen las funciones que la cámara ha devuelto. */
private fun tiles(
    controller: CameraController,
    alerts: Alerts?,
    showHelp: (String) -> Unit,
): List<Tile> = buildList {
    val values = controller.values

    fun toggle(dp: Int, icon: ImageVector, label: String, help: String) {
        val on = values[dp] as? Boolean ?: return
        add(Tile(icon, label, on, help) {
            showHelp(help)
            controller.write(dp, !on)
        })
    }

    /** Cada pulsación pasa a la opción siguiente. */
    fun cycle(dp: Int, icon: ImageVector, label: String, help: String, options: List<String>, activeFrom: Int = 1) {
        val index = values[dp]?.toString()?.toIntOrNull() ?: return
        add(Tile(icon, "$label: ${options.getOrElse(index) { "?" }}", index >= activeFrom, help) {
            showHelp(help)
            controller.write(dp, "${(index + 1) % options.size}")
        })
    }

    toggle(Dp.PRIVACY, Icons.Filled.VisibilityOff, "Privacidad", "La cámara se gira y deja de grabar")
    cycle(Dp.NIGHT_VISION, Icons.Filled.Nightlight, "Noche", "Visión nocturna: automática, apagada o encendida", listOf("auto", "no", "sí"), activeFrom = 2)
    toggle(Dp.MOTION_DETECTION, Icons.Filled.DirectionsRun, "Detectar movimiento", "Avisa cuando algo se mueve")
    if (alerts != null) {
        val help = "Notificación en este móvil al haber movimiento, estando en el wifi de casa"
        add(Tile(Icons.Filled.PhoneAndroid, "Avisos al móvil", alerts.enabled, help) {
            showHelp(help)
            // sin detección en la cámara no habría nada que avisar
            if (!alerts.enabled && values[Dp.MOTION_DETECTION] == false) controller.write(Dp.MOTION_DETECTION, true)
            alerts.toggle()
        })
        if (alerts.enabled) {
            val testHelp = "Simula un movimiento: debe llegar una notificación con foto, con la app abierta o cerrada"
            add(Tile(Icons.Filled.NotificationsActive, "Probar aviso", false, testHelp) {
                showHelp(testHelp)
                alerts.test()
            })
        }
    }
    toggle(Dp.TRACKING, Icons.Filled.MyLocation, "Seguir movimiento", "La cámara gira detrás de lo que se mueve")

    toggle(Dp.OBJECT_OUTLINE, Icons.Filled.CropFree, "Marcar objetos", "Dibuja un recuadro sobre lo que la cámara detecta y sigue: sirve para ver si te sigue a ti")
    toggle(Dp.PEOPLE_FILTER, Icons.Filled.Person, "Solo personas", "Avisa solo de personas: ignora mascotas, sombras y cambios de luz")
    cycle(Dp.MOTION_SENSITIVITY, Icons.Filled.Speed, "Sensib.", "Sensibilidad al movimiento", listOf("baja", "media", "alta"))
    toggle(Dp.SOUND_DETECTION, Icons.Filled.GraphicEq, "Detectar sonido", "Avisa cuando oye un ruido")
    cycle(Dp.SOUND_SENSITIVITY, Icons.Filled.Tune, "Oído", "Sensibilidad al sonido", listOf("bajo", "alto"))

    values[Dp.ALARM]?.let { siren ->
        val help = "Hace sonar la alarma de la cámara unos 5 segundos"
        add(Tile(Icons.Filled.NotificationsActive, "Sirena", siren == true, help) {
            showHelp(help)
            if (siren == true) controller.write(Dp.ALARM, false) else controller.pulse(Dp.ALARM, 5_000)
        })
    }
    (values[Dp.VOLUME] as? Int)?.let { volume ->
        val help = "Volumen del altavoz de la cámara, de 1 a 10"
        add(Tile(Icons.Filled.VolumeUp, "Altavoz: $volume", false, help) {
            showHelp(help)
            controller.write(Dp.VOLUME, if (volume >= 10) 2 else minOf(volume + 2, 10))
        })
    }
    toggle(Dp.RECORD, Icons.Filled.FiberManualRecord, "Grabar en SD", "Graba en la tarjeta de la cámara")
    toggle(Dp.INDICATOR, Icons.Filled.Lightbulb, "Piloto", "La lucecita del frontal")

    cycle(Dp.ANTI_FLICKER, Icons.Filled.ElectricBolt, "Parpadeo", "Antiparpadeo de luces: en España, 50 Hz", listOf("no", "50 Hz", "60 Hz"))
    toggle(Dp.WDR, Icons.Filled.WbSunny, "Contraluz", "Compensa zonas muy claras y muy oscuras (WDR)")
    toggle(Dp.FLIP, Icons.Filled.Flip, "Voltear", "Da la vuelta a la imagen, para cuando cuelga del revés")
}

/** Botones de altura holgada; si no caben, se desplaza el panel entero. */
@Composable
private fun TileGrid(tiles: List<Tile>, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val columns = (maxWidth / 80.dp).toInt().coerceIn(3, 8)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            tiles.chunked(columns).forEach { row ->
                // Toda la fila toma la altura del botón más alto (letra grande del sistema)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { tile -> TileButton(tile, Modifier.weight(1f).fillMaxHeight().heightIn(min = 96.dp)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun TileButton(tile: Tile, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val content = if (tile.active) colors.onPrimary else colors.onSurface
    Column(
        modifier.clip(RoundedCornerShape(12.dp))
            .background(if (tile.active) colors.primary else colors.surfaceVariant)
            .clickable(onClick = tile.onClick)
            .padding(horizontal = 3.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(tile.icon, contentDescription = null, Modifier.size(40.dp), tint = content)
        Spacer(Modifier.height(4.dp))
        Text(
            tile.label, color = content, fontSize = 11.sp, lineHeight = 13.sp,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Cruceta compacta: la cámara se mueve mientras se mantiene pulsada. En el centro, actualizar. */
@Composable
private fun PtzPad(onMove: (String) -> Unit, onStop: () -> Unit, onRefresh: () -> Unit) {
    @Composable
    fun arrow(icon: ImageVector, label: String, direction: String) {
        val move by rememberUpdatedState(onMove)
        val stop by rememberUpdatedState(onStop)
        Box(
            Modifier.size(44.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                .pointerInput(direction) {
                    detectTapGestures(onPress = {
                        move(direction)
                        try {
                            tryAwaitRelease()
                        } finally {
                            stop()
                        }
                    })
                },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = label, Modifier.size(32.dp)) }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        arrow(Icons.Filled.KeyboardArrowUp, "Arriba", "0")
        Row(verticalAlignment = Alignment.CenterVertically) {
            arrow(Icons.Filled.KeyboardArrowLeft, "Izquierda", "6")
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onRefresh), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Refresh, contentDescription = "Actualizar estado")
            }
            arrow(Icons.Filled.KeyboardArrowRight, "Derecha", "2")
        }
        arrow(Icons.Filled.KeyboardArrowDown, "Abajo", "4")
    }
}
