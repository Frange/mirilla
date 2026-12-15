package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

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

    /** Registra el móvil en todos los servidores a la vez, para que cualquiera pueda avisarle. */
    suspend fun register(token: String): Int = withContext(Dispatchers.IO) {
        ConfigStore.alertServerUrls().count { post("$it/register", """{"token":"$token"}""") }
    }

    suspend fun unregister(token: String) = withContext(Dispatchers.IO) {
        ConfigStore.alertServerUrls().forEach { post("$it/unregister", """{"token":"$token"}""") }
    }

    /** Pide a cada servidor un aviso de prueba, hasta que alguno contesta. Cierto si alguno lo hizo. */
    suspend fun test(): Boolean = withContext(Dispatchers.IO) {
        ConfigStore.alertServerUrls().any { post("$it/test") }
    }

    /** Descarga la foto de un aviso, del servidor que la guardó o, si no contesta, de los demás. */
    suspend fun photo(server: String, path: String): ByteArray? = withContext(Dispatchers.IO) {
        (listOf(server) + ConfigStore.alertServerUrls()).distinct().firstNotNullOfOrNull { base ->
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
