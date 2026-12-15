package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class UpdateInfo(val version: String, val url: String)

/** Última versión publicada en GitHub y sus ficheros (nombre → enlace de descarga); null si no se pudo consultar. */
expect suspend fun latestRelease(): Pair<String, Map<String, String>>?

/** Nombre del fichero de esta plataforma en cada release; vacío si no se puede actualizar sola. */
expect fun updateAssetName(version: String): String

/** Descarga la versión nueva y la instala; el estado se va contando en [onStatus]. */
expect suspend fun installUpdate(info: UpdateInfo, onStatus: (String) -> Unit)

private fun versionParts(v: String) = v.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }

internal fun isNewer(candidate: String, current: String): Boolean {
    val a = versionParts(candidate)
    val b = versionParts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

suspend fun checkUpdate(): UpdateInfo? {
    val (tag, assets) = latestRelease() ?: return null
    val version = tag.removePrefix("v")
    if (!isNewer(version, APP_VERSION)) return null
    val name = updateAssetName(version).ifBlank { return null }
    return assets[name]?.let { UpdateInfo(version, it) }
}

/** Aviso de versión nueva, con un botón que la descarga y la instala. */
@Composable
fun UpdateBanner(modifier: Modifier) {
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { info = runCatching { checkUpdate() }.getOrNull() }
    val update = info ?: return
    Card(modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hay una versión nueva de Mirilla: ${update.version}")
            if (status.isNotEmpty()) Text(status)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            runCatching { installUpdate(update) { status = it } }
                                .onFailure { status = "No se ha podido actualizar: ${it.message}" }
                            busy = false
                        }
                    },
                ) { Text("Actualizar") }
                TextButton(enabled = !busy, onClick = { info = null }) { Text("Luego") }
            }
        }
    }
}
