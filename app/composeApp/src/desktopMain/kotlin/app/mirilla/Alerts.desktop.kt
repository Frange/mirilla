package app.mirilla

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

/**
 * Habla con los servidores de casa desde el Mac o Windows: lo mismo que la página admin
 * (móviles, parámetros, botones de la cámara). Sin avisos en segundo plano: eso solo lo hacen los móviles.
 */
internal object ServerLink {
    private val SHARED_OPTIONS = listOf(
        "quiet_seconds", "photo_delay_seconds", "corner_pan_s", "corner_tilt_s", "home_right_ms", "home_down_ms", "remote_view_minutes",
        "admin_view_minutes", "loading_delay_seconds", "auto_home", "away_seconds", "scan_seconds", "photo_burst", "clip_seconds", "keep_photo_days", "keep_video_days", "immich_keep_photo_days", "immich_keep_video_days", "unsure_seconds", "recheck_after", "recheck_tries",
        "takeover_after_seconds", "snapshot_stream", "clip_stream",
    )

    private fun open(url: String, method: String, connect: Int = 3_000, read: Int = 8_000) =
        (URL(url).openConnection() as HttpURLConnection).apply { requestMethod = method; connectTimeout = connect; readTimeout = read }

    fun get(url: String): String? = runCatching {
        val c = open(url, "GET")
        try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() }.decodeToString() else null } finally { c.disconnect() }
    }.getOrNull()

    fun post(url: String, body: String = "{}"): Boolean = runCatching {
        val c = open(url, "POST")
        c.doOutput = true
        c.outputStream.use { it.write(body.encodeToByteArray()) }
        (c.responseCode == 200).also { c.disconnect() }
    }.getOrDefault(false)

    private fun known(): List<String> =
        (ConfigStore.alertServerUrls().map { when { it.startsWith("http") -> it; ":" in it -> "http://$it"; else -> "http://$it:8771" } } +
            ConfigStore.foundServers.split(',').filter { it.isNotBlank() }).distinct()

    private fun alive(base: String): Boolean = runCatching {
        val c = open("$base/health", "GET", 1_200, 2_500)
        (c.responseCode == 200).also { c.disconnect() }
    }.getOrDefault(false)

    private fun subnet(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress?.substringBeforeLast('.')?.plus(".")
    }.getOrNull()

    suspend fun discover(): List<String> = withContext(Dispatchers.IO) {
        val prefix = subnet()
        val candidates = known() + (if (prefix == null) emptyList() else (1..254).map { "http://$prefix$it:8771" })
        val found = coroutineScope { candidates.distinct().map { async { it.takeIf { alive(it) } } }.awaitAll().filterNotNull() }
        if (found.isNotEmpty()) ConfigStore.foundServers = found.joinToString(",")
        found
    }

    /** Los servidores que contestan; si no hay ninguno conocido, los busca en la red. */
    suspend fun servers(): List<String> = withContext(Dispatchers.IO) { known().ifEmpty { discover() } }

    private fun obj(text: String?): JsonObject? = text?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }

    suspend fun anyPost(path: String, body: String): Boolean = withContext(Dispatchers.IO) { servers().map { post("$it$path", body) }.any { it } }

    suspend fun firstGet(path: String): JsonObject? = withContext(Dispatchers.IO) { servers().firstNotNullOfOrNull { obj(get("$it$path")) } }

    suspend fun phones(): List<Phone> = withContext(Dispatchers.IO) {
        servers().mapNotNull { get("$it/phones") }.flatMap { text ->
            runCatching { Json.parseToJsonElement(text).jsonArray.map { it.jsonObject } }.getOrDefault(emptyList())
        }.distinctBy { it["id"]?.jsonPrimitive?.content }.map {
            fun s(k: String) = it[k]?.jsonPrimitive?.contentOrNull.orEmpty()
            fun b(k: String) = it[k]?.jsonPrimitive?.booleanOrNull ?: false
            Phone(s("id"), s("name").ifBlank { "Móvil" }, it["enabled"]?.jsonPrimitive?.booleanOrNull ?: true, s("seen"),
                alias = s("alias"), blocked = b("blocked"), home = b("home"), how = s("how"), last = s("when"), ip = s("ip"), now = b("now"), debug = b("debug"), kind = s("kind"), checked = it["checked"]?.jsonPrimitive?.intOrNull ?: -1, watch = it["watch"]?.jsonPrimitive?.booleanOrNull ?: true)
        }
    }

    suspend fun options(): Map<String, String>? {
        val settings = firstGet("/admin/data")?.get("settings")?.jsonObject ?: return null
        return SHARED_OPTIONS.associateWith { settings[it]?.jsonPrimitive?.contentOrNull.orEmpty() }
    }

    suspend fun setOptions(values: Map<String, String>): Boolean {
        val body = buildJsonObject {
            for ((key, value) in values) {
                if (key !in SHARED_OPTIONS) continue
                if (key.endsWith("_stream")) put(key, value) else value.toIntOrNull()?.let { put(key, it) }
            }
        }
        if (body.isEmpty()) return false
        return anyPost("/admin/settings", body.toString())
    }

    suspend fun health(): JsonObject? = firstGet("/health")

    suspend fun ptz(): PtzState? = firstGet("/admin/camera")?.let { json ->
        val pos = json["pos"] as? JsonArray
        PtzState(json["home_busy"]?.jsonPrimitive?.booleanOrNull ?: false, pos?.getOrNull(0)?.jsonPrimitive?.intOrNull, pos?.getOrNull(1)?.jsonPrimitive?.intOrNull)
    }
}

