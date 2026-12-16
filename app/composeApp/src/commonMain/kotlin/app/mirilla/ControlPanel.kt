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
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Nightlight
import androidx.compose.material.icons.filled.Home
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
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Un botón de la rejilla. [help] se muestra debajo al pulsarlo. */
internal data class Tile(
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
    full: Boolean,
    alerts: Alerts?,
    notice: String,
    modifier: Modifier,
) {
    var help by remember { mutableStateOf("") }
    var alertsOn by remember { mutableStateOf(ConfigStore.alertsOn) }
    val panelScope = rememberCoroutineScope()
    // Se confirma con los servidores si este móvil recibe los avisos
    // y se vuelve a preguntar cada pocos segundos: si se cambia desde otro móvil o desde la página admin, el botón se actualiza
    LaunchedEffect(alerts) {
        while (alerts != null) {
            alerts.mine().let { if (it != null) alertsOn = it }
            delay(5_000)
        }
    }
    val alertsTile = alerts?.let {
        val tip = if (alertsOn) "Modo casa desactivado: este móvil recibe los avisos de movimiento. Púlsalo si estás en casa para no recibirlos" else "Modo casa activado: este móvil no recibe avisos. Púlsalo para volver a recibirlos"
        Tile(Icons.Filled.Home, if (alertsOn) "Modo casa: no" else "Modo casa: sí", !alertsOn, tip) {
            help = tip
            panelScope.launch {
                if (alerts.setMine(!alertsOn)) alertsOn = !alertsOn
                else help = "Para cambiarlo hay que estar en el wifi de casa"
            }
        }
    }
    // «Fijar posición base» se pide desde Depuración (en Ajustes) y empieza al volver aquí
    LaunchedEffect(HomeRequest.pending, controller?.connected) {
        if (HomeRequest.pending && controller != null && controller.connected == true) {
            HomeRequest.pending = false
            controller.fixHome()
        }
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (controller == null) {
            Text("Para mover la cámara y cambiar sus ajustes hacen falta el Device ID y la local key (Ajustes, en modo completo).", Modifier.padding(8.dp))
        } else if (controller.connected == false) {
            Text(
                CONNECTION_ERROR, Modifier.padding(vertical = 32.dp),
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            )
        } else if (controller.connected == null) {
            Text("Conectando…", Modifier.padding(vertical = 32.dp))
        } else {
            PtzPad(big = !full, onMove = controller::move, onStop = controller::stop, onHome = { controller.goHome { help = it } })
            if (controller.homeStatus.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(controller.homeStatus, style = MaterialTheme.typography.bodyMedium)
                        if (controller.settingHome) {
                            Text(
                                "Has movido desde la esquina: ${seconds(controller.travelX, "derecha", "izquierda")}, ${seconds(controller.travelY, "arriba", "abajo")}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = controller::saveHome) { Text("Guardar base") }
                                TextButton(onClick = controller::cancelHome) { Text("Cancelar") }
                            }
                        }
                    }
                }
            }
            TileGrid(tiles(controller, full, alertsTile) { help = it }, big = !full, Modifier.fillMaxWidth())
            Text(
                notice.ifEmpty { help }.ifEmpty { "Arrastra el vídeo para mover la cámara. Doble toque o clic: pantalla completa" },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = if (full) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center, minLines = 2, maxLines = 2,
            )
        }
        Text("Mirilla $APP_VERSION", style = MaterialTheme.typography.labelSmall)
    }
}

/** Solo aparecen las funciones que la cámara ha devuelto. */
private fun tiles(
    controller: CameraController,
    full: Boolean,
    alertsTile: Tile?,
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

    alertsTile?.let { add(it) }
    toggle(Dp.PRIVACY, Icons.Filled.VisibilityOff, "Privacidad", "La cámara se gira y deja de grabar")
    cycle(Dp.NIGHT_VISION, Icons.Filled.Nightlight, "Noche", "Visión nocturna: automática, apagada o encendida", listOf("auto", "no", "sí"), activeFrom = 2)
    toggle(Dp.MOTION_DETECTION, Icons.Filled.DirectionsRun, "Detectar movimiento", "Avisa cuando algo se mueve")
    toggle(Dp.TRACKING, Icons.Filled.MyLocation, "Seguir movimiento", "La cámara gira detrás de lo que se mueve")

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

    toggle(Dp.WDR, Icons.Filled.WbSunny, "Contraluz", "Compensa zonas muy claras y muy oscuras (WDR)")
}.let { all ->
    // Modo básico: solo lo esencial
    if (full) all else all.filter { tile -> BASIC_TILES.any { tile.label.startsWith(it) } }.map {
        when {
            it.label.startsWith("Sensib.") -> it.copy(label = it.label.replace("Sensib.", "Sensibilidad"))
            it.label.startsWith("Oído") -> it.copy(label = it.label.replace("Oído", "Sensib. sonido"))
            else -> it
        }
    }
}

