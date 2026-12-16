package app.mirilla

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** La dirección de este móvil para las notificaciones push de Google; null si no se pudo obtener. */
private suspend fun pushToken(): String? = suspendCancellableCoroutine { continuation ->
    runCatching {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { continuation.resume(it.result) }
    }.onFailure { continuation.resume(null) }
}

/**
 * Los avisos están siempre activos. Cada vez que se abre la app, el móvil se da de alta solo en los
 * servidores de casa si está en su wifi (si ya estaba, no cambia nada; si se desmarcó en el modo
 * depuración, sigue desmarcado).
 */
@Composable
actual fun rememberAlerts(onMessage: (String) -> Unit): Alerts? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) onMessage("Sin permiso de notificaciones no podré avisarte: actívalo en los ajustes de Android")
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        pushToken()?.let { AlertServers.register(it) }
    }
    return Alerts(
        test = {
            scope.launch {
                onMessage(
                    if (AlertServers.test()) "Aviso de prueba pedido: debería llegar en unos segundos"
                    else "Ningún servidor de avisos contesta",
                )
            }
        },
        phones = { AlertServers.phones() },
        setEnabled = { id, enabled -> AlertServers.setEnabled(id, enabled) },
        forget = { id -> AlertServers.forget(id) },
        mine = {
            val id = pushToken()?.let { AlertServers.idOf(it) }
            val enabled = id?.let { mine -> AlertServers.phones().firstOrNull { it.id == mine }?.enabled }
            enabled?.also { ConfigStore.alertsOn = it }
        },
        setMine = { enabled ->
            val id = pushToken()?.let { AlertServers.idOf(it) }
            (id != null && AlertServers.setEnabled(id, enabled)).also { if (it) ConfigStore.alertsOn = enabled }
        },
    )
}
