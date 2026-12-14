package app.mirilla

import androidx.compose.runtime.Composable
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

private fun choose(title: String, mode: Int): File? {
    val dialog = FileDialog(null as Frame?, title, mode)
    if (mode == FileDialog.SAVE) dialog.file = KEY_FILE_NAME
    dialog.isVisible = true
    return dialog.file?.let { File(dialog.directory, it) }
}

@Composable
actual fun rememberFileActions(onOpened: (ByteArray) -> Unit, onMessage: (String) -> Unit) = FileActions(
    save = { data ->
        choose("Exportar claves", FileDialog.SAVE)?.let { file ->
            runCatching { file.writeBytes(data) }
                .onSuccess { onMessage("Claves exportadas en ${file.name}") }
                .onFailure { onMessage("No se ha podido guardar: ${it.message}") }
        }
    },
    open = {
        choose("Importar claves", FileDialog.LOAD)?.let { file ->
            runCatching { file.readBytes() }.onSuccess(onOpened).onFailure { onMessage("No se ha podido abrir: ${it.message}") }
        }
    },
)
