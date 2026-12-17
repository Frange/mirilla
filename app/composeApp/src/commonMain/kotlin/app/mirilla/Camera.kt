package app.mirilla

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.russhwolf.settings.Settings

data class CameraConfig(
    val host: String = "",
    val port: Int = 8554,
    val user: String = "admin",
    val password: String = "",
    val deviceId: String = "",
    val localKey: String = "",
) {
    val canControl get() = deviceId.isNotBlank() && localKey.length == 16
}

/** Rutas RTSP de la cámara. /stream0 es la principal; /stream1 suele ser la de baja calidad. */
enum class Quality(val label: String, val path: String) {
    HD("HD", "/stream0"),
    SD("SD", "/stream1"),
}

fun CameraConfig.rtspUrl(quality: Quality, withCredentials: Boolean): String {
    val credentials = if (withCredentials && user.isNotEmpty()) "${percentEncode(user)}:${percentEncode(password)}@" else ""
    return "rtsp://$credentials$host:$port${quality.path}"
}

private fun percentEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt().toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c)
        else append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
    }
}

object ConfigStore {
    private val settings by lazy { Settings() }

    fun load() = CameraConfig(
        host = settings.getString("host", ""),
        port = settings.getInt("port", 8554),
        user = settings.getString("user", "admin"),
        password = settings.getString("password", ""),
        deviceId = settings.getString("deviceId", ""),
        localKey = settings.getString("localKey", ""),
    )

    fun save(config: CameraConfig) {
        settings.putString("host", config.host)
        settings.putInt("port", config.port)
        settings.putString("user", config.user)
        settings.putString("password", config.password)
        settings.putString("deviceId", config.deviceId)
        settings.putString("localKey", config.localKey)
    }

    /** Preferencias de la interfaz: no forman parte de las claves que se exportan. */
    var muted: Boolean
        get() = settings.getBoolean("muted", false)
        set(value) = settings.putBoolean("muted", value)

    /** Posición base de la cámara: milisegundos de giro (derecha, arriba) desde la esquina de arriba a la izquierda. */
    var home: Pair<Long, Long>?
        get() = settings.getString("home", "").split(",").takeIf { it.size == 2 }
            ?.let { (x, y) -> (x.toLongOrNull() ?: return null) to (y.toLongOrNull() ?: return null) }
        set(value) = settings.putString("home", value?.let { "${it.first},${it.second}" } ?: "")

    /** Último estado conocido de los avisos de este móvil (se confirma con los servidores en el wifi de casa). */
    var alertsOn: Boolean
        get() = settings.getBoolean("alertsOn", true)
        set(value) = settings.putBoolean("alertsOn", value)

    /** Si la cámara se movió desde la app, vuelve sola a la posición base tras 30 s sin tocarla. */
    var autoHome: Boolean
        get() = settings.getBoolean("autoHome", true)
        set(value) = settings.putBoolean("autoHome", value)

    /** Modo completo (mover la cámara, activar cosas, ajustes); sin él, solo se ve la imagen. */
    var fullMode: Boolean
        get() = settings.getBoolean("fullMode", false)
        set(value) = settings.putBoolean("fullMode", value)

    var quality: Quality
        get() = Quality.entries.firstOrNull { it.name == settings.getString("quality", "") } ?: Quality.SD
        set(value) = settings.putString("quality", value.name)

    var alerts: Boolean
        get() = settings.getBoolean("alerts", false)
        set(value) = settings.putBoolean("alerts", value)

    var server: String
        get() = settings.getString("server", "")
        set(value) = settings.putString("server", value)

    /** Equipos de casa que vigilan la cámara y mandan los avisos: IPs separadas por comas (el principal primero). */
    var alertServers: String
        get() = settings.getString("alertServers", "")
        set(value) = settings.putString("alertServers", value)

    /** Direcciones base de los servidores de avisos, con el puerto 8771 si no se indica otro. */
    /** Servidores de avisos encontrados solos en la red de casa (se rellena al buscarlos). */
    var foundServers: String
        get() = settings.getString("foundServers", "")
        set(value) = settings.putString("foundServers", value)

    /** Segundos de giro hasta la esquina (izquierda, arriba); los fija el servidor. */
    var cornerPan: Int
        get() = settings.getInt("cornerPan", 13)
        set(value) = settings.putInt("cornerPan", value)
    var cornerTilt: Int
        get() = settings.getInt("cornerTilt", 5)
        set(value) = settings.putInt("cornerTilt", value)

    /** Minutos de vídeo seguidos permitidos fuera de casa (0 = sin límite); lo fija el servidor. */
    /** Identificador de esta app de escritorio ante los servidores (se crea una vez). */
    var desktopToken: String
        get() = settings.getString("desktopToken", "")
        set(value) = settings.putString("desktopToken", value)
    var loadingDelay: Int
        get() = settings.getInt("loadingDelay", 5)
        set(value) = settings.putInt("loadingDelay", value)
    var remoteMinutes: Int
        get() = settings.getInt("remoteMinutes", 5)
        set(value) = settings.putInt("remoteMinutes", value)

    /** Datos móviles gastados por el túnel, en bytes, desde la última puesta a cero. */
    var remoteBytes: Long
        get() = settings.getLong("remoteBytes", 0L)
        set(value) = settings.putLong("remoteBytes", value)

    /** Acceso remoto (túnel WireGuard solo de la app): clave privada de este móvil y lo que contestó el servidor. */
    var wgPrivate: String
        get() = settings.getString("wgPrivate", "")
        set(value) = settings.putString("wgPrivate", value)
    var wgConfig: String
        get() = settings.getString("wgConfig", "")
        set(value) = settings.putString("wgConfig", value)

    fun alertServerUrls(): List<String> = alertServers.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }
        .map { "http://" + if (':' in it) it else "$it:8771" }
}

sealed interface VideoState {
    data object Connecting : VideoState
    data object Playing : VideoState
    data class Failed(val message: String) : VideoState
}

@Composable
expect fun VideoPlayer(
    config: CameraConfig,
    quality: Quality,
    muted: Boolean,
    modifier: Modifier,
    onState: (VideoState) -> Unit,
    onAspect: (Float) -> Unit,
)
