package app.mirilla

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Contexto de la aplicación, para instalar sin depender de la pantalla. */
internal lateinit var appContext: Context

actual fun updateAssetName(version: String) = "Mirilla-$version.apk"

actual suspend fun installUpdate(info: UpdateInfo, onStatus: (String) -> Unit) {
    val context = appContext
    if (!context.packageManager.canRequestPackageInstalls()) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        onStatus("Permite instalar desde Mirilla, vuelve atrás y pulsa Actualizar otra vez")
        return
    }
    val apk = File(context.cacheDir, "update/Mirilla-${info.version}.apk")
    onStatus("Descargando…")
    download(info.url, apk) { onStatus("Descargando… $it %") }
    onStatus("Instalando…")
    withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("mirilla", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            // Android pide confirmación con su propia pantalla; la abre el receptor
            val done = PendingIntent.getBroadcast(
                context, id, Intent(context, UpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(done.intentSender)
        }
    }
    onStatus("Confirma la instalación en la pantalla de Android")
}

class UpdateReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
