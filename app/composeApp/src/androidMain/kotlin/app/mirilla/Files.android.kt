package app.mirilla

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun rememberFileActions(onOpened: (ByteArray) -> Unit, onMessage: (String) -> Unit): FileActions {
    val resolver = LocalContext.current.contentResolver
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val data = pending
        if (uri != null && data != null) {
            runCatching { resolver.openOutputStream(uri)!!.use { it.write(data) } }
                .onSuccess { onMessage("Claves exportadas") }
                .onFailure { onMessage("No se ha podido guardar: ${it.message}") }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { resolver.openInputStream(uri)!!.use { it.readBytes() } }
                .onSuccess(onOpened)
                .onFailure { onMessage("No se ha podido abrir: ${it.message}") }
        }
    }
    return FileActions(
        save = { pending = it; save.launch(KEY_FILE_NAME) },
        open = { open.launch(arrayOf("*/*")) },
    )
}
