package app.mirilla

import android.content.Context
import android.net.VpnService
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.InetNetwork
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.Key
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Acceso desde fuera de casa: un túnel WireGuard solo para esta app (el resto del móvil no pasa por él).
 * Cada servidor de casa ofrece el suyo (así, si uno se apaga, vale el otro): la app guarda todos y usa el primero que llegue a los servidores.
 * Se crea solo estando en el wifi de casa y se levanta cuando se está fuera.
 */
internal object RemoteTunnel {
    private var backend: GoBackend? = null
    private val tunnel = object : Tunnel {
        override fun getName() = "mirilla"
        override fun onStateChange(newState: Tunnel.State) {}
    }
    @Volatile private var up = false
        set(value) { field = value; remoteActive = value; if (!value) lastTotal = 0L }
    private var lastTotal = 0L
    private var hiddenSince = 0L

    /** Baja el túnel ya (al cerrar la app). */
    fun stop() {
        if (!up) return
        runCatching { backend?.setState(tunnel, Tunnel.State.DOWN, null) }
        up = false
    }

    /** Suma a ConfigStore.remoteBytes lo que ha pasado por el túnel (lo que de verdad gasta el móvil). */
    fun meter() {
        if (!up) return
        runCatching {
            val stats = backend?.getStatistics(tunnel) ?: return
            val total = stats.totalRx() + stats.totalTx()
            val delta = if (total >= lastTotal) total - lastTotal else total
            lastTotal = total
            if (delta > 0) ConfigStore.remoteBytes = ConfigStore.remoteBytes + delta
        }
    }
    private var current = 0          // cuál de los túneles guardados se está usando
    private var misses = 0           // veces seguidas que los servidores no han contestado con el túnel levantado
    private var lastProvision = 0L

    /** Cierto si el móvil está en la red de casa (misma red que los servidores), sin contar el propio túnel. */
    private fun atHome(): Boolean {
        val prefixes = ConfigStore.foundServers.split(',').filter { it.isNotBlank() }
            .map { it.substringAfter("//").substringBefore(":").substringBeforeLast('.') + "." }
        if (prefixes.isEmpty()) return false
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("wg") }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
                .any { address -> prefixes.any { address.hostAddress?.startsWith(it) == true } }
        }.getOrDefault(false)
    }

    private fun stored(): List<JSONObject> = runCatching {
        val text = ConfigStore.wgConfig.trim()
        if (text.startsWith("[")) JSONArray(text).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        else if (text.isNotEmpty()) listOf(JSONObject(text)) else emptyList()
    }.getOrDefault(emptyList())

    /** Pide a los servidores de casa su acceso remoto (solo se puede estando en casa), una vez por hora como mucho. */
    suspend fun provision() = withContext(Dispatchers.IO) {
        if (!atHome()) return@withContext
        val have = stored()
        if (have.isNotEmpty() && System.currentTimeMillis() - lastProvision < 3_600_000) return@withContext
        lastProvision = System.currentTimeMillis()
        val publicKey = if (ConfigStore.wgPrivate.isBlank()) {
            KeyPair().also { ConfigStore.wgPrivate = it.privateKey.toBase64() }.publicKey.toBase64()
        } else KeyPair(Key.fromBase64(ConfigStore.wgPrivate)).publicKey.toBase64()
        val answers = AlertServers.requestTunnels(publicKey).mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
        if (answers.isEmpty()) return@withContext
        // Uno por servidor (se distinguen por su dirección); lo nuevo sustituye a lo viejo
        val merged = (have.filter { old -> answers.none { it.getString("endpoint") == old.getString("endpoint") } } + answers)
        ConfigStore.wgConfig = JSONArray(merged).toString()
    }

    private fun configOf(context: Context, data: JSONObject): Config {
        val allowed = data.getJSONArray("allowed").let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } }
        return Config.Builder()
            .setInterface(
                Interface.Builder()
                    .addAddress(InetNetwork.parse(data.getString("address")))
                    .parsePrivateKey(ConfigStore.wgPrivate)
                    .includeApplication(context.packageName) // solo esta app usa el túnel
                    .build(),
            )
            .addPeer(
                Peer.Builder()
                    .parsePublicKey(data.getString("server_key"))
                    .parseEndpoint(data.getString("endpoint"))
                    .parseAllowedIPs(allowed)
                    .setPersistentKeepalive(25)
                    .build(),
            )
            .build()
    }

    /**
     * Levanta el túnel si se está fuera de casa y lo baja al volver. Si el túnel en uso deja de llegar a los servidores
     * (p. ej. se apagó el PC), prueba con el siguiente. [askPermission] pide el permiso de VPN de Android (una vez).
     */
    suspend fun update(context: Context, askPermission: suspend () -> Boolean) = withContext(Dispatchers.IO) {
        // Con la app fuera de pantalla más de 30 s el túnel se baja y no se vuelve a subir hasta abrirla
        if (!appVisible.value) {
            if (hiddenSince == 0L) hiddenSince = System.currentTimeMillis()
            if (System.currentTimeMillis() - hiddenSince > 30_000) stop()
            return@withContext
        }
        hiddenSince = 0L
        val tunnels = stored()
        if (tunnels.isEmpty() || ConfigStore.wgPrivate.isBlank()) return@withContext
        val home = atHome()
        runCatching {
            val goBackend = backend ?: GoBackend(context).also { backend = it }
            if (home) {
                if (up) {
                    goBackend.setState(tunnel, Tunnel.State.DOWN, null)
                    up = false
                }
                misses = 0
                return@runCatching
            }
            if (up) {
                // ¿Sigue llegando a los servidores? Si falla dos veces seguidas, se pasa al siguiente túnel
                if (AlertServers.anyAlive()) { misses = 0; return@runCatching }
                if (++misses < 2) return@runCatching
                goBackend.setState(tunnel, Tunnel.State.DOWN, null)
                up = false
                misses = 0
                current = (current + 1) % tunnels.size
            }
            if (VpnService.prepare(context) != null && !askPermission()) return@runCatching
            // Prueba los túneles guardados empezando por el último que valió, hasta que uno llegue a los servidores
            for (step in tunnels.indices) {
                val index = (current + step) % tunnels.size
                goBackend.setState(tunnel, Tunnel.State.UP, configOf(context, tunnels[index]))
                up = true
                delay(5_000)
                if (AlertServers.anyAlive()) {
                    current = index
                    return@runCatching
                }
                goBackend.setState(tunnel, Tunnel.State.DOWN, null)
                up = false
            }
        }
    }
}
