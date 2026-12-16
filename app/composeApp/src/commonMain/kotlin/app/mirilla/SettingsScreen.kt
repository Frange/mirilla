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
    var passphrase by remember { mutableStateOf("") }
    var server by remember { mutableStateOf(ConfigStore.server) }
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

    fun import(data: ByteArray) = run {
        // Trae todo lo necesario: se guarda y se conecta sin más pasos
        onSave(openConfig(data, passphrase))
    }

    val files = rememberFileActions(onOpened = { import(it) }, onMessage = { message = it })
    val canShare = passphrase.length >= 8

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
        fun unlock() {
            if (code.trim() == DEBUG_CODE) {
                ConfigStore.fullMode = true
                asking = false
                page = 1
            } else {
                wrong = true
            }
        }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Depuración") },
            text = { field(code, { code = it; wrong = false }, "Contraseña", secret = true, error = wrong) },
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
                Text("Avanzado: usuario y puerto, claves del control, copia entre dispositivos y móviles que reciben avisos.", style = MaterialTheme.typography.bodySmall)
                field(user, { user = it }, "Usuario (normalmente admin)")
                field(port, { port = it.filter(Char::isDigit) }, "Puerto de vídeo (normalmente 8554)", error = portNumber == null)
                field(deviceId, { deviceId = it.trim() }, "Device ID de Tuya")
                field(localKey, { localKey = it.trim() }, "Local key (16 caracteres)", secret = true,
                    error = localKey.isNotEmpty() && localKey.length != 16)
                Button(enabled = host.isNotBlank() && portNumber != null, onClick = { onSave(current()) }) { Text("Guardar") }
                HorizontalDivider()
                Text("Posición base de la cámara", style = MaterialTheme.typography.titleMedium)
                Text("La cámara irá a la esquina; la mueves a tu sitio y la guardas. Luego la casita del centro de las flechas vuelve a ella.", style = MaterialTheme.typography.bodySmall)
                var auto by remember { mutableStateOf(ConfigStore.autoHome) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(auto, { auto = it; ConfigStore.autoHome = it })
                    Text("Volver sola a la posición base tras 30 s sin tocar la cámara", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(enabled = onCancel != null && deviceId.isNotBlank(), onClick = {
                    HomeRequest.pending = true
                    onCancel?.invoke()
                }) { Text("Fijar posición base") }
                HorizontalDivider()
                Text("Copiar entre dispositivos", style = MaterialTheme.typography.titleMedium)
                field(passphrase, { passphrase = it }, "Frase de cifrado (mínimo 8 caracteres)", secret = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = canShare, onClick = { run { files.save(sealConfig(current(), passphrase)) } }) {
                        Text("Exportar")
                    }
                    OutlinedButton(enabled = canShare, onClick = files.open) { Text("Importar") }
                }
                field(server, { server = it.trim(); ConfigStore.server = server }, "Servidor de casa (IP del marco)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = canShare && server.isNotBlank(), onClick = {
                        run {
                            uploadToServer(server, sealConfig(current(), passphrase))
                            message = "Claves guardadas en el servidor"
                        }
                    }) { Text("Subir") }
                    OutlinedButton(enabled = canShare && server.isNotBlank(), onClick = {
                        run { import(downloadFromServer(server)) }
                    }) { Text("Descargar") }
                }
                if (alerts != null) {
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

/** Contraseña de la depuración: solo evita toqueteos, no protege nada importante. */
private const val DEBUG_CODE = "kilo"