private val BASIC_TILES = listOf("Modo casa", "Privacidad", "Seguir movimiento", "Sensib.", "Detectar sonido", "Oído", "Sirena", "Altavoz")

/** Botones de altura holgada; si no caben, se desplaza el panel entero. */
@Composable
private fun TileGrid(tiles: List<Tile>, big: Boolean, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val columns = if (big) (maxWidth / 110.dp).toInt().coerceIn(2, 4) else (maxWidth / 72.dp).toInt().coerceIn(3, 8)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (big) 10.dp else 6.dp)) {
            tiles.chunked(columns).forEach { row ->
                // Toda la fila toma la altura del botón más alto (letra grande del sistema)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(if (big) 10.dp else 6.dp)) {
                    row.forEach { tile -> TileButton(tile, big, Modifier.weight(1f).fillMaxHeight().heightIn(min = if (big) 96.dp else 66.dp)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun TileButton(tile: Tile, big: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val content = if (tile.active) colors.onPrimary else colors.onSurface
    if (big) {
        // Modo básico: letra grande, título y estado en claro («Activado» / «Desactivado»)
        val title = tile.label.substringBefore(": ")
        val state = when {
            ": " in tile.label -> tile.label.substringAfter(": ").replaceFirstChar { it.uppercase() }
            title == "Sirena" -> if (tile.active) "Sonando" else "Probar"
            else -> if (tile.active) "Activado" else "Desactivado"
        }
        Column(
            modifier.clip(RoundedCornerShape(20.dp))
                .background(if (tile.active) colors.primary else colors.surfaceVariant)
                .clickable(onClick = tile.onClick)
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(tile.icon, contentDescription = null, Modifier.size(36.dp), tint = content)
            Spacer(Modifier.height(4.dp))
            Text(title, color = content, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Text(state, color = content.copy(alpha = 0.8f), fontSize = 14.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
        }
        return
    }
    Column(
        modifier.clip(RoundedCornerShape(12.dp))
            .background(if (tile.active) colors.primary else colors.surfaceVariant)
            .clickable(onClick = tile.onClick)
            .padding(horizontal = 3.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(tile.icon, contentDescription = null, Modifier.size(28.dp), tint = content)
        Spacer(Modifier.height(2.dp))
        Text(
            tile.label, color = content, fontSize = 11.sp, lineHeight = 13.sp,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Cruceta compacta: la cámara se mueve mientras se mantiene pulsada. En el centro, ir a la posición base. */
@Composable
private fun PtzPad(big: Boolean, onMove: (String) -> Unit, onStop: () -> Unit, onHome: () -> Unit) {
    @Composable
    fun arrow(icon: ImageVector, label: String, direction: String) {
        val move by rememberUpdatedState(onMove)
        val stop by rememberUpdatedState(onStop)
        Box(
            Modifier.size(if (big) 68.dp else 40.dp)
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
        ) { Icon(icon, contentDescription = label, Modifier.size(if (big) 44.dp else 28.dp)) }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        arrow(Icons.Filled.KeyboardArrowUp, "Arriba", "0")
        Row(verticalAlignment = Alignment.CenterVertically) {
            arrow(Icons.Filled.KeyboardArrowLeft, "Izquierda", "6")
            Box(Modifier.size(if (big) 68.dp else 40.dp).clip(CircleShape).clickable(onClick = onHome), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Home, contentDescription = "Ir a la posición base", Modifier.size(if (big) 36.dp else 24.dp))
            }
            arrow(Icons.Filled.KeyboardArrowRight, "Derecha", "2")
        }
        arrow(Icons.Filled.KeyboardArrowDown, "Abajo", "4")
    }
}

/** "3,2 s a la derecha" a partir de milisegundos con signo. */
private fun seconds(millis: Long, positive: String, negative: String): String {
    val tenths = kotlin.math.abs(millis) / 100
    return "${tenths / 10},${tenths % 10} s ${if (millis >= 0) positive else negative}"
}

/** Petición de fijar la posición base, hecha desde Depuración y atendida por el panel de la pantalla principal. */
object HomeRequest {
    var pending by mutableStateOf(false)
}
