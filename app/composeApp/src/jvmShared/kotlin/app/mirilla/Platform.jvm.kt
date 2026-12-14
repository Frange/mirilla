package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private const val ITERATIONS = 200_000
private const val DEFAULT_PORT = 8770

actual fun currentDateTime(): String = SimpleDateFormat("dd/MM/yyyy HH:mm:ss").format(Date())

private fun cipher(mode: Int, passphrase: String, salt: ByteArray, iv: ByteArray): Cipher {
    val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, 256)
    val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
}

private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

private fun ByteArray.base64() = Base64.getEncoder().encodeToString(this)

private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

private fun JsonObject.bytes(name: String) = Base64.getDecoder().decode(text(name))

actual suspend fun sealConfig(config: CameraConfig, passphrase: String): ByteArray = withContext(Dispatchers.Default) {
    val plain = buildJsonObject {
        put("host", config.host); put("port", config.port); put("user", config.user)
        put("password", config.password); put("deviceId", config.deviceId); put("localKey", config.localKey)
        put("appClock", ConfigStore.appClock) // la fecha de la cámara se apaga para todos los dispositivos
    }.toString().encodeToByteArray()
    val salt = random(16)
    val iv = random(12)
    buildJsonObject {
        put("app", "mirilla"); put("v", 1); put("salt", salt.base64()); put("iv", iv.base64())
        put("data", cipher(Cipher.ENCRYPT_MODE, passphrase, salt, iv).doFinal(plain).base64())
    }.toString().encodeToByteArray()
}

actual suspend fun openConfig(data: ByteArray, passphrase: String): CameraConfig = withContext(Dispatchers.Default) {
    try {
        val box = Json.parseToJsonElement(data.decodeToString()).jsonObject
        require(box.text("app") == "mirilla")
        val plain = cipher(Cipher.DECRYPT_MODE, passphrase, box.bytes("salt"), box.bytes("iv")).doFinal(box.bytes("data"))
        val c = Json.parseToJsonElement(plain.decodeToString()).jsonObject
        val config = CameraConfig(
            c.text("host"), c.getValue("port").jsonPrimitive.int, c.text("user"),
            c.text("password"), c.text("deviceId"), c.text("localKey"),
        )
        // las copias anteriores no lo llevan
        c["appClock"]?.let { ConfigStore.appClock = it.jsonPrimitive.boolean }
        config
    } catch (e: AEADBadTagException) {
        throw IOException("La frase de cifrado no es correcta")
    } catch (e: Exception) {
        throw IOException("El fichero no es una copia de claves de Mirilla")
    }
}

private fun connect(server: String): HttpURLConnection {
    val address = server.removePrefix("http://").trimEnd('/')
    val withPort = if (':' in address) address else "$address:$DEFAULT_PORT"
    return (URL("http://$withPort/mirilla").openConnection() as HttpURLConnection).apply {
        connectTimeout = 4000
        readTimeout = 4000
    }
}

actual suspend fun uploadToServer(server: String, data: ByteArray) {
    withContext(Dispatchers.IO) {
        val connection = connect(server)
        connection.requestMethod = "PUT"
        connection.doOutput = true
        connection.outputStream.use { it.write(data) }
        if (connection.responseCode !in 200..299) throw IOException("El servidor responde ${connection.responseCode}")
    }
}

actual suspend fun downloadFromServer(server: String): ByteArray = withContext(Dispatchers.IO) {
    val connection = connect(server)
    when (connection.responseCode) {
        200 -> connection.inputStream.use { it.readBytes() }
        404 -> throw IOException("En el servidor todavía no hay claves guardadas")
        else -> throw IOException("El servidor responde ${connection.responseCode}")
    }
}
