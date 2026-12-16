package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scope.launch { load() } }) { Text("Actualizar") }
            OutlinedButton(onClick = alerts.test) { Text("Probar aviso") }
        }
    }
}
