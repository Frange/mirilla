package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/** Busca en la red local los equipos con el puerto de vídeo (RTSP, 8554) abierto: la cámara. */
internal fun localPrefix(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress?.substringBeforeLast('.')?.plus(".")
}.getOrNull()

internal suspend fun scanCameras(): List<String> = withContext(Dispatchers.IO) {
    val prefix = localPrefix() ?: return@withContext emptyList()
    coroutineScope {
        (1..254).map { n ->
            async { "$prefix$n".takeIf { ip -> runCatching { Socket().use { it.connect(InetSocketAddress(ip, 8554), 500); true } }.getOrDefault(false) } }
        }.awaitAll().filterNotNull()
    }
}
