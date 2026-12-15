package app.mirilla

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Estado compartido con el servicio, que también puede apagar los avisos. */
internal object AlertState {
    var enabled by mutableStateOf(ConfigStore.alerts)
        private set

    fun set(context: Context, on: Boolean, askBattery: Boolean = false) {
        ConfigStore.alerts = on
        enabled = on
        val service = Intent(context, AlertService::class.java)
        if (on) {
            context.startForegroundService(service)
            // Sin esto, con la pantalla apagada Android duerme la red y los avisos no llegan
            val power = context.getSystemService(android.os.PowerManager::class.java)
            if (askBattery && !power.isIgnoringBatteryOptimizations(context.packageName)) {
                runCatching {
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(android.net.Uri.parse("package:" + context.packageName))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        } else context.stopService(service)
    }
}

@Composable
actual fun rememberAlerts(onMessage: (String) -> Unit): Alerts? {
    val context = LocalContext.current.applicationContext
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) AlertState.set(context, true, askBattery = true)
        else onMessage("Sin permiso de notificaciones no puedo avisarte: actívalo en los ajustes de Android")
    }
    // Tras reiniciar el móvil o cambiar la configuración, se vuelve a poner en marcha
    LaunchedEffect(Unit) { if (AlertState.enabled) AlertState.set(context, true) }

    val test = {
        context.startForegroundService(Intent(context, AlertService::class.java).setAction(TEST_ALERT))
        onMessage("Aviso de prueba enviado: mira las notificaciones")
    }
    return Alerts(AlertState.enabled, toggle = {
        val needsPermission = Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        when {
            AlertState.enabled -> AlertState.set(context, false)
            needsPermission -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> AlertState.set(context, true, askBattery = true)
        }
    }, test = test)
}
