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
    fun show(context: Context, title: String, time: String, jpeg: ByteArray?, from: String = "") {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Movimiento y personas", NotificationManager.IMPORTANCE_HIGH))
        val picture = jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val saved = if (jpeg != null && picture != null) runCatching { savePhoto(context, jpeg) }.getOrNull() else null
        manager.notify(ALERT_ID, build(context, title, time + if (from.isNotBlank()) " · $from" else "", picture, saved))
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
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
        return uri
    }

    private fun build(context: Context, title: String, time: String, picture: Bitmap?, saved: Uri?): Notification {
        val builder = Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle(title)
            .setContentText(if (picture != null) "A las $time · toca para abrir la foto" else "A las $time")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
        if (picture != null) {
            builder.setLargeIcon(picture)
            builder.setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?))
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
        return builder.build()
    }
}
