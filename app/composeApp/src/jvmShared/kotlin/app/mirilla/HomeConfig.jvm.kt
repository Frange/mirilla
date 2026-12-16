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

/** Busca los servidores de casa en el wifi (puerto 8771) y les pide la conexión de la cámara; null si no hay ninguno. */
internal suspend fun loadHomeConfig(): CameraConfig? = withContext(Dispatchers.IO) {
    val prefix = localPrefix() ?: return@withContext null
    val servers = coroutineScope {
        (1..254).map { n -> async { "http://$prefix$n:8771".takeIf { httpGet("$it/health", 400) != null } } }.awaitAll().filterNotNull()
    }
    servers.firstNotNullOfOrNull { server ->
        httpGet("$server/config", 2_000)?.let { text ->
            runCatching {
                val json = Json.parseToJsonElement(text).jsonObject
                CameraConfig(
                    host = json.getValue("host").jsonPrimitive.content,
                    port = json.getValue("port").jsonPrimitive.int,
                    user = json.getValue("user").jsonPrimitive.content,
                    password = json.getValue("password").jsonPrimitive.content,
                    deviceId = json.getValue("deviceId").jsonPrimitive.content,
                    localKey = json.getValue("localKey").jsonPrimitive.content,
                )
            }.getOrNull()
        }
    }
}
