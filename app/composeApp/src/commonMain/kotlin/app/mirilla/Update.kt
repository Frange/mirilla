package app.mirilla

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.text.style.TextAlign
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

/**
 * Si hay una versión nueva, la app no se puede usar hasta instalarla (el servidor y la app evolucionan juntos).
 * Si no se puede consultar GitHub (sin internet) o la versión nueva aún no tiene fichero para esta plataforma, se deja pasar.
 */
@Composable
fun UpdateGate(content: @Composable () -> Unit) {
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { checkUpdate() }.getOrNull()?.let { info = it }
            kotlinx.coroutines.delay(600_000)
        }
    }
    val update = info
    if (update == null) {
        content()
        return
    }
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Hay una versión nueva de Mirilla", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text("Tienes la $APP_VERSION y está la ${update.version}. Hay que actualizar para seguir usando la app.", textAlign = TextAlign.Center)
        if (status.isNotEmpty()) Text(status, textAlign = TextAlign.Center)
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
        ) { Text("Actualizar ahora") }
    }
}
