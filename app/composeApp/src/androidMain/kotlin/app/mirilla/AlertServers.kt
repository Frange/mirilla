package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Habla con los servidores de avisos de casa (el PC y la Raspberry): registra el móvil y descarga las fotos. */
internal object AlertServers {
    private fun open(url: String, method: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 4_000
        readTimeout = 8_000
    }

    private fun post(url: String, body: String = "{}"): Boolean = runCatching {
        val connection = open(url, "POST")
        connection.doOutput = true
        connection.outputStream.use { it.write(body.encodeToByteArray()) }
        (connection.responseCode == 200).also { connection.disconnect() }
    }.getOrDefault(false)

    /** Servidores conocidos: los que se escribieron a mano (opcional) y los encontrados solos. */
    private fun known(): List<String> =
        (ConfigStore.alertServerUrls().map { when { it.startsWith("http") -> it; ":" in it -> "http://$it"; else -> "http://$it:8771" } } +
            ConfigStore.foundServers.split(',').filter { it.isNotBlank() }).distinct()

    private fun alive(base: String): Boolean = runCatching {
        val connection = (URL("$base/health").openConnection() as HttpURLConnection).apply {
            connectTimeout = 400
            readTimeout = 1_500
        }
        (connection.responseCode == 200).also { connection.disconnect() }
    }.getOrDefault(false)

    /** Dirección de este móvil en el wifi, sin el último número (p. ej. "192.168.1."), o null si no hay wifi. */
    private fun subnet(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress?.substringBeforeLast('.')?.plus(".")
    }.getOrNull()

    /** Busca solo los servidores de avisos en la red de casa (puerto 8771) y los recuerda. */
    suspend fun discover(): List<String> = withContext(Dispatchers.IO) {
        val prefix = subnet()
        val candidates = known() + (if (prefix == null) emptyList() else (1..254).map { "http://$prefix$it:8771" })
        val found = coroutineScope {
            candidates.distinct().map { async { it.takeIf { alive(it) } } }.awaitAll().filterNotNull()
        }
        if (found.isNotEmpty()) ConfigStore.foundServers = found.joinToString(",")
        found
    }

    /** Registra el móvil en todos los servidores a la vez, para que cualquiera pueda avisarle. */
    suspend fun register(token: String): Int = withContext(Dispatchers.IO) {
        discover().count { post("$it/register", """{"token":"$token"}""") }
    }

    suspend fun unregister(token: String) = withContext(Dispatchers.IO) {
        known().forEach { post("$it/unregister", """{"token":"$token"}""") }
    }

    /** Pide a cada servidor un aviso de prueba, hasta que alguno contesta. Cierto si alguno lo hizo. */
    suspend fun test(): Boolean = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).any { post("$it/test") } || discover().any { post("$it/test") }
    }

    /** Descarga la foto de un aviso, del servidor que la guardó o, si no contesta, de los demás. */
    suspend fun photo(server: String, path: String): ByteArray? = withContext(Dispatchers.IO) {
        (listOf(server) + known()).distinct().firstNotNullOfOrNull { base ->
            runCatching {
                val connection = open(base + path, "GET")
                try {
                    if (connection.responseCode == 200) connection.inputStream.use { it.readBytes() } else null
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }
    }
}
