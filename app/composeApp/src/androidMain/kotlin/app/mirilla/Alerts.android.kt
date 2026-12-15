package app.mirilla

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Si los avisos están activados en este móvil. */
internal object AlertState {
    var enabled by mutableStateOf(ConfigStore.alerts)
        private set

    fun set(on: Boolean) {
        ConfigStore.alerts = on
        enabled = on
    }
}

/** La dirección de este móvil para las notificaciones push de Google; null si no se pudo obtener. */
private suspend fun pushToken(): String? = suspendCancellableCoroutine { continuation ->
    runCatching {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { continuation.resume(it.result) }
    }.onFailure { continuation.resume(null) }
}

@Composable
actual fun rememberAlerts(onMessage: (String) -> Unit): Alerts? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    fun enable() {
        scope.launch {
            val servers = ConfigStore.alertServerUrls()
            if (servers.isEmpty()) {
                onMessage("Indica en Ajustes los servidores de avisos (la IP del PC y la de la Raspberry)")
                return@launch
            }
            val token = pushToken()
            if (token == null) {
                onMessage("No se han podido activar las notificaciones de Google en este móvil")
                return@launch
            }
            if (AlertServers.register(token) == 0) {
                onMessage("No encuentro los servidores de avisos: ¿estás en el wifi de casa y están encendidos?")
                return@launch
            }
            AlertState.set(true)
            onMessage("Avisos activados: llegarán aunque la app esté cerrada")
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enable()
        else onMessage("Sin permiso de notificaciones no puedo avisarte: actívalo en los ajustes de Android")
    }
    // Al abrir la app se vuelve a registrar el móvil, por si un servidor perdió la lista
    LaunchedEffect(Unit) {
        if (AlertState.enabled) pushToken()?.let { AlertServers.register(it) }
    }

    return Alerts(
        AlertState.enabled,
        toggle = {
            val needsPermission = Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            when {
                AlertState.enabled -> scope.launch {
                    pushToken()?.let { AlertServers.unregister(it) }
                    AlertState.set(false)
                }
                needsPermission -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else -> enable()
            }
        },
        test = {
            scope.launch {
                onMessage(
                    if (AlertServers.test()) "Aviso de prueba pedido al servidor: debería llegar en unos segundos"
                    else "Ningún servidor de avisos contesta",
                )
            }
        },
    )
}
