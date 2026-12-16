package app.mirilla

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Recibe los avisos que manda el servidor de casa por las notificaciones push de Google. */
class PushService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        if (ConfigStore.alerts) scope.launch { AlertServers.register(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!ConfigStore.alerts) return
        val data = message.data
        val title = data["title"] ?: "Se ha detectado movimiento"
        val time = data["time"].orEmpty()
        val from = data["origin"].orEmpty()
        // El aviso sale ya; si hay foto y llega a tiempo, lo completa
        Notifier.show(this, title, time, null, from)
        val photo = data["photo"] ?: return
        val jpeg = runBlocking { AlertServers.photo(data["server"].orEmpty(), photo) } ?: return
        Notifier.show(this, title, time, jpeg, from)
    }
}
