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
import android.content.ContentValues
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.MediaStore
import android.provider.Settings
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** True con la app en pantalla. */
internal val appVisible = MutableStateFlow(false)

// Canal nuevo: la importancia de uno ya creado no se puede bajar
private const val STATUS_CHANNEL = "estado_discreto"
private const val ALERT_CHANNEL = "avisos"
private const val STATUS_ID = 1
private const val ALERT_ID = 2
private const val LOST_ID = 3
private const val LOST_AFTER_MS = 45_000L
private const val STOP = "app.mirilla.STOP"
internal const val TEST_ALERT = "app.mirilla.TEST"
private const val QUIET_MS = 60_000L

/** Sigue escuchando la cámara con la app cerrada. Solo funciona en la red de la cámara. */
class AlertService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var watching: CameraConfig? = null
    private var lastAlert = 0L
    private var lostJob: Job? = null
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
        val notification = status()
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
                        scope.launch { connection(up) }
                    },
                    onEvent = { scope.launch { alert(it) } },
                )
            }
        }
        if (intent?.action == TEST_ALERT) {
            lastAlert = 0 // la prueba se salta la espera entre avisos
            alert(MOTION)
        }
        return START_STICKY
    }

    // Un corte corto no avisa: solo si la cámara sigue sin responder pasado un rato
    private fun connection(up: Boolean) {
        lostJob?.cancel()
        if (up) {
            manager.cancel(LOST_ID)
            return
        }
        lostJob = scope.launch {
            delay(LOST_AFTER_MS)
            manager.notify(
                LOST_ID,
                Notification.Builder(this@AlertService, ALERT_CHANNEL)
                    .setSmallIcon(R.drawable.ic_aviso)
                    .setContentTitle("Se ha cortado la conexión con la cámara")
                    .setContentText("No llegan avisos hasta que vuelva. Comprueba que el móvil está en la wifi de casa y que la cámara tiene corriente.")
                    .setStyle(Notification.BigTextStyle().bigText("No llegan avisos hasta que vuelva. Comprueba que el móvil está en la wifi de casa y que la cámara tiene corriente."))
                    .setContentIntent(openApp())
                    .setAutoCancel(true)
                    .build(),
            )
        }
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

    private fun status(): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AlertService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        // Android obliga a tener esta notificación mientras se escucha en segundo plano; si se apaga su canal
        // en los ajustes, el servicio sigue funcionando y no vuelve a verse
        val hide = PendingIntent.getActivity(
            this, 2,
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, STATUS_CHANNEL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle("Vigilando la cámara")
            .setContentIntent(openApp())
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .addAction(Notification.Action.Builder(null, "Ocultar", hide).build())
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
        manager.notify(ALERT_ID, alertNotification(event, time, null, null))
        val config = watching ?: return
        scope.launch {
            val jpeg = runCatching { grabFrame(this@AlertService, config) }.getOrNull() ?: return@launch
            val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@launch
            val saved = runCatching { savePhoto(jpeg, now) }.getOrNull()
            manager.notify(ALERT_ID, alertNotification(event, time, picture, saved))
        }
    }

    // La foto queda en la galería (Imágenes/Mirilla), así se puede abrir, compartir o borrar desde ahí
    private fun savePhoto(jpeg: ByteArray, at: Long): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val name = "Mirilla " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date(at)) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Mirilla")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        contentResolver.openOutputStream(uri)?.use { it.write(jpeg) }
        return uri
    }

    private fun alertNotification(event: String, time: String, picture: Bitmap?, saved: Uri?): Notification {
        val title = when (event) {
            MOTION -> "Se ha detectado movimiento"
            PERSON -> "Se ha detectado una persona"
            NOISE -> "Se ha detectado ruido"
            else -> event
        }
        val builder = Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle(title)
            .setContentText(if (picture == null) "A las $time · preparando la foto…" else "A las $time · toca para abrir la foto")
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true) // al llegar la foto no vuelve a sonar
        if (picture != null) {
            builder.setLargeIcon(picture)
            builder.setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?))
        }
        if (saved != null) {
            val view = PendingIntent.getActivity(
                this, 3,
                Intent(Intent.ACTION_VIEW).setDataAndType(saved, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val share = PendingIntent.getActivity(
                this, 4,
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, saved)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "Compartir foto",
                ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(view)
            builder.addAction(Notification.Action.Builder(null, "Abrir foto", view).build())
            builder.addAction(Notification.Action.Builder(null, "Compartir", share).build())
        }
        return builder.build()
    }
}
