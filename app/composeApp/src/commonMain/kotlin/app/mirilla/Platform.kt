package app.mirilla

import androidx.compose.runtime.Composable

/** Cifra la configuración con una frase para guardarla o enviarla. */
expect suspend fun sealConfig(config: CameraConfig, passphrase: String): ByteArray

/** Lanza una excepción si la frase no es la correcta o el fichero no es válido. */
expect suspend fun openConfig(data: ByteArray, passphrase: String): CameraConfig

expect suspend fun uploadToServer(server: String, data: ByteArray)

expect suspend fun downloadFromServer(server: String): ByteArray

/** Oculta lo que el sistema pone alrededor. [onExit] se llama si se sale con Atrás o Escape. */
@Composable
expect fun Fullscreen(active: Boolean, onExit: () -> Unit)

/** Avisos de movimiento con la app cerrada: siempre activos; esto solo sirve para el modo depuración. */
class Phone(
    val id: String, val name: String, val enabled: Boolean, val seen: String,
    val alias: String = "", val blocked: Boolean = false, val home: Boolean = false,
    /** Cómo se conectó la última vez ("Wifi de casa", "Túnel · PC"…) y cuándo ("hoy 13:20"). */
    val how: String = "", val last: String = "", val ip: String = "", val now: Boolean = false, val debug: Boolean = false, val kind: String = "",
    /** Segundos desde la última comprobación de presencia en el servidor (-1 si no se sabe). */
    val checked: Int = -1,
    /** Si los móviles con debug reciben un aviso cuando este entra o sale de casa. */
    val watch: Boolean = true,
)

class Alerts(
    val test: () -> Unit,
    val phones: suspend () -> List<Phone>,
    val setEnabled: suspend (String, Boolean) -> Unit,
    val forget: suspend (String) -> Unit,
    /** Si este móvil recibe los avisos según los servidores; null si no se puede saber (fuera del wifi de casa). */
    val mine: suspend () -> Boolean?,
    /** Activa o desactiva los avisos de este móvil en los servidores; cierto si alguno lo hizo. */
    val setMine: suspend (Boolean) -> Boolean,
    /** Si los servidores suben (fotos, vídeos) a Immich; null si no se sabe. */
    val immich: suspend () -> Pair<Boolean, Boolean>?,
    /** Activa o desactiva la subida de vídeos (cierto) o de fotos (falso) a Immich. */
    val setImmich: suspend (Boolean, Boolean) -> Boolean,
    /** Parámetros compartidos de los servidores (los mismos de «Debug» en admin); null si no se saben. */
    val options: suspend () -> Map<String, String>?,
    val setOptions: suspend (Map<String, String>) -> Boolean,
    /** Dónde está la cámara según el servidor (null si no contesta). */
    val ptz: suspend () -> PtzState? = { null },
    /** Orden de movimiento al servidor: "homecorner", "homepos", "savehome" o "nudge" (con dirección 0/2/4/6 y milisegundos). */
    val ptzDo: suspend (String, String, Int) -> Boolean = { _, _, _ -> false },
    /** Modo prueba: segundos que le quedan (0 = apagado; null si no responde ningún servidor) y activarlo (30 min) o apagarlo. */
    val testLeft: suspend () -> Int? = { null },
    val setTest: suspend (Boolean) -> Boolean = { false },
    /** Pide a los servidores que comprueben ya qué móviles hay en casa. */
    val scan: suspend () -> Unit = {},
    val setWatch: suspend (String, Boolean) -> Unit = { _, _ -> },
    val setAlias: suspend (String, String) -> Unit = { _, _ -> },
    val setBlocked: suspend (String, Boolean) -> Unit = { _, _ -> },
)

/** [right]/[down]: milisegundos desde la esquina, o null si el servidor no sabe dónde está la cámara. */
class PtzState(val busy: Boolean, val right: Int?, val down: Int?)

/** null donde no hay avisos (solo Android los tiene). */
@Composable
expect fun rememberAlerts(onMessage: (String) -> Unit): Alerts?

/** Atrás (gesto o botón en Android; no hace nada en el escritorio). */
@Composable
expect fun BackHandler(enabled: Boolean, onBack: () -> Unit)

/** Pide a los servidores de casa que no avisen durante unos segundos (la cámara se mueve por orden de la app). */
expect fun pauseAlerts(seconds: Int)

/** La conexión de la cámara, pedida a los servidores de casa si se está en su wifi; null si no se encuentran. */
expect suspend fun fetchHomeConfig(): CameraConfig?

/** Pregunta a los servidores de casa si el código de depuración es el bueno: cierto/falso, o null si ninguno contesta. */
expect suspend fun unlockDebug(code: String): Boolean?

/** Direcciones de la red de casa que parecen una cámara (puerto de vídeo abierto). */
expect suspend fun findCameras(): List<String>

class FileActions(val save: (ByteArray) -> Unit, val open: () -> Unit)

/** Diálogos del sistema para guardar y abrir el fichero de claves. */
@Composable
expect fun rememberFileActions(onOpened: (ByteArray) -> Unit, onMessage: (String) -> Unit): FileActions

const val KEY_FILE_NAME = "claves.mirilla"
