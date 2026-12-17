package app.mirilla

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val ALERT_CHANNEL = "avisos"
private const val ALERT_ID = 2

/** Muestra los avisos de la cámara: primero el texto y, cuando llega, la foto. */
internal object Notifier {
    /**
     * Un solo aviso en pantalla: si hay avisos sin leer, se suman sus horas y se enseña la última foto.
     * [fresh] es falso cuando solo se completa con la foto un aviso que ya se había contado.
     */
    fun show(context: Context, title: String, time: String, jpeg: ByteArray?, from: String = "", preview: Boolean = false, fresh: Boolean = true) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val prefs = context.getSharedPreferences("avisos", Context.MODE_PRIVATE)
        // Si el aviso anterior sigue en pantalla, no se ha leído: se acumula; si no, se empieza de cero
        val unread = manager.activeNotifications.any { it.id == ALERT_ID }
        var times = if (unread) prefs.getString("horas", "").orEmpty().split(",").filter { it.isNotBlank() } else emptyList()
        if (fresh || time !in times) times = (times + time).takeLast(10)
        prefs.edit().putString("horas", times.joinToString(",")).apply()
        manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Movimiento y personas", NotificationManager.IMPORTANCE_HIGH))
        val picture = jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        // También la vista previa (fuera de casa llega solo esa) se guarda, para que tocar el aviso abra siempre una foto
        val saved = if (jpeg != null && picture != null) runCatching { savePhoto(context, jpeg) }.getOrNull() else null
        manager.notify(ALERT_ID, build(context, title, times, from, picture, saved, preview))
    }

    /** Aviso corto sin foto (quién se ha conectado, para los móviles con depuración). */
    fun simple(context: Context, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("presencia", "Quién se conecta (depuración)", NotificationManager.IMPORTANCE_DEFAULT))
        val notification = Notification.Builder(context, "presencia").setSmallIcon(R.drawable.ic_aviso).setContentTitle(title).setContentText(text)
            .setContentIntent(openApp(context)).setAutoCancel(true).build()
        manager.notify(1000 + (System.currentTimeMillis() % 1000).toInt(), notification)
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )

    // La foto queda en la galería (Imágenes/Mirilla): se puede abrir, compartir o borrar desde ahí
    private fun savePhoto(context: Context, jpeg: ByteArray): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val name = "Mirilla " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Mirilla")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { it.write(jpeg) }
        // Modo básico: solo la última foto; modo completo (depuración): las 20 últimas
        prune(context, uri, if (ConfigStore.fullMode) 20 else 1)
        return uri
    }

    /** Borra las fotos de Mirilla más antiguas, dejando [keep]; la recién guardada [current] nunca se borra. */
    private fun prune(context: Context, current: Uri, keep: Int) = runCatching {
        val resolver = context.contentResolver
        val ids = resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
            arrayOf("Pictures/Mirilla%", "Mirilla %"), "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC",
        )?.use { cursor -> generateSequence { if (cursor.moveToNext()) cursor.getLong(0) else null }.toList() }.orEmpty()
        ids.drop(keep).forEach { id ->
            val old = android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            if (old != current) resolver.delete(old, null, null)
        }
    }

    private fun build(context: Context, title: String, times: List<String>, from: String, picture: Bitmap?, saved: Uri?, preview: Boolean): Notification {
        val time = times.last()
        val hours = times.joinToString(" · ") + if (from.isNotBlank()) " · $from" else ""
        val builder = Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle(if (times.size > 1) "${times.size} avisos de la cámara" else title)
            .setContentText(if (times.size > 1) "A las $hours" else if (picture != null && saved != null) "A las $hours · toca para abrir la foto" + (if (preview) " (vista previa)" else "") else "A las $hours")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
        if (picture == null) {
            // Sin foto también se puede desplegar, para leer todas las horas
            builder.setStyle(Notification.BigTextStyle().bigText("Avisos a las $hours" + if (times.size > 1) "\nÚltimo a las $time" else ""))
        } else {
            builder.setLargeIcon(picture)
            builder.setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?).setSummaryText(if (times.size > 1) "Última foto, a las $time. Avisos: $hours" else null))
        }
        if (saved != null) {
            val view = PendingIntent.getActivity(
                context, 3,
                Intent(Intent.ACTION_VIEW).setDataAndType(saved, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val share = PendingIntent.getActivity(
                context, 4,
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
        builder.addAction(Notification.Action.Builder(null, "Abrir app", openApp(context)).build())
        return builder.build()
    }
}
