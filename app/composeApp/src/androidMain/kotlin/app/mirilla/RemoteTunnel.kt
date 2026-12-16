package app.mirilla

import android.content.Context
import android.net.VpnService
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.InetNetwork
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Acceso desde fuera de casa: un túnel WireGuard solo para esta app (el resto del móvil no pasa por él).
 * El túnel se crea solo la primera vez que la app se abre en el wifi de casa, y se levanta cuando se está fuera.
 */
internal object RemoteTunnel {
    private var backend: GoBackend? = null
    private val tunnel = object : Tunnel {
        override fun getName() = "mirilla"
        override fun onStateChange(newState: Tunnel.State) {}
    }
    @Volatile private var up = false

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

    /** Pide a un servidor de casa el acceso remoto (solo se puede estando en casa) y lo guarda. */
    suspend fun provision(): Boolean = withContext(Dispatchers.IO) {
        if (ConfigStore.wgConfig.isNotBlank()) return@withContext true
        val keys = KeyPair()
        val answer = AlertServers.requestTunnel(keys.publicKey.toBase64()) ?: return@withContext false
        ConfigStore.wgPrivate = keys.privateKey.toBase64()
        ConfigStore.wgConfig = answer
        true
    }

    /** Levanta el túnel si se está fuera de casa y lo baja al volver. [askPermission] pide el permiso de VPN de Android (una vez). */
    suspend fun update(context: Context, askPermission: suspend () -> Boolean) = withContext(Dispatchers.IO) {
        val stored = ConfigStore.wgConfig
        if (stored.isBlank() || ConfigStore.wgPrivate.isBlank()) return@withContext
        val home = atHome()
        runCatching {
            val goBackend = backend ?: GoBackend(context).also { backend = it }
            if (home && up) {
                goBackend.setState(tunnel, Tunnel.State.DOWN, null)
                up = false
            } else if (!home && !up) {
                if (VpnService.prepare(context) != null && !askPermission()) return@runCatching
                val data = JSONObject(stored)
                val allowed = data.getJSONArray("allowed").let { a: JSONArray -> (0 until a.length()).joinToString(", ") { a.getString(it) } }
                val config = Config.Builder()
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
                goBackend.setState(tunnel, Tunnel.State.UP, config)
                up = true
            }
        }
    }
}