/** Los botones de la cámara: se leen y se cambian a través de los servidores (como la página admin); si no contestan, directo a la cámara. */
internal class ServerControl(private val direct: CameraControl) : CameraControl {
    override suspend fun read(): Map<Int, Any> {
        val json = runCatching { ServerLink.firstGet("/admin/camera") }.getOrNull()
        if (json != null && json["ok"]?.jsonPrimitive?.booleanOrNull == true) {
            val dps = json["dps"]?.jsonObject ?: return direct.read()
            return dps.mapNotNull { (k, v) ->
                val key = k.toIntOrNull() ?: return@mapNotNull null
                val p = v as? JsonPrimitive ?: return@mapNotNull null
                val value: Any = p.booleanOrNull ?: p.intOrNull ?: p.content
                key to value
            }.toMap()
        }
        return direct.read()
    }

    override suspend fun write(dp: Int, value: Any) {
        val body = buildJsonObject {
            put("dp", dp)
            when (value) { is Boolean -> put("value", value); is Int -> put("value", value); else -> put("value", value.toString()) }
        }
        if (!ServerLink.anyPost("/admin/camera", body.toString())) direct.write(dp, value)
    }
}

/** Esta app de escritorio se da de alta en los servidores como un dispositivo más (sin avisos) y avisa de que está conectada. */
private suspend fun announce() {
    val token = ConfigStore.desktopToken.ifBlank { ("desktop-" + java.util.UUID.randomUUID().toString()).also { ConfigStore.desktopToken = it } }
    val id = java.security.MessageDigest.getInstance("SHA-1").digest(token.encodeToByteArray()).joinToString("") { "%02x".format(it) }.take(12)
    val os = System.getProperty("os.name").orEmpty().let { if (it.startsWith("Mac")) "Mac" else if (it.startsWith("Win")) "Windows" else it }
    val host = runCatching { java.net.InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrDefault("")
    val body = buildJsonObject { put("token", token); put("name", "$os $host".trim()); put("app", APP_VERSION); put("kind", "desktop") }.toString()
    var registered = false
    while (true) {
        if (!registered) registered = ServerLink.anyPost("/register", body)
        // Con el id, los servidores ven desde dónde se conecta (wifi de casa o túnel) y cuándo
        withContext(Dispatchers.IO) { ServerLink.servers().firstNotNullOfOrNull { ServerLink.get("$it/health?id=$id&dbg=0") } }
        kotlinx.coroutines.delay(20_000)
    }
}

@Composable
actual fun rememberAlerts(onMessage: (String) -> Unit): Alerts? {
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { announce() } }
    return remember {
    Alerts(
        test = { Thread { if (!kotlinx.coroutines.runBlocking { ServerLink.anyPost("/test", "{}") }) onMessage("Ningún servidor de avisos contesta") }.start() },
        phones = { ServerLink.phones() },
        setEnabled = { id, on -> ServerLink.anyPost("/phones", """{"id":"$id","enabled":$on}""") },
        forget = { id -> ServerLink.anyPost("/phones", """{"id":"$id","delete":true}""") },
        mine = { null },
        setMine = { false },
        immich = { ServerLink.health()?.takeIf { it["immich"]?.jsonPrimitive?.intOrNull == 1 }?.let { Pair(it["immich_photos"]?.jsonPrimitive?.intOrNull != 0, it["immich_videos"]?.jsonPrimitive?.intOrNull != 0) } },
        setImmich = { videos, on -> ServerLink.anyPost("/admin/settings", """{"${if (videos) "immich_videos" else "immich_photos"}":${if (on) 1 else 0}}""") },
        options = { ServerLink.options() },
        setOptions = { ServerLink.setOptions(it) },
        ptz = { ServerLink.ptz() },
        ptzDo = { tile, dir, ms -> ServerLink.anyPost("/admin/camera", """{"tile":"$tile","dir":"$dir","ms":$ms}""") },
        testLeft = { ServerLink.health()?.let { it["test_left"]?.jsonPrimitive?.intOrNull ?: 0 } },
        setTest = { on -> ServerLink.anyPost("/admin/settings", """{"test_mode":${if (on) 1 else 0}}""") },
        setWatch = { id, w -> ServerLink.anyPost("/phones", """{"id":"$id","watch":$w}""") },
        scan = { ServerLink.servers().firstOrNull { ServerLink.post("$it/admin/scan") }; Unit },
        setAlias = { id, alias -> ServerLink.anyPost("/phones", buildJsonObject { put("id", id); put("alias", alias) }.toString()) },
        setBlocked = { id, b -> ServerLink.anyPost("/phones", """{"id":"$id","blocked":$b}""") },
    )
    }
}
