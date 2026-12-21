package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Campo de «Debug» de los servidores: clave, texto, y a qué pestaña pertenece; si tiene opciones, se cambia pulsando. */
private class Field(val key: String, val label: String, val group: String, val choices: List<Pair<String, String>>? = null)

private val YES_NO = listOf("1" to "Sí", "0" to "No")
private val QUALITY = listOf("stream0" to "HD", "stream1" to "SD")
private val FIELDS = listOf(
    Field("quiet_seconds", "Segundos mínimos entre dos avisos", "Avisos"),
    Field("photo_delay_seconds", "Segundos de espera antes de la foto", "Avisos"),
    Field("photo_burst", "Fotos seguidas por aviso (se queda la más nítida)", "Avisos"),
    Field("auto_home", "Avisos según haya móviles en casa", "Estados", YES_NO),
    Field("scan_seconds", "Comprobar los móviles cada (segundos)", "Estados"),
    Field("unsure_seconds", "Segundos sin respuesta para «En casa (¿?)»", "Estados"),
    Field("away_seconds", "Segundos sin respuesta para darlo por desconectado (mín. 60)", "Estados"),
    Field("recheck_after", "Segundos sin respuesta antes de insistirle", "Estados"),
    Field("recheck_tries", "Preguntas seguidas al insistir", "Estados"),
    Field("snapshot_stream", "Calidad de la foto", "Vídeo", QUALITY),
    Field("clip_stream", "Calidad del vídeo", "Vídeo", QUALITY),
    Field("clip_seconds", "Segundos de vídeo (0 = no grabar)", "Vídeo"),
    Field("loading_delay_seconds", "Segundos antes de «Conectando…»", "Vídeo"),
    Field("admin_view_minutes", "Vídeo en admin: minutos máx.", "Vídeo"),
    Field("remote_view_minutes", "Vídeo sin wifi: minutos máx.", "Vídeo"),
    Field("corner_pan_s", "Esquina: segundos a la izquierda", "Cámara"),
    Field("corner_tilt_s", "Esquina: segundos hacia arriba", "Cámara"),
    Field("home_right_ms", "Base: derecha desde la esquina (ms)", "Cámara"),
    Field("home_down_ms", "Base: abajo desde la esquina (ms)", "Cámara"),
    Field("keep_photo_days", "Servidor: días que se guardan las fotos (0 = siempre)", "Servidor"),
    Field("keep_video_days", "Servidor: días que se guardan los vídeos (0 = siempre)", "Servidor"),
    Field("immich_keep_photo_days", "Immich: días que se guardan las fotos (0 = siempre)", "Servidor"),
    Field("immich_keep_video_days", "Immich: días que se guardan los vídeos (0 = siempre)", "Servidor"),
    Field("takeover_after_seconds", "Segundos antes de tomar el relevo", "Servidor"),
)
private val TABS = listOf("Avisos", "Estados", "Vídeo", "Cámara", "Servidor")

