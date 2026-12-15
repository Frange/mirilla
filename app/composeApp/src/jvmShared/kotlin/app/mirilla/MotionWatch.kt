package app.mirilla

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

const val MOTION = "Movimiento detectado"
const val NOISE = "Ruido detectado"
const val PERSON = "Persona detectada"

/** Avisos de la cámara por Tuya: movement_detect_pic, alarm_message, initiative_message y decibel_upload. */
private val TUYA_EVENTS = mapOf(115 to MOTION, 185 to MOTION, 212 to MOTION, 141 to NOISE)

/**
 * El dato 127 (event_linkage) guarda el tipo del último evento: la cámara lo manda por la red local
 * cada vez que detecta algo, con "motion" para movimiento y "human" para una persona.
 */
internal fun tuyaEvent(dps: Map<Int, Any>): String? {
    when (dps[127]) {
        "motion" -> return MOTION
        "human" -> return PERSON
    }
    return dps.keys.firstNotNullOfOrNull { TUYA_EVENTS[it] }
}

private val ONVIF_PORTS = listOf(80, 8000, 8080, 8899, 2020, 5000, 6688, 8999)

/**
 * Escucha la cámara hasta que se cancele. No está documentado por dónde avisa cada modelo,
 * así que atiende a la vez al protocolo de Tuya y a los eventos ONVIF.
 *
 * Mientras [pauseTuya] sea true se suelta la conexión Tuya: la cámara admite pocas
 * y la app abierta las necesita para moverla.
 */
suspend fun watchMotion(
    config: CameraConfig,
    pauseTuya: StateFlow<Boolean>,
    onConnection: (Boolean) -> Unit,
    onEvent: (String) -> Unit,
): Unit = coroutineScope {
    var tuyaUp = false
    var onvifUp = false
    fun report() = onConnection(tuyaUp || onvifUp)

    if (config.canControl) launch {
        val camera = TuyaControl(config.host, config.deviceId, config.localKey)
        pauseTuya.collectLatest { paused ->
            if (paused) return@collectLatest
            while (true) {
                try {
                    camera.listen(
                        onConnected = { tuyaUp = true; report() },
                        onPush = { dps -> tuyaEvent(dps)?.let(onEvent) },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    tuyaUp = false
                    report()
                }
                delay(10_000)
            }
        }
    }

    if (config.password.isNotEmpty()) launch {
        while (true) {
            try {
                listenOnvif(config, onConnected = { onvifUp = true; report() }, onMotion = { onEvent(MOTION) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onvifUp = false
                report()
            }
            delay(30_000)
        }
    }
}

private fun soap(url: String, body: String, user: String, password: String): String {
    val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
    val digest = MessageDigest.getInstance("SHA-1")
        .digest(nonce + created.encodeToByteArray() + password.encodeToByteArray())
    val base64 = Base64.getEncoder()
    val oasis = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-"
    val safeUser = user.replace("&", "&amp;").replace("<", "&lt;")
    val envelope = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Header>
<wsse:Security xmlns:wsse="${oasis}wssecurity-secext-1.0.xsd" xmlns:wsu="${oasis}wssecurity-utility-1.0.xsd">
<wsse:UsernameToken><wsse:Username>$safeUser</wsse:Username>
<wsse:Password Type="${oasis}username-token-profile-1.0#PasswordDigest">${base64.encodeToString(digest)}</wsse:Password>
<wsse:Nonce>${base64.encodeToString(nonce)}</wsse:Nonce><wsu:Created>$created</wsu:Created>
</wsse:UsernameToken></wsse:Security></s:Header><s:Body>$body</s:Body></s:Envelope>"""
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 3000
    connection.readTimeout = 15000
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
    connection.outputStream.use { it.write(envelope.encodeToByteArray()) }
    if (connection.responseCode != 200) throw IOException("ONVIF responde ${connection.responseCode}")
    return connection.inputStream.use { it.readBytes().decodeToString() }
}

private val MESSAGE = Regex("<(?:[\\w-]+:)?NotificationMessage[ >].*?</(?:[\\w-]+:)?NotificationMessage>", RegexOption.DOT_MATCHES_ALL)
private val ACTIVE = Regex("Name=\"(?:IsMotion|State|IsPeople)\"\\s+Value=\"(?:true|1)\"")

/** True si la respuesta de PullMessages trae un aviso de movimiento que empieza. */
internal fun hasMotion(response: String) = MESSAGE.findAll(response).any {
    it.value.contains("Motion", ignoreCase = true) && ACTIVE.containsMatchIn(it.value)
}

private suspend fun listenOnvif(config: CameraConfig, onConnected: () -> Unit, onMotion: () -> Unit) =
    withContext(Dispatchers.IO) {
        fun ask(url: String, body: String) = soap(url, body, config.user, config.password)

        val capabilities = ONVIF_PORTS.firstNotNullOfOrNull { port ->
            runCatching {
                ask(
                    "http://${config.host}:$port/onvif/device_service",
                    """<GetCapabilities xmlns="http://www.onvif.org/ver10/device/wsdl"><Category>All</Category></GetCapabilities>""",
                )
            }.getOrNull()
        } ?: throw IOException("sin servicio ONVIF")
        val events = Regex("Events>.*?XAddr>(http[^<]+)<", RegexOption.DOT_MATCHES_ALL).find(capabilities)
            ?.groupValues?.get(1)?.trim() ?: throw IOException("sin eventos ONVIF")

        // La suscripción caduca: se renueva abriendo otra antes de que ocurra
        while (true) {
            val answer = ask(
                events,
                """<CreatePullPointSubscription xmlns="http://www.onvif.org/ver10/events/wsdl"><InitialTerminationTime>PT5M</InitialTerminationTime></CreatePullPointSubscription>""",
            )
            val address = Regex("Address>(http[^<]+)<").find(answer)?.groupValues?.get(1)?.trim()
                ?: throw IOException("no admite suscripción")
            onConnected()
            val renewAt = System.currentTimeMillis() + 4 * 60_000
            while (System.currentTimeMillis() < renewAt) {
                ensureActive()
                val started = System.currentTimeMillis()
                val messages = ask(
                    address,
                    """<PullMessages xmlns="http://www.onvif.org/ver10/events/wsdl"><Timeout>PT5S</Timeout><MessageLimit>10</MessageLimit></PullMessages>""",
                )
                if (hasMotion(messages)) onMotion()
                // hay cámaras que contestan sin esperar: no se les pregunta sin parar
                if (System.currentTimeMillis() - started < 1000) delay(1000)
            }
        }
    }
