package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

private fun httpGet(url: String, connectMs: Int): String? = runCatching {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = connectMs
        readTimeout = 3_000
    }
    try {
        if (connection.responseCode == 200) connection.inputStream.bufferedReader().readText() else null
    } finally {
        connection.disconnect()
    }
}.getOrNull()

private val SCRAMBLE_KEY = "mirilla-home-v1".encodeToByteArray()

/** Deshace el mezclado del servidor (XOR con una secuencia SHA-256): evita leerlo de un vistazo, no es seguridad real. */
private fun unscramble(data: ByteArray, nonce: String): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices step 32) {
        val block = java.security.MessageDigest.getInstance("SHA-256").digest(SCRAMBLE_KEY + nonce.encodeToByteArray() + (i / 32).toString().encodeToByteArray())
        for (j in 0 until minOf(32, data.size - i)) out[i + j] = (data[i + j].toInt() xor block[j].toInt()).toByte()
    }
    return out
}

private fun httpPost(url: String, body: String): String? = runCatching {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        doOutput = true
        connectTimeout = 2_000
        readTimeout = 3_000
    }
    try {
        connection.outputStream.use { it.write(body.encodeToByteArray()) }
        if (connection.responseCode == 200) connection.inputStream.bufferedReader().readText() else null
    } finally {
        connection.disconnect()
    }
}.getOrNull()

/** Código de depuración comprobado por los servidores de casa (cierto/falso; null si ninguno contesta). */
internal suspend fun unlockDebugJvm(code: String, known: List<String>? = null): Boolean? = withContext(Dispatchers.IO) {
    var answered = false
    for (server in known ?: homeServers.ifEmpty { findHomeServers() }) {
        val status = runCatching {
            val connection = (URL("$server/debug/unlock").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 3_000
                readTimeout = 4_000
            }
            try {
                val body = kotlinx.serialization.json.buildJsonObject { put("code", kotlinx.serialization.json.JsonPrimitive(code)) }.toString()
                connection.outputStream.use { it.write(body.encodeToByteArray()) }
                connection.responseCode
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
        if (status == 200) return@withContext true
        if (status != null) answered = true
    }
    if (answered) false else null
}

@Volatile private var homeServers: List<String> = emptyList()

/** Pide a los servidores de casa conocidos que no avisen durante [seconds] segundos. */
internal fun pauseAlertsJvm(seconds: Int) {
    Thread {
        runCatching {
            val servers = homeServers.ifEmpty { findHomeServers() }
            servers.forEach { httpPost("$it/pause", """{"seconds":$seconds}""") }
        }
    }.apply { isDaemon = true }.start()
}

private fun findHomeServers(): List<String> {
    val prefix = localPrefix() ?: return emptyList()
    val found = (1..254).toList().parallelStream().map { "http://$prefix$it:8771".takeIf { url -> httpGet("$url/health", 400) != null } }
        .toList().filterNotNull()
    homeServers = found
    return found
}

/** Busca los servidores de casa en el wifi (puerto 8771) y les pide la conexión de la cámara; null si no hay ninguno. */
internal suspend fun loadHomeConfig(): CameraConfig? = withContext(Dispatchers.IO) {
    val prefix = localPrefix() ?: return@withContext null
    val servers = coroutineScope {
        (1..254).map { n -> async { "http://$prefix$n:8771".takeIf { httpGet("$it/health", 400) != null } } }.awaitAll().filterNotNull()
    }
    homeServers = servers
    servers.firstNotNullOfOrNull { server ->
        val nonce = java.util.UUID.randomUUID().toString().replace("-", "")
        httpPost("$server/config", """{"n":"$nonce"}""")?.let { text ->
            runCatching {
                val json = Json.parseToJsonElement(unscramble(java.util.Base64.getDecoder().decode(text.trim()), nonce).decodeToString()).jsonObject
                // Nombres discretos a propósito: ip, name (usuario), alias (contraseña), ref (id) y code (clave)
                CameraConfig(
                    host = json.getValue("ip").jsonPrimitive.content,
                    port = json.getValue("port").jsonPrimitive.int,
                    user = json.getValue("name").jsonPrimitive.content,
                    password = json.getValue("alias").jsonPrimitive.content,
                    deviceId = json.getValue("ref").jsonPrimitive.content,
                    localKey = json.getValue("code").jsonPrimitive.content,
                )
            }.getOrNull()
        }
    }
}
