package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(initial: CameraConfig, onCancel: (() -> Unit)?, onSave: (CameraConfig) -> Unit) {
    var host by remember { mutableStateOf(initial.host) }
    var port by remember { mutableStateOf(initial.port.toString()) }
    var user by remember { mutableStateOf(initial.user) }
    var password by remember { mutableStateOf(initial.password) }
    var deviceId by remember { mutableStateOf(initial.deviceId) }
    var localKey by remember { mutableStateOf(initial.localKey) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    fun current() = CameraConfig(host, portNumber ?: 8554, user, password, deviceId, localKey)

    fun run(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "No se ha podido completar"
            }
        }
    }


    @Composable
    fun field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false, error: Boolean = false) {
        OutlinedTextField(
            value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = error,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
        )
    }

    var page by remember { mutableStateOf(0) }  // 0 = ajustes, 1 = depuración
    var asking by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val alerts = if (page == 1) rememberAlerts { message = it } else null

    // Atrás (gesto o botón): de depuración a ajustes, y de ajustes a la pantalla principal
    BackHandler(enabled = page == 1 || onCancel != null) { if (page == 1) page = 0 else onCancel?.invoke() }

    if (asking) {
        var code by remember { mutableStateOf("") }
        var wrong by remember { mutableStateOf(false) }
        var checking by remember { mutableStateOf(false) }
        var offline by remember { mutableStateOf(false) }
        val askScope = rememberCoroutineScope()
        // El código no está en la app: lo comprueba el servidor de casa
        fun unlock() {
            if (checking) return
            checking = true
            askScope.launch {
                val result = runCatching { unlockDebug(code.trim()) }.getOrNull()
                checking = false
                when (result) {
                    true -> { ConfigStore.fullMode = true; asking = false; page = 1 }
                    false -> wrong = true
                    null -> offline = true
                }
            }
        }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Depuración") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    field(code, { code = it; wrong = false; offline = false }, "Contraseña", secret = true, error = wrong)
                    if (wrong) Text("Contraseña incorrecta", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (offline) Text("Hace falta estar conectado a los servidores de casa (wifi o túnel)", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (checking) Text("Comprobando…", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = ::unlock) { Text("Entrar") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancelar") } },
        )
    }

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 460.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (page == 0) {
                Text("Conexión con la cámara", style = MaterialTheme.typography.headlineSmall)
                Text("Con la IP y la contraseña de la cámara ya se ve la imagen.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { field(host, { host = it.trim() }, "Dirección IP de la cámara") }
                    OutlinedButton(enabled = !searching, onClick = {
                        searching = true
                        message = "Buscando la cámara en tu wifi…"
                        scope.launch {
                            val found = findCameras()
                            searching = false
                            if (found.isEmpty()) {
                                message = "No encuentro la cámara: conecta con el wifi de casa o escribe la IP"
                            } else {
                                host = found.first()
                                message = if (found.size == 1) "Cámara encontrada" else "He puesto la primera de ${found.size} encontradas: ${found.joinToString()}"
                            }
                        }
                    }) { Text(if (searching) "Buscando…" else "Buscar") }
                }
                field(password, { password = it }, "Contraseña de la cámara", secret = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = host.isNotBlank() && portNumber != null, onClick = { onSave(current()) }) { Text("Guardar") }
                    if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancelar") }
                }
                HorizontalDivider()
                TextButton(onClick = { if (ConfigStore.fullMode) page = 1 else asking = true }) { Text("Depuración") }
            } else {
                Text("Depuración", style = MaterialTheme.typography.headlineSmall)
                Text("Avanzado: modo prueba, posición base de la cámara y móviles que reciben avisos.", style = MaterialTheme.typography.bodySmall)
                if (alerts != null) {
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
                    HorizontalDivider()
                }
                Text("Posición base de la cámara", style = MaterialTheme.typography.titleMedium)
                Text("La posición base la fija el servidor (página admin: segundos a la derecha y hacia abajo desde la esquina). El botón «Posición base» de la pantalla principal lleva la cámara allí.", style = MaterialTheme.typography.bodySmall)
                var auto by remember { mutableStateOf(ConfigStore.autoHome) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(auto, { auto = it; ConfigStore.autoHome = it })
                    Text("Volver sola a la posición base tras 30 s sin tocar la cámara", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Text("Datos móviles fuera de casa (túnel)", style = MaterialTheme.typography.titleMedium)
                var used by remember { mutableStateOf(ConfigStore.remoteBytes) }
                LaunchedEffect(Unit) { while (true) { used = ConfigStore.remoteBytes; kotlinx.coroutines.delay(2_000) } }
                Text("Gastados: ${formatBytes(used)}. El vídeo se para solo a los ${ConfigStore.remoteMinutes} min (se cambia en admin) y pregunta para seguir.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { ConfigStore.remoteBytes = 0; used = 0 }) { Text("Poner el contador a cero") }
                if (alerts != null) {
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
                    HorizontalDivider()
                    PhonesSection(alerts)
                }
                HorizontalDivider()
                TextButton(onClick = { ConfigStore.fullMode = false; page = 0 }) { Text("Salir de depuración (vuelve el modo básico)") }
            }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
            Text("Mirilla $APP_VERSION", style = MaterialTheme.typography.labelSmall)
        }
    }
}

