package app.mirilla

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Estado de la cámara compartido por el panel y por el vídeo (arrastrar para mover). */
class CameraController(private val control: CameraControl, private val scope: CoroutineScope) {
    var values by mutableStateOf(emptyMap<Int, Any>())
        private set
    /** null mientras se intenta por primera vez; false si no responde. */
    var connected by mutableStateOf<Boolean?>(null)
        private set

    private var moving: String? = null

    val privacy get() = values[Dp.PRIVACY] == true

    /** Lee el estado; de su resultado depende que se muestren los botones. */
    suspend fun sync() {
        if (moving != null) return
        connected = try {
            values = control.read()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    fun refresh() {
        scope.launch { sync() }
    }

    // Las órdenes se lanzan en orden y el control las atiende de una en una
    fun write(dp: Int, value: Any) {
        scope.launch {
            try {
                control.write(dp, value)
                values = values + (dp to value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Un fallo suelto no esconde los botones: se comprueba si la cámara sigue ahí
                sync()
            }
        }
    }

    /** Enciende algo que la cámara apaga sola al cabo de unos segundos, y deja el botón apagado a la vez. */
    fun pulse(dp: Int, millis: Long) {
        write(dp, true)
        scope.launch {
            delay(millis)
            write(dp, false)
        }
    }

    /** Empieza a mover en una dirección ("0" arriba, y de 45 en 45 grados en sentido horario). */
    fun move(direction: String) {
        if (direction == moving) return
        moving = direction
        write(Dp.PTZ_MOVE, direction)
    }

    fun stop() {
        if (moving == null) return
        moving = null
        write(Dp.PTZ_STOP, true)
    }
}
