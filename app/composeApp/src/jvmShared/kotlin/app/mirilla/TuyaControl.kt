package app.mirilla

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

actual fun createCameraControl(host: String, deviceId: String, localKey: String): CameraControl =
    TuyaControl(host, deviceId, localKey)

private const val IDLE_CLOSE_MS = 5_000L
private const val SESSION_START = 3
private const val SESSION_RESPONSE = 4
private const val SESSION_FINISH = 5
private const val CONTROL = 7
private const val STATUS = 8
private const val HEART_BEAT = 9
private const val DP_QUERY = 10
private const val CONTROL_NEW = 13
private const val DP_QUERY_NEW = 16

private class Message(val command: Int, val payload: ByteArray)

/**
 * Protocolo local de Tuya (puerto 6668), versiones 3.3, 3.4 y 3.5.
 * Abre una conexión por operación y recuerda la versión que ha funcionado.
 */
class TuyaControl(
    private val host: String,
    private val deviceId: String,
    localKey: String,
    private val port: Int = 6668,
) : CameraControl {
    private val key = localKey.encodeToByteArray()
    private val mutex = Mutex()
    private var version: String? = null

    override suspend fun read(): Map<Int, Any> = perform { session ->
        val dps = session.query()
        if (dps.isEmpty()) throw IOException("la cámara no ha devuelto ningún valor")
        dps
    }

    override suspend fun write(dp: Int, value: Any) {
        perform { it.set(dp, value) }
    }

    /**
     * Deja una conexión abierta y entrega los avisos que la cámara envía por su cuenta.
     * Solo vuelve con una excepción (conexión perdida o corrutina cancelada).
     */
    suspend fun listen(onConnected: () -> Unit, onPush: (Map<Int, Any>) -> Unit): Unit = withContext(Dispatchers.IO) {
        read() // averigua la versión del protocolo
        mutex.withLock { open?.close(); open = null } // la escucha usa su propia conexión
        Session(version!!).use { session ->
            session.query()
            onConnected()
            var lastReceived = System.currentTimeMillis()
            var lastBeat = lastReceived
            while (true) {
                ensureActive()
                if (session.hasData()) {
                    session.nextPush()?.let(onPush)
                    lastReceived = System.currentTimeMillis()
                } else {
                    delay(250)
                }
                val now = System.currentTimeMillis()
                if (now - lastBeat > 9_000) {
                    session.heartbeat()
                    lastBeat = now
                }
                if (now - lastReceived > 30_000) throw IOException("la cámara ha dejado de contestar")
            }
        }
    }

    // Una sola conexión reutilizada: negociar una nueva en cada orden hace lentísimo el movimiento.
    // Se cierra sola poco después de la última orden, porque la cámara admite pocas conexiones.
    private var open: Session? = null
    private var closer: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun <T> withOpen(protocol: String, action: (Session) -> T): T {
        open?.let { session ->
            try {
                return action(session)
            } catch (e: Exception) {
                // La conexión pudo caducar: se vuelve a intentar una vez con otra nueva
                session.close()
                open = null
            }
        }
        val session = Session(protocol)
        try {
            val result = action(session)
            open = session
            return result
        } catch (e: Exception) {
            session.close()
            throw e
        }
    }

    private fun scheduleClose() {
        closer?.cancel()
        closer = scope.launch {
            delay(IDLE_CLOSE_MS)
            mutex.withLock { open?.close(); open = null }
        }
    }

    private suspend fun <T> perform(action: (Session) -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            val known = version
            if (known != null) return@withContext try { withOpen(known, action) } finally { scheduleClose() }
            // Primera vez: averiguar la versión leyendo el estado, que no cambia nada
            var last: Exception? = null
            for (candidate in listOf("3.5", "3.4", "3.3")) {
                try {
                    Session(candidate).use { if (it.query().isEmpty()) throw IOException("respuesta vacía") }
                    version = candidate
                    return@withContext Session(candidate).use(action)
                } catch (e: Exception) {
                    if (e is java.net.ConnectException || e is java.net.NoRouteToHostException) throw e
                    last = e
                }
            }
            throw IOException("la cámara no responde; revisa la local key (${last?.message})")
        }
    }

    private inner class Session(private val protocol: String) : AutoCloseable {
        private val socket = Socket()
        private var sequence = 1
        private var sessionKey = key
        private val input: DataInputStream

        init {
            try {
                socket.connect(InetSocketAddress(host, port), 3000)
                socket.soTimeout = 2500
                input = DataInputStream(socket.getInputStream())
                if (protocol != "3.3") negotiate()
            } catch (e: Exception) {
                socket.close()
                throw e
            }
        }

        override fun close() = socket.close()

        fun hasData() = input.available() > 0

        /** Los valores de un aviso de estado, o null si el mensaje es de otro tipo. */
        fun nextPush(): Map<Int, Any>? {
            val message = receive()
            return if (message.command == STATUS) dps(message.payload) else null
        }

        fun heartbeat() {
            val body = if (protocol == "3.3") {
                buildJsonObject { put("gwId", deviceId); put("devId", deviceId) }.toString()
            } else "{}"
            send(HEART_BEAT, body.encodeToByteArray())
        }

        private fun negotiate() {
            val local = ByteArray(16).also { SecureRandom().nextBytes(it) }
            send(SESSION_START, local)
            val answer = receive()
            if (answer.command != SESSION_RESPONSE || answer.payload.size < 48) throw IOException("negociación rechazada")
            val remote = answer.payload.copyOfRange(0, 16)
            if (!hmac(key, local).contentEquals(answer.payload.copyOfRange(16, 48))) throw IOException("local key incorrecta")
            send(SESSION_FINISH, hmac(key, remote))
            val mixed = ByteArray(16) { (local[it].toInt() xor remote[it].toInt()).toByte() }
            sessionKey = if (protocol == "3.4") {
                ecb(Cipher.ENCRYPT_MODE, key, mixed, padding = false)
            } else {
                gcm(Cipher.ENCRYPT_MODE, key, local.copyOf(12), mixed, null).copyOf(16)
            }
        }

        fun query(): Map<Int, Any> {
            if (protocol == "3.3") {
                val request = buildJsonObject {
                    put("gwId", deviceId); put("devId", deviceId); put("uid", deviceId); put("t", now())
                }
                send(DP_QUERY, request.toString().encodeToByteArray())
            } else {
                send(DP_QUERY_NEW, "{}".encodeToByteArray())
            }
            // Pueden llegar antes avisos de estado sueltos; se acumulan hasta la respuesta
            val result = mutableMapOf<Int, Any>()
            repeat(6) {
                val message = receive()
                result += dps(message.payload)
                if (message.command == DP_QUERY || message.command == DP_QUERY_NEW) return result
            }
            return result
        }

        fun set(dp: Int, value: Any) {
            val primitive = when (value) {
                is Boolean -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            }
            val changes = JsonObject(mapOf("$dp" to primitive))
            if (protocol == "3.3") {
                val request = buildJsonObject {
                    put("devId", deviceId); put("uid", deviceId); put("t", now()); put("dps", changes)
                }
                send(CONTROL, request.toString().encodeToByteArray())
            } else {
                val request = buildJsonObject {
                    put("protocol", 5); put("t", now().toLong()); putJsonObject("data") { put("dps", changes) }
                }
                send(CONTROL_NEW, request.toString().encodeToByteArray())
            }
            // Basta con la confirmación o el aviso de estado
            val expected = setOf(CONTROL, CONTROL_NEW, STATUS)
            repeat(4) { if (receive().command in expected) return }
            throw IOException("la cámara no ha confirmado la orden")
        }

        private fun dps(payload: ByteArray): Map<Int, Any> {
            // En 3.4 y 3.5 los avisos llevan delante la versión y 12 bytes de cabecera
            val clean = if (payload.size > 15 && payload.startsWithVersion()) payload.copyOfRange(15, payload.size) else payload
            val text = clean.decodeToString()
            val start = text.indexOf('{')
            if (start < 0) return emptyMap()
            val root = runCatching { Json.parseToJsonElement(text.substring(start)) as JsonObject }.getOrNull()
                ?: return emptyMap()
            val dps = root["dps"] as? JsonObject ?: (root["data"] as? JsonObject)?.get("dps") as? JsonObject
                ?: return emptyMap()
            return dps.mapNotNull { (name, element) ->
                val number = name.toIntOrNull() ?: return@mapNotNull null
                val primitive = element as? JsonPrimitive ?: return@mapNotNull null
                val value: Any = if (primitive.isString) primitive.content
                else primitive.booleanOrNull ?: primitive.intOrNull ?: primitive.content
                number to value
            }.toMap()
        }

        private fun send(command: Int, data: ByteArray) {
            val needsHeader = command == CONTROL || command == CONTROL_NEW
            val header = if (needsHeader) protocol.encodeToByteArray() + ByteArray(12) else ByteArray(0)
            val frame = when (protocol) {
                "3.3" -> frame55(command, header + ecb(Cipher.ENCRYPT_MODE, key, data), null)
                "3.4" -> frame55(command, ecb(Cipher.ENCRYPT_MODE, sessionKey, header + data), sessionKey)
                else -> frame66(command, header + data)
            }
            sequence++
            socket.getOutputStream().apply { write(frame); flush() }
        }

        private fun frame55(command: Int, body: ByteArray, hmacKey: ByteArray?): ByteArray {
            val checkSize = if (hmacKey == null) 4 else 32
            val start = ByteBuffer.allocate(16 + body.size)
                .putInt(0x000055AA).putInt(sequence).putInt(command).putInt(body.size + checkSize + 4)
                .put(body).array()
            val check = if (hmacKey == null) {
                ByteBuffer.allocate(4).putInt(CRC32().apply { update(start) }.value.toInt()).array()
            } else {
                hmac(hmacKey, start)
            }
            return start + check + byteArrayOf(0, 0, 0xAA.toByte(), 0x55)
        }

        private fun frame66(command: Int, data: ByteArray): ByteArray {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val head = ByteBuffer.allocate(18)
                .putInt(0x00006699).putShort(0).putInt(sequence).putInt(command).putInt(12 + data.size + 16).array()
            val sealed = gcm(Cipher.ENCRYPT_MODE, sessionKey, iv, data, head.copyOfRange(4, 18))
            return head + iv + sealed + byteArrayOf(0, 0, 0x99.toByte(), 0x66)
        }

        private fun receive(): Message = if (protocol == "3.5") receive66() else receive55()

        private fun read(size: Int) = ByteArray(size).also { input.readFully(it) }

        private fun receive55(): Message {
            val head = read(16)
            val fields = ByteBuffer.wrap(head)
            if (fields.int != 0x000055AA) throw IOException("respuesta no reconocida")
            fields.int
            val command = fields.int
            val length = fields.int
            val checkSize = if (protocol == "3.3") 4 else 32
            if (length < checkSize + 4 || length > 65536) throw IOException("respuesta no válida")
            var body = read(length).let { it.copyOfRange(0, length - checkSize - 4) }
            // Las respuestas llevan delante un código de retorno de 4 bytes (0x000000xx)
            if (body.size >= 4 && body[0] == 0.toByte() && body[1] == 0.toByte() && body[2] == 0.toByte()) {
                body = body.copyOfRange(4, body.size)
            }
            if (protocol == "3.3" && body.startsWithVersion()) body = body.copyOfRange(15, body.size)
            val plain = if (body.isEmpty() || body.size % 16 != 0) body
            else runCatching { ecb(Cipher.DECRYPT_MODE, sessionKey, body) }.getOrDefault(body)
            return Message(command, plain)
        }

        private fun receive66(): Message {
            val head = read(18)
            val fields = ByteBuffer.wrap(head)
            if (fields.int != 0x00006699) throw IOException("respuesta no reconocida")
            fields.short
            fields.int
            val command = fields.int
            val length = fields.int
            if (length < 28 || length > 65536) throw IOException("respuesta no válida")
            val body = read(length)
            read(4)
            var plain = gcm(Cipher.DECRYPT_MODE, sessionKey, body.copyOf(12), body.copyOfRange(12, length), head.copyOfRange(4, 18))
            if (plain.size >= 4 && plain[0] == 0.toByte() && plain[1] == 0.toByte() && plain[2] == 0.toByte()) {
                plain = plain.copyOfRange(4, plain.size)
            }
            return Message(command, plain)
        }

        private fun ByteArray.startsWithVersion() = size >= 15 && decodeToString(0, 3) == protocol
    }

    private fun now() = (System.currentTimeMillis() / 1000).toString()

    private fun ecb(mode: Int, key: ByteArray, data: ByteArray, padding: Boolean = true): ByteArray =
        Cipher.getInstance(if (padding) "AES/ECB/PKCS5Padding" else "AES/ECB/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"))
            doFinal(data)
        }

    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray, extra: ByteArray?): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            if (extra != null) updateAAD(extra)
            doFinal(data)
        }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }
}
