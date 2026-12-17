package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Los móviles de casa, en una sola lista: quién está en casa, cómo se conectó, y los avisos, el bloqueo y el alias de cada uno. */
@Composable
fun PhoneList(alerts: Alerts) {
    val scope = rememberCoroutineScope()
    var phones by remember { mutableStateOf<List<Phone>?>(null) }
    var renaming by remember { mutableStateOf<Phone?>(null) }

    suspend fun load() { phones = runCatching { alerts.phones() }.getOrDefault(emptyList()) }
    LaunchedEffect(Unit) { while (true) { load(); delay(10_000) } }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Móviles", style = MaterialTheme.typography.titleMedium)
        // Cuánto hace que el servidor comprobó qué móviles hay en casa, y un botón para comprobarlo ya
        var base by remember { mutableStateOf(-1) }
        var mark by remember { mutableStateOf(kotlin.time.TimeSource.Monotonic.markNow()) }
        var tick by remember { mutableStateOf(0) }
        var scanning by remember { mutableStateOf(false) }
        LaunchedEffect(phones) {
            base = phones?.firstOrNull()?.checked ?: -1
            mark = kotlin.time.TimeSource.Monotonic.markNow()
        }
        LaunchedEffect(Unit) { while (true) { tick++; delay(1_000) } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Comprobado hace ${if (base < 0) "…" else "${base + mark.elapsedNow().inWholeSeconds + 0 * tick} s"} ",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            )
            TextButton(enabled = !scanning, onClick = { scope.launch { scanning = true; runCatching { alerts.scan() }; load(); scanning = false } }) {
                Text(if (scanning) "Comprobando…" else "Actualizar ahora")
            }
        }
        // Cada cuántos segundos comprueban los servidores qué móviles hay en casa (igual para todos)
        var scanSecs by remember { mutableStateOf("") }
        var scanEdited by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { runCatching { alerts.options() }.getOrNull()?.get("scan_seconds")?.let { scanSecs = it } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                scanSecs, { scanSecs = it.filter { ch -> ch.isDigit() }.take(3); scanEdited = true }, Modifier.weight(1f),
                label = { Text("Comprobar cada (segundos)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            TextButton(enabled = scanEdited && scanSecs.isNotBlank(), onClick = { scope.launch { if (alerts.setOptions(mapOf("scan_seconds" to scanSecs))) scanEdited = false } }) { Text("Guardar") }
        }
        when (val list = phones) {
            null -> Text("Buscando los servidores de casa…", style = MaterialTheme.typography.bodySmall)
            else -> if (list.isEmpty()) Text("No hay ninguno: abre la app en el wifi de casa con los servidores encendidos.", style = MaterialTheme.typography.bodySmall)
            else list.forEach { phone ->
                val status = when {
                    phone.blocked -> "⛔ Bloqueado"
                    phone.home -> "🏠 En casa"
                    phone.how.startsWith("Túnel") && phone.now -> "🔒 Fuera de casa"
                    else -> "⚪ Sin conexión"
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text((if (phone.kind == "desktop") "💻 " else "") + phone.alias.ifBlank { phone.name }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text(status, style = MaterialTheme.typography.labelLarge)
                        }
                        Text(
                            buildString {
                                if (phone.alias.isNotBlank()) append(phone.name).append(" · ")
                                append("#").append(phone.id.takeLast(4)).append(" · IP ").append(phone.ip.ifBlank { "desconocida" }).append(" · ")
                                append(if (phone.last.isBlank()) "Sin conexiones registradas" else "Última conexión: ${phone.last} · ${phone.how}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (phone.kind == "desktop") Text("Ordenador: no recibe avisos ni cuenta como «en casa»", style = MaterialTheme.typography.bodySmall)
                        else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Avisos", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Switch(phone.enabled && !phone.blocked, { on -> scope.launch { alerts.setEnabled(phone.id, on); load() } }, enabled = !phone.blocked)
                        }
                        if (phone.kind != "desktop") Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Avisar si entra o sale de casa", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Switch(phone.watch, { on -> scope.launch { alerts.setWatch(phone.id, on); load() } })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { renaming = phone }) { Text("Alias") }
                            TextButton(onClick = { scope.launch { alerts.setBlocked(phone.id, !phone.blocked); load() } }) { Text(if (phone.blocked) "Desbloquear" else "Bloquear") }
                            TextButton(onClick = { scope.launch { alerts.forget(phone.id); load() } }) { Text("Eliminar") }
                        }
                    }
                }
            }
        }
    }
    renaming?.let { phone ->
        var text by remember(phone.id) { mutableStateOf(phone.alias) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Alias de ${phone.name}") },
            text = { OutlinedTextField(text, { text = it.take(30) }, singleLine = true, label = { Text("Alias (vacío = quitar)") }) },
            confirmButton = { TextButton(onClick = { scope.launch { alerts.setAlias(phone.id, text.trim()); renaming = null; load() } }) { Text("Guardar") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancelar") } },
        )
    }
}