/** Modo depuración: primero los móviles (quién está en casa y cómo se conectó), luego los parámetros por pestañas. */
@Composable
fun DebugPage(alerts: Alerts?) {
    var tab by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<Map<String, String>?>(null) }
    var edits by remember { mutableStateOf(mapOf<String, String>()) }
    var saved by remember { mutableStateOf("") }
    LaunchedEffect(alerts) { if (alerts != null) options = runCatching { alerts.options() }.getOrNull() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Depuración", style = MaterialTheme.typography.headlineSmall)
        if (alerts == null) {
            Text("Sin servidores de casa a la vista: abre la app en el wifi de casa.", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        PhoneList(alerts)
        HorizontalDivider()
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
            TABS.forEachIndexed { i, name -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(name) }) }
        }
        val group = TABS[tab]
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (group) {
                "Avisos" -> {
                    TestMode(alerts)
                    ImmichSwitches(alerts)
                    OutlinedButton(onClick = alerts.test, modifier = Modifier.fillMaxWidth()) { Text("Enviar aviso de prueba") }
                }
                "Vídeo" -> DataCounter()
                "Cámara" -> BaseSection(alerts)
            }
            val current = options
            if (current == null) Text("Leyendo los parámetros de los servidores…", style = MaterialTheme.typography.bodySmall)
            else {
                if (group == "Cámara" || group == "Servidor") HorizontalDivider()
                FIELDS.filter { it.group == group }.forEach { f ->
                    val value = edits[f.key] ?: current[f.key].orEmpty()
                    if (f.choices == null) {
                        OutlinedTextField(
                            value, { edits = edits + (f.key to it.filter { ch -> ch.isDigit() }) }, Modifier.fillMaxWidth(),
                            label = { Text(f.label) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(f.label, Modifier.weight(1f))
                            OutlinedButton(onClick = { edits = edits + (f.key to (if (value == f.choices[0].first) f.choices[1].first else f.choices[0].first)) }) {
                                Text(f.choices.firstOrNull { it.first == value }?.second ?: "?")
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = edits.isNotEmpty(), onClick = {
                        scope.launch {
                            val ok = alerts.setOptions(edits)
                            saved = if (ok) "Guardado: se copia a los dos servidores" else "No se pudo guardar"
                            if (ok) { edits = emptyMap(); options = runCatching { alerts.options() }.getOrNull() }
                        }
                    }) { Text("Guardar") }
                    Text(saved, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun TestMode(alerts: Alerts) {
    Text("Modo prueba", style = MaterialTheme.typography.titleMedium)
Text("Modo prueba", style = MaterialTheme.typography.titleMedium)
Text("Con alguien en casa los avisos están apagados. El modo prueba los enciende 30 minutos para probar la detección; luego vuelve a depender de si hay móviles en casa.", style = MaterialTheme.typography.bodySmall)
val testScope = rememberCoroutineScope()
var left by remember { mutableStateOf<Int?>(null) }
LaunchedEffect(Unit) { while (true) { left = alerts.testLeft(); kotlinx.coroutines.delay(5_000) } }
val on = (left ?: 0) > 0
Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Switch(on, { want -> testScope.launch { if (alerts.setTest(want)) left = if (want) 1800 else 0 } }, enabled = left != null)
    Text(
        when { left == null -> "El servidor no contesta"; on -> "Activado: quedan ${(left!! + 59) / 60} min"; else -> "Desactivado" },
        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
    )
}
}

@Composable
private fun ImmichSwitches(alerts: Alerts) {
    val scope = rememberCoroutineScope()
    var immich by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            immich = runCatching { alerts.immich() }.getOrNull()
            kotlinx.coroutines.delay(5_000)
        }
    }
    immich?.let { (photos, videos) ->
        Text("Immich", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Subir fotos", Modifier.weight(1f))
            Switch(photos, { scope.launch { if (alerts.setImmich(false, it)) immich = it to videos } })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Subir vídeos", Modifier.weight(1f))
            Switch(videos, { scope.launch { if (alerts.setImmich(true, it)) immich = photos to it } })
        }
    }
}

@Composable
private fun DataCounter() {
Text("Datos móviles fuera de casa (túnel)", style = MaterialTheme.typography.titleMedium)
var used by remember { mutableStateOf(ConfigStore.remoteBytes) }
LaunchedEffect(Unit) { while (true) { used = ConfigStore.remoteBytes; kotlinx.coroutines.delay(2_000) } }
Text("Gastados: ${formatBytes(used)}. El vídeo se para solo a los ${ConfigStore.remoteMinutes} min (se cambia en admin) y pregunta para seguir.", style = MaterialTheme.typography.bodySmall)
TextButton(onClick = { ConfigStore.remoteBytes = 0; used = 0 }) { Text("Poner el contador a cero") }
}

@Composable
private fun BaseSection(alerts: Alerts) {
Text("Posición base de la cámara", style = MaterialTheme.typography.titleMedium)
Text("La posición base la fija el servidor (página admin: segundos a la derecha y hacia abajo desde la esquina). El botón «Posición base» de la pantalla principal lleva la cámara allí.", style = MaterialTheme.typography.bodySmall)
var auto by remember { mutableStateOf(ConfigStore.autoHome) }
Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Switch(auto, { auto = it; ConfigStore.autoHome = it })
    Text("Volver sola a la posición base tras 30 s sin tocar la cámara", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
}
    HorizontalDivider()
Text("Definir la posición base", style = MaterialTheme.typography.titleMedium)
Text("1) Ve a la esquina (el origen). 2) Mueve con las flechas mirando el vídeo. 3) Guarda. Vale para todas las apps y admin.", style = MaterialTheme.typography.bodySmall)
val ptzScope = rememberCoroutineScope()
var ptz by remember { mutableStateOf<PtzState?>(null) }
var step by remember { mutableStateOf(500) }
var ptzNote by remember { mutableStateOf("") }
LaunchedEffect(Unit) { while (true) { ptz = alerts.ptz(); kotlinx.coroutines.delay(1_000) } }
val free = ptz?.busy == false
fun order(tile: String, dir: String = "") = ptzScope.launch {
    val ok = alerts.ptzDo(tile, dir, step)
    ptzNote = if (tile == "savehome") (if (ok) "Posición base guardada" else "No se pudo guardar: ve antes a la esquina") else if (ok) "" else "El servidor no contesta"
    ptz = alerts.ptz()
}
Button(onClick = { order("homecorner") }, enabled = free) { Text("1. Ir a la esquina (origen)") }
Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    listOf("6" to "◀", "0" to "▲", "4" to "▼", "2" to "▶").forEach { (dir, label) ->
        OutlinedButton(onClick = { order("nudge", dir) }, enabled = free) { Text(label) }
    }
}
Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Text("Paso:", style = MaterialTheme.typography.bodySmall)
    listOf(100 to "fino", 500 to "medio", 2000 to "grande").forEach { (ms, label) ->
        if (step == ms) Button(onClick = {}) { Text(label) } else OutlinedButton(onClick = { step = ms }) { Text(label) }
    }
}
Text(
    when {
        ptz == null -> "El servidor no contesta"
        ptz?.busy == true -> "Moviendo…"
        ptz?.right == null -> "Posición desconocida: pulsa primero «Ir a la esquina»"
        else -> "Desde la esquina: ${ptz?.right} ms a la derecha · ${ptz?.down} ms abajo"
    },
    style = MaterialTheme.typography.bodySmall,
)
Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Button(onClick = { order("savehome") }, enabled = free && ptz?.right != null) { Text("3. Guardar aquí") }
    OutlinedButton(onClick = { order("homepos") }, enabled = free) { Text("Probar") }
}
if (ptzNote.isNotEmpty()) Text(ptzNote, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
}
