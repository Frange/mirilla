package app.mirilla

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Estado de la cámara compartido por el panel y por el vídeo (arrastrar para mover). */
class CameraController(private val control: CameraControl, private val scope: CoroutineScope) {
    var values by mutableStateOf(emptyMap<Int, Any>())
        private set
    var status by mutableStateOf("Leyendo la cámara…")
        private set

    private var moving: String? = null

    val privacy get() = values[Dp.PRIVACY] == true

    fun refresh() = run { values = control.read() }

    fun write(dp: Int, value: Any) = run {
        control.write(dp, value)
        values = values + (dp to value)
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

    // Las órdenes se lanzan en orden y el control las atiende de una en una
    private fun run(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
                status = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Error de control: ${e.message ?: e::class.simpleName}"
            }
        }
    }
}
