package app.mirilla

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

actual fun pauseAlerts(seconds: Int) {
    CoroutineScope(Dispatchers.IO).launch { runCatching { AlertServers.pause(seconds) } }
}
