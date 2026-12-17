package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val OPTION_FIELDS: List<Triple<String, String, List<Pair<String, String>>?>> = listOf(
    Triple("quiet_seconds", "Seg. entre avisos", null),
    Triple("photo_delay_seconds", "Seg. antes de foto", null),
    Triple("corner_pan_s", "Esquina: izq. s", null),
    Triple("corner_tilt_s", "Esquina: arriba s", null),
    Triple("home_right_ms", "Base: derecha ms", null),
    Triple("home_down_ms", "Base: abajo ms", null),
    Triple("remote_view_minutes", "Vídeo en apps sin wifi: min", null),
    Triple("admin_view_minutes", "Vídeo en admin: min", null),
    Triple("loading_delay_seconds", "Seg. antes de «Conectando»", null),
    Triple("clip_seconds", "Seg. de vídeo (0 = no)", null),
    Triple("keep_days", "Días que guarda fotos", null),
    Triple("takeover_after_seconds", "Seg. antes de relevo", null),
    Triple("auto_home", "¿En casa? auto al wifi", listOf("1" to "Sí", "0" to "No")),
    Triple("snapshot_stream", "Foto", listOf("stream0" to "HD", "stream1" to "SD")),
    Triple("clip_stream", "Vídeo", listOf("stream0" to "HD", "stream1" to "SD")),
)

/** Modo completo, en Ajustes: qué móviles reciben los avisos de los servidores de casa. */
@Composable
fun PhonesSection(alerts: Alerts) {
    val scope = rememberCoroutineScope()
    var phones by remember { mutableStateOf<List<Phone>?>(null) }

    suspend fun load() {
        phones = runCatching { alerts.phones() }.getOrDefault(emptyList())
    }
    LaunchedEffect(Unit) { load() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Móviles que reciben avisos", style = MaterialTheme.typography.titleMedium)
        Text(
            "Marca los móviles que deben recibir la notificación de movimiento. Un móvil nuevo aparece aquí al abrir la app en el wifi de casa.",
            style = MaterialTheme.typography.bodySmall,
        )
        when (val list = phones) {
            null -> Text("Buscando los servidores de casa…")
            else -> if (list.isEmpty()) Text("No hay ninguno: ¿estás en el wifi de casa y los servidores están encendidos?")
            else list.forEach { phone ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(phone.enabled, onCheckedChange = { scope.launch { alerts.setEnabled(phone.id, it); load() } })
                    Column(Modifier.weight(1f)) {
                        Text(phone.name)
                        if (phone.seen.isNotBlank()) Text("Visto: ${phone.seen}", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = { scope.launch { alerts.forget(phone.id); load() } }) { Text("Olvidar") }
                }
            }
        }
        var immich by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
        LaunchedEffect(Unit) {
            while (true) {
                immich = runCatching { alerts.immich() }.getOrNull()
                kotlinx.coroutines.delay(5_000)
            }
        }
        immich?.let { (photos, videos) ->
            Text("Immich (solo con el modo casa desactivado)", style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Subir fotos", Modifier.weight(1f))
                Switch(photos, { scope.launch { if (alerts.setImmich(false, it)) immich = it to videos } })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Subir vídeos", Modifier.weight(1f))
                Switch(videos, { scope.launch { if (alerts.setImmich(true, it)) immich = photos to it } })
            }
        }
        var options by remember { mutableStateOf<Map<String, String>?>(null) }
        var edits by remember { mutableStateOf(mapOf<String, String>()) }
        var saved by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { options = runCatching { alerts.options() }.getOrNull() }
        options?.let { current ->
            Text("Parámetros de los servidores (los mismos que «Debug» en admin; se copian a los dos)", style = MaterialTheme.typography.labelSmall)
            OPTION_FIELDS.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (key, label, choices) ->
                        val value = edits[key] ?: current[key].orEmpty()
                        if (choices == null) {
                            OutlinedTextField(
                                value, { edits = edits + (key to it.filter { ch -> ch.isDigit() }) }, Modifier.weight(1f),
                                label = { Text(label, maxLines = 1) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                        } else {
                            OutlinedButton(
                                onClick = { edits = edits + (key to (if (value == choices[0].first) choices[1].first else choices[0].first)) },
                                modifier = Modifier.weight(1f),
                            ) { Text("$label: ${choices.firstOrNull { it.first == value }?.second ?: "?"}", maxLines = 1) }
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = edits.isNotEmpty(), onClick = {
                    scope.launch {
                        val ok = alerts.setOptions(edits)
                        saved = if (ok) "Guardado" else "No se pudo guardar"
                        if (ok) { edits = emptyMap(); options = runCatching { alerts.options() }.getOrNull() }
                    }
                }) { Text("Guardar parámetros") }
                Text(saved, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scope.launch { load() } }) { Text("Actualizar") }
            OutlinedButton(onClick = alerts.test) { Text("Probar aviso") }
        }
    }
}
