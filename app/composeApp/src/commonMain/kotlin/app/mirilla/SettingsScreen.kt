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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
    var alertServers by remember { mutableStateOf(ConfigStore.alertServers) }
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

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 460.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Conexión con la cámara", style = MaterialTheme.typography.headlineSmall)
            field(host, { host = it.trim() }, "Dirección IP de la cámara")
            field(port, { port = it.filter(Char::isDigit) }, "Puerto RTSP", error = portNumber == null)
            field(user, { user = it }, "Usuario")
            field(password, { password = it }, "Contraseña ONVIF", secret = true)
            Text("Control (opcional)", style = MaterialTheme.typography.titleMedium)
            field(deviceId, { deviceId = it.trim() }, "Device ID de Tuya")
            field(localKey, { localKey = it.trim() }, "Local key (16 caracteres)", secret = true,
                error = localKey.isNotEmpty() && localKey.length != 16)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = host.isNotBlank() && portNumber != null, onClick = { onSave(current()) }) { Text("Guardar") }
                if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancelar") }
            }

            HorizontalDivider()
            Text("Copiar a otro dispositivo", style = MaterialTheme.typography.titleMedium)
            Text("Se copia toda la conexión, cifrada: IP, usuario, contraseña y claves. Al importar con la misma frase, se conecta directamente.", style = MaterialTheme.typography.bodySmall)
            field(passphrase, { passphrase = it }, "Frase de cifrado (mínimo 8 caracteres)", secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = canShare, onClick = { run { files.save(sealConfig(current(), passphrase)) } }) {
                    Text("Exportar fichero")
                }
                OutlinedButton(enabled = canShare, onClick = files.open) { Text("Importar fichero") }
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
            field(alertServers, { alertServers = it; ConfigStore.alertServers = it.trim() }, "Servidores de avisos: se buscan solos; escribe IPs solo si no los encuentra (opcional)")
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
            Text("Mirilla $APP_VERSION", style = MaterialTheme.typography.labelSmall)
        }
    }
}
