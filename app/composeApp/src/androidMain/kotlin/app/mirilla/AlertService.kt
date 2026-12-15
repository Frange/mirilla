package app.mirilla

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** True con la app en pantalla. */
internal val appVisible = MutableStateFlow(false)

// Canal nuevo: la importancia de uno ya creado no se puede bajar
private const val STATUS_CHANNEL = "estado_discreto"
private const val ALERT_CHANNEL = "avisos"
private const val STATUS_ID = 1
private const val ALERT_ID = 2
private const val STOP = "app.mirilla.STOP"
private const val QUIET_MS = 60_000L

/** Sigue escuchando la cámara con la app cerrada. Solo funciona en la red de la cámara. */
class AlertService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var watching: CameraConfig? = null
    private var lastAlert = 0L
    private var state = "Conectando con la cámara…"
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        manager.deleteNotificationChannel("estado")
        // Mínima: sin sonido, sin icono arriba y sin salir en la pantalla de bloqueo. Android obliga a
        // tener una notificación mientras se escucha en segundo plano, pero así casi no se ve.
        manager.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "Escucha activa", NotificationManager.IMPORTANCE_MIN).apply {
                lockscreenVisibility = Notification.VISIBILITY_SECRET
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Movimiento y ruido", NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground va siempre primero: Android lo exige tras startForegroundService
        val notification = status(state)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(STATUS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(STATUS_ID, notification)
        }
        val config = ConfigStore.load()
        if (intent?.action == STOP || !ConfigStore.alerts || config.host.isBlank()) {
            AlertState.set(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        keepAwake()
        if (config != watching || job?.isActive != true) {
            job?.cancel()
            watching = config
            job = scope.launch {
                watchMotion(
                    config, appVisible,
                    onConnection = { up ->
                        scope.launch {
                            state = if (up) "Escuchando la cámara" else "Sin conexión con la cámara"
                            manager.notify(STATUS_ID, status(state))
                        }
                    },
                    onEvent = { scope.launch { alert(it) } },
                )
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    // Con la pantalla apagada el móvil dormiría el procesador y el wifi
    @Suppress("DEPRECATION")
    private fun keepAwake() {
        if (wake != null) return
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mirilla:avisos").apply { acquire() }
        wifi = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "mirilla:avisos").apply { acquire() }
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun status(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AlertService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle("Mirilla: avisos activados")
            .setContentText(text)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .addAction(Notification.Action.Builder(null, "Desactivar", stop).build())
            .build()
    }

    private fun alert(event: String) {
        val now = System.currentTimeMillis()
        // La cámara repite el aviso mientras dura el movimiento
        if (now - lastAlert < QUIET_MS) return
        lastAlert = now
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
        // El aviso sale ya; la foto lo completa en cuanto el vídeo la da
        manager.notify(ALERT_ID, alertNotification(event, time, null))
        val config = watching ?: return
        scope.launch {
            val jpeg = runCatching { grabFrame(this@AlertService, config) }.getOrNull() ?: return@launch
            val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@launch
            manager.notify(ALERT_ID, alertNotification(event, time, picture))
        }
    }

    private fun alertNotification(event: String, time: String, picture: Bitmap?): Notification =
        Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle(event)
            .setContentText("Cámara, a las $time")
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true) // al llegar la foto no vuelve a sonar
            .apply {
                if (picture != null) {
                    setLargeIcon(picture)
                    setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?))
                }
            }
            .build()
}
