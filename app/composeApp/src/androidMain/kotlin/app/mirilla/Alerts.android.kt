package app.mirilla

import android.Manifest
import android.app.Activity
import android.net.VpnService
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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
    // Permiso de VPN de Android (solo la primera vez que hace falta el túnel)
    var vpnAnswer by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vpnAnswer?.complete(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(Unit) {
        while (true) { RemoteTunnel.meter(); kotlinx.coroutines.delay(3_000) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching {
                RemoteTunnel.provision()
                RemoteTunnel.update(context) {
                    val intent = VpnService.prepare(context) ?: return@update true
                    val deferred = CompletableDeferred<Boolean>().also { vpnAnswer = it }
                    vpnLauncher.launch(intent)
                    deferred.await()
                }
            }
            // Cada 20 s, o enseguida si la app estaba minimizada y se vuelve a abrir (el túnel se levanta al momento)
            val wasHidden = !appVisible.value
            var waited = 0
            while (waited < 20_000 && !(wasHidden && appVisible.value)) { delay(500); waited += 500 }
        }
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
            AlertServers.homeMode()?.let { !it }?.also { ConfigStore.alertsOn = it }
        },
        setMine = { enabled ->
            AlertServers.setHomeMode(!enabled).also { if (it) ConfigStore.alertsOn = enabled }
        },
        immich = { AlertServers.immichUpload() },
        options = { AlertServers.options() },
        setOptions = { AlertServers.setOptions(it) },
        ptz = { AlertServers.ptz() },
        ptzDo = { tile, dir, ms -> AlertServers.ptzDo(tile, dir, ms) },
        testLeft = { AlertServers.testLeft() },
        setTest = { AlertServers.setTest(it) },
        scan = { AlertServers.scan() },
        setWatch = { id, w -> AlertServers.setWatch(id, w) },
        setAlias = { id, alias -> AlertServers.setAlias(id, alias) },
        setBlocked = { id, blocked -> AlertServers.setBlocked(id, blocked) },
        setImmich = { videos, on -> AlertServers.setImmichUpload(videos, on) },
    )
}
