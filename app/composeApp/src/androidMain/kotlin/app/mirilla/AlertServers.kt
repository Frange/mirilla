package app.mirilla

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import org.json.JSONArray
import org.json.JSONObject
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
            connectTimeout = 1_200  // por la VPN (WireGuard) la respuesta tarda más que en el wifi
            readTimeout = 2_500
        }
        (connection.responseCode == 200).also { connection.disconnect() }
    }.getOrDefault(false)

    /** Dirección de este móvil en el wifi, sin el último número (p. ej. "192.168.1."), o null si no hay wifi. */
    private fun subnet(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("wg") }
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
        myId = idOf(token)
        val body = JSONObject().put("token", token).put("name", "${Build.MANUFACTURER} ${Build.MODEL}").put("app", APP_VERSION).toString()
        discover().count { post("$it/register", body) }
    }

    private fun get(url: String): String? = runCatching {
        val connection = open(url, "GET")
        try {
            if (connection.responseCode == 200) connection.inputStream.bufferedReader().readText() else null
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** Móviles registrados en los servidores de casa (la misma lista de cada uno, unida). */
    suspend fun phones(): List<Phone> = withContext(Dispatchers.IO) {
        val servers = known().ifEmpty { discover() }
        val all = servers.mapNotNull { get("$it/phones") }.flatMap { text ->
            val array = JSONArray(text)
            (0 until array.length()).map { array.getJSONObject(it) }
        }
        all.distinctBy { it.getString("id") }.map {
            Phone(
                it.getString("id"), it.optString("name", "Móvil"), it.optBoolean("enabled", true), it.optString("seen"),
                alias = it.optString("alias"), blocked = it.optBoolean("blocked"), home = it.optBoolean("home"), how = it.optString("how"),
                last = it.optString("when"), ip = it.optString("ip"), now = it.optBoolean("now"), debug = it.optBoolean("debug"), kind = it.optString("kind"), checked = it.optInt("checked", -1), watch = it.optBoolean("watch", true),
            )
        }
    }

    /** Pide a los servidores que no avisen durante [seconds] segundos. */
    suspend fun pause(seconds: Int) = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).forEach { post("$it/pause", """{"seconds":$seconds}""") }
    }

    /** Pide el acceso remoto (túnel) a todos los servidores de casa que lo ofrecen; devuelve la respuesta (JSON) de cada uno. */
    suspend fun requestTunnels(publicKey: String): List<String> = withContext(Dispatchers.IO) {
        val body = JSONObject().put("pub", publicKey).put("name", "${Build.MANUFACTURER} ${Build.MODEL}").put("id", myId.orEmpty()).toString()
        (known().ifEmpty { discover() }).mapNotNull { base ->
            runCatching {
                val connection = open("$base/wg/register", "POST")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.encodeToByteArray()) }
                try {
                    if (connection.responseCode == 200) connection.inputStream.bufferedReader().readText() else null
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }
    }

    /** Parámetros que se copian entre los servidores y que se pueden cambiar desde el modo debug. */
    private val SHARED_OPTIONS = listOf("quiet_seconds", "photo_delay_seconds", "corner_pan_s", "corner_tilt_s", "home_right_ms", "home_down_ms", "remote_view_minutes", "admin_view_minutes", "loading_delay_seconds", "auto_home", "away_seconds", "scan_seconds", "photo_burst", "clip_seconds", "keep_photo_days", "keep_video_days", "immich_keep_photo_days", "immich_keep_video_days", "unsure_seconds", "recheck_after", "recheck_tries", "takeover_after_seconds", "snapshot_stream", "clip_stream")

    suspend fun options(): Map<String, String>? = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).firstNotNullOfOrNull { get("$it/admin/data") }?.let { text ->
            runCatching {
                val settings = JSONObject(text).getJSONObject("settings")
                SHARED_OPTIONS.associateWith { settings.opt(it)?.toString().orEmpty() }
            }.getOrNull()
        }
    }

    suspend fun setOptions(values: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject()
        for ((key, value) in values) {
            if (key !in SHARED_OPTIONS) continue
            if (key.endsWith("_stream")) body.put(key, value) else value.toIntOrNull()?.let { body.put(key, it) }
        }
        if (body.length() == 0) return@withContext false
        (known().ifEmpty { discover() }).map { post("$it/admin/settings", body.toString()) }.any { it }
    }

    /** Movimientos de la cámara que hace el servidor (con tiempos exactos): ir a la esquina, a la base, pasos y guardar. */
    suspend fun ptzDo(tile: String, dir: String, ms: Int): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().put("tile", tile).put("dir", dir).put("ms", ms).toString()
        (known().ifEmpty { discover() }).any { post("$it/admin/camera", body) }
    }

    suspend fun ptz(): PtzState? = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).firstNotNullOfOrNull { get("$it/admin/camera") }?.let { text ->
            runCatching {
                val json = JSONObject(text)
                val pos = json.optJSONArray("pos")
                PtzState(json.optBoolean("home_busy"), pos?.getInt(0), pos?.getInt(1))
            }.getOrNull()
        }
    }

    /** El código de depuración lo comprueba el servidor: cierto/falso, o null si ninguno contesta. */
    suspend fun unlock(code: String): Boolean? {
        val servers = withContext(Dispatchers.IO) { known().ifEmpty { discover() } }
        return unlockDebugJvm(code, servers)
    }

    /** Cierto si alguno de los servidores de casa contesta ahora mismo. */
    suspend fun anyAlive(): Boolean = withContext(Dispatchers.IO) {
        coroutineScope { known().map { async { alive(it) } }.awaitAll().any { it } }
    }

    /** Identificador de este móvil en los servidores: se manda al consultar, para que admin vea desde dónde se conecta. */
    @Volatile private var myId: String? = null

    private suspend fun health(): JSONObject? = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).firstNotNullOfOrNull { get("$it/health" + (myId?.let { id -> "?id=$id" + (if (ConfigStore.fullMode) "&dbg=1" else "&dbg=0") } ?: "")) }?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    /** Modo casa de los servidores (null si no responde ninguno). */
    suspend fun homeMode(): Boolean? = health()?.let {
        // La posición base la fija el servidor (admin): derecha y abajo desde la esquina de arriba a la izquierda, en milisegundos
        if (it.has("corner_pan_s")) ConfigStore.cornerPan = it.getInt("corner_pan_s")
        if (it.has("loading_delay_seconds")) ConfigStore.loadingDelay = it.getInt("loading_delay_seconds")
        if (it.has("remote_view_minutes")) ConfigStore.remoteMinutes = it.getInt("remote_view_minutes")
        if (it.has("corner_tilt_s")) ConfigStore.cornerTilt = it.getInt("corner_tilt_s")
        if (it.has("home_right_ms") && it.has("home_down_ms")) ConfigStore.home = it.getLong("home_right_ms") to -it.getLong("home_down_ms")
        it.optInt("home_mode", 0) == 1
    }

    /** Si los servidores suben (fotos, vídeos) a Immich; null si no responden o no tienen Immich. */
    suspend fun immichUpload(): Pair<Boolean, Boolean>? =
        health()?.takeIf { it.optInt("immich", 0) == 1 }?.let { Pair(it.optInt("immich_photos", 1) == 1, it.optInt("immich_videos", 1) == 1) }

    private suspend fun setting(key: String, on: Boolean): Boolean = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).map { post("$it/admin/settings", """{"$key":${if (on) 1 else 0}}""") }.any { it }
    }

    suspend fun setHomeMode(on: Boolean): Boolean = setting("home_mode", on)

    /** Comprobar ya qué móviles hay en casa (un servidor se lo pasa al otro). */
    suspend fun scan() = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).firstOrNull { post("$it/admin/scan") }
        Unit
    }

    suspend fun setWatch(id: String, watch: Boolean) = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).forEach { post("$it/phones", JSONObject().put("id", id).put("watch", watch).toString()) }
    }

    suspend fun setAlias(id: String, alias: String) = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).forEach { post("$it/phones", JSONObject().put("id", id).put("alias", alias).toString()) }
    }

    suspend fun setBlocked(id: String, blocked: Boolean) = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).forEach { post("$it/phones", JSONObject().put("id", id).put("blocked", blocked).toString()) }
    }

    suspend fun testLeft(): Int? = health()?.optInt("test_left", 0)

    suspend fun setTest(on: Boolean): Boolean = setting("test_mode", on)

    suspend fun setImmichUpload(videos: Boolean, on: Boolean): Boolean = setting(if (videos) "immich_videos" else "immich_photos", on)

    suspend fun setEnabled(id: String, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        (known().ifEmpty { discover() }).map { post("$it/phones", JSONObject().put("id", id).put("enabled", enabled).toString()) }.any { it }
    }

    /** Identificador de este móvil en los servidores (el mismo que ellos calculan a partir de su dirección de Google). */
    fun idOf(token: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(token.encodeToByteArray()).joinToString("") { "%02x".format(it) }.take(12)

    suspend fun forget(id: String) = withContext(Dispatchers.IO) {
        known().forEach { post("$it/phones", JSONObject().put("id", id).put("delete", true).toString()) }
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
