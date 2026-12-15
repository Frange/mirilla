package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val RELEASES = "https://api.github.com/repos/Frange/mirilla/releases/latest"

actual suspend fun latestRelease(): Pair<String, Map<String, String>>? = withContext(Dispatchers.IO) {
    val connection = URL(RELEASES).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "Mirilla")
        if (connection.responseCode != 200) return@withContext null
        val json = Json.parseToJsonElement(connection.inputStream.use { it.readBytes() }.decodeToString()).jsonObject
        val assets = json.getValue("assets").jsonArray.associate {
            val asset = it.jsonObject
            asset.getValue("name").jsonPrimitive.content to asset.getValue("browser_download_url").jsonPrimitive.content
        }
        json.getValue("tag_name").jsonPrimitive.content to assets
    } catch (e: Exception) {
        null
    } finally {
        connection.disconnect()
    }
}

/** Descarga a un fichero, contando el avance en porcentaje. */
internal suspend fun download(url: String, target: File, onPercent: (Int) -> Unit) = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "Mirilla")
        val total = connection.contentLengthLong
        target.parentFile?.mkdirs()
        connection.inputStream.use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    done += n
                    val percent = if (total > 0) (done * 100 / total).toInt() else 0
                    if (percent != last) { last = percent; onPercent(percent) }
                }
            }
        }
    } finally {
        connection.disconnect()
    }
}
