package app.mirilla

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

private const val FAILURES_TO_LOSE = 3

/** Tiempo de giro hasta el tope de la esquina de arriba a la izquierda (el recorrido completo de la cámara). */
private const val SWEEP_MS = 30_000L

/** Estado de la cámara compartido por el panel y por el vídeo (arrastrar para mover). */
class CameraController(private val control: CameraControl, private val scope: CoroutineScope) {
    var values by mutableStateOf(emptyMap<Int, Any>())
        private set
    /** null mientras se intenta por primera vez; false si no responde. */
    var connected by mutableStateOf<Boolean?>(null)
        private set

    private var moving: String? = null
    private var failures = 0

    /** Si la cámara contesta, aunque haya habido un corte suelto. */
    val unstable get() = failures > 0

    val privacy get() = values[Dp.PRIVACY] == true

    /** Lee el estado; de su resultado depende que se muestren los botones. */
    suspend fun sync() {
        if (moving != null) return
        try {
            values = control.read()
            failures = 0
            connected = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Un corte suelto no esconde nada: hacen falta varios fallos seguidos para darla por perdida
            failures++
            if (failures >= FAILURES_TO_LOSE) connected = false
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
                if (connected == true) retryWrite(dp, value)
            }
        }
    }

    private suspend fun retryWrite(dp: Int, value: Any) {
        try {
            control.write(dp, value)
            values = values + (dp to value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // la siguiente comprobación periódica dirá si sigue sin contestar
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

    // --- posición base casera: se parte siempre de la esquina de arriba a la izquierda y se gira un tiempo fijo
    private var segment: TimeSource.Monotonic.ValueTimeMark? = null
    private var travelX = 0L
    private var travelY = 0L

    /** Cierto mientras la cámara va sola a la esquina o a la posición base. */
    var homeBusy by mutableStateOf(false)
        private set

    /** Cierto cuando ya está en la esquina y se espera que el usuario la mueva a su sitio y guarde la base. */
    var settingHome by mutableStateOf(false)
        private set

    private fun accountMove() {
        val direction = moving?.toIntOrNull() ?: return
        val ms = segment?.elapsedNow()?.inWholeMilliseconds ?: return
        travelX += when (direction) { 1, 2, 3 -> ms; 5, 6, 7 -> -ms; else -> 0 }
        travelY += when (direction) { 7, 0, 1 -> ms; 3, 4, 5 -> -ms; else -> 0 }
    }

    /** Empieza a mover en una dirección ("0" arriba, y de 45 en 45 grados en sentido horario). */
    fun move(direction: String) {
        if (!homeBusy) start(direction)
    }

    fun stop() {
        if (!homeBusy) halt()
    }

    private fun start(direction: String) {
        if (direction == moving) return
        accountMove()
        moving = direction
        segment = TimeSource.Monotonic.markNow()
        write(Dp.PTZ_MOVE, direction)
    }

    private fun halt() {
        if (moving == null) return
        accountMove()
        moving = null
        write(Dp.PTZ_STOP, true)
    }

    private suspend fun run(direction: String, millis: Long) {
        if (millis <= 0) return
        start(direction)
        delay(millis)
        halt()
        delay(300)
    }

    private suspend fun toCorner() {
        halt()
        run("7", SWEEP_MS)
        travelX = 0
        travelY = 0
    }

    /** Va a la posición base: primero a la esquina y desde ahí, el tiempo guardado. */
    fun goHome(message: (String) -> Unit) {
        val home = ConfigStore.home
        if (home == null) {
            message("Aún no hay posición base: en modo completo usa «Fijar base»")
            return
        }
        if (homeBusy) return
        homeBusy = true
        scope.launch {
            try {
                message("Yendo a la posición base… tarda unos ${SWEEP_MS / 1000 + 10} segundos")
                toCorner()
                run(if (home.first >= 0) "2" else "6", kotlin.math.abs(home.first))
                run(if (home.second >= 0) "0" else "4", kotlin.math.abs(home.second))
                message("En la posición base")
            } finally {
                homeBusy = false
            }
        }
    }

    /** Primer toque: va a la esquina. Segundo toque, con la cámara ya movida a su sitio: guarda la base. */
    fun fixHome(message: (String) -> Unit) {
        if (homeBusy) return
        if (settingHome) {
            accountMove()
            if (moving != null) segment = TimeSource.Monotonic.markNow()
            ConfigStore.home = travelX to travelY
            settingHome = false
            message("Posición base guardada")
            return
        }
        homeBusy = true
        scope.launch {
            try {
                message("Yendo a la esquina… unos ${SWEEP_MS / 1000} segundos. Después mueve la cámara a tu posición base")
                toCorner()
                settingHome = true
                message("Mueve la cámara con las flechas a la posición base y pulsa «Guardar base»")
            } finally {
                homeBusy = false
            }
        }
    }
}
