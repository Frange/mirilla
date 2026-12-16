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

/** Tiempo de giro hasta los topes: a la izquierda y luego arriba (el recorrido completo de la cámara). */
// Segundos que se gira a la izquierda y hacia arriba para llegar a la esquina: los fija el servidor (admin / modo debug)
private val PAN_SWEEP_S: Int get() = ConfigStore.cornerPan
private val TILT_SWEEP_S: Int get() = ConfigStore.cornerTilt

/** La cámara se mueve algo más que el tiempo que se mantiene la orden (retraso al arrancar y parar). */
private const val BIAS_MS = 150L

/** Tiempo de orden para recorrer [millis] de giro con un solo movimiento. */
private fun hold(millis: Long) = if (millis == 0L) 0L else maxOf(0L, kotlin.math.abs(millis) - BIAS_MS)

/** Estado de la cámara compartido por el panel y por el vídeo (arrastrar para mover). */
class CameraController(private val control: CameraControl, private val scope: CoroutineScope) {
    var values by mutableStateOf(emptyMap<Int, Any>())
        private set
    /** null mientras se intenta por primera vez; false si no responde. */
    var connected by mutableStateOf<Boolean?>(null)
        private set

    private var moving: String? = null
    private var lastStop = TimeSource.Monotonic.markNow() - kotlin.time.Duration.parse("1h")
    private var failures = 0

    /** Si la cámara contesta, aunque haya habido un corte suelto. */
    val unstable get() = failures > 0

    val privacy get() = values[Dp.PRIVACY] == true

    /** Lee el estado; de su resultado depende que se muestren los botones. */
    suspend fun sync() {
        // Con la cámara moviéndose (o recién parada) se contesta a medias: se espera para no esconder botones
        if (moving != null || homeBusy || lastStop.elapsedNow().inWholeSeconds < 4) return
        try {
            // Se completa lo que ya se sabía: si una lectura llega incompleta, los botones no desaparecen
            values = values + control.read()
            if (values[Dp.TRACKING] == true) positionKnown = false  // la cámara se mueve sola: ya no se sabe dónde está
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
    /** Lo que se ha movido desde la esquina, en milisegundos: derecha (+) / izquierda (-) y arriba (+) / abajo (-). */
    var travelX by mutableStateOf(0L)
        private set
    var travelY by mutableStateOf(0L)
        private set

    /** Cierto mientras la cámara va sola a la esquina o a la posición base. */
    var homeBusy by mutableStateOf(false)
        private set

    /** Cierto cuando ya está en la esquina y se espera que el usuario la mueva a su sitio y guarde la base. */
    var settingHome by mutableStateOf(false)
        private set

    private fun accountMove() {
        val direction = moving?.toIntOrNull() ?: return
        val ms = segment?.elapsedNow()?.inWholeMilliseconds ?: return
        val moved = ms + BIAS_MS
        travelX += when (direction) { 1, 2, 3 -> moved; 5, 6, 7 -> -moved; else -> 0 }
        travelY += when (direction) { 7, 0, 1 -> moved; 3, 4, 5 -> -moved; else -> 0 }
    }

    /** Empieza a mover en una dirección ("0" arriba, y de 45 en 45 grados en sentido horario). */
    fun move(direction: String) {
        if (!homeBusy) start(direction)
    }

    fun stop() {
        if (!homeBusy) halt()
    }

    private var returnJob: kotlinx.coroutines.Job? = null
    private var movedFromHome = false

    private var lastPause = TimeSource.Monotonic.markNow() - kotlin.time.Duration.parse("1h")

    /** Mientras la app mueve la cámara, los servidores no deben tomar su propio movimiento por una alarma. */
    private fun pauseServers(seconds: Int, always: Boolean = false) {
        if (always || lastPause.elapsedNow().inWholeSeconds >= 5) {
            lastPause = TimeSource.Monotonic.markNow()
            pauseAlerts(seconds)
        }
    }

    private fun start(direction: String) {
        returnJob?.cancel()
        if (direction == moving) return
        pauseServers(15)
        accountMove()
        moving = direction
        segment = TimeSource.Monotonic.markNow()
        write(Dp.PTZ_MOVE, direction)
    }

    private fun halt() {
        if (moving == null) return
        accountMove()
        moving = null
        lastStop = TimeSource.Monotonic.markNow()
        write(Dp.PTZ_STOP, true)
        pauseServers(20, always = true)
        if (!homeBusy && !settingHome) {
            movedFromHome = true
            scheduleReturn()
        }
    }

    /** Si la cámara se ha movido desde la app y pasan 30 s sin tocarla, vuelve a la posición base. */
    private fun scheduleReturn() {
        returnJob?.cancel()
        if (!ConfigStore.autoHome || ConfigStore.home == null) return
        returnJob = scope.launch {
            delay(30_000)
            if (moving == null && !homeBusy && !settingHome && movedFromHome) goHome { }
        }
    }

    private suspend fun run(direction: String, millis: Long) {
        if (millis <= 0) return
        start(direction)
        delay(millis)
        halt()
        delay(300)
    }

    /** Texto del aviso que se enseña mientras se fija o se va a la posición base; vacío si no hay nada en marcha. */
    var homeStatus by mutableStateOf("")
        private set

    private suspend fun toCorner(prefix: String) {
        halt()
        // Si se sabe dónde está, solo se gira lo necesario (más un margen); si no, el recorrido completo
        val panSeconds = if (positionKnown) minOf(PAN_SWEEP_S, (maxOf(0L, travelX) / 1000).toInt() + 3) else PAN_SWEEP_S
        val tiltSeconds = if (positionKnown) minOf(TILT_SWEEP_S, (maxOf(0L, -travelY) / 1000).toInt() + 2) else TILT_SWEEP_S
        // Solo direcciones simples (las de las flechas): primero a la izquierda y luego arriba
        for ((direction, seconds, where) in listOf(Triple("6", panSeconds, "a la izquierda"), Triple("0", tiltSeconds, "arriba"))) {
            start(direction)
            for (left in seconds downTo 1) {
                homeStatus = "$prefix\nLa cámara va hasta el tope $where: faltan $left s"
                delay(1000)
            }
            halt()
            delay(300)
        }
        travelX = 0
        travelY = 0
        positionKnown = true
    }

    /** Si se sabe dónde está la cámara, va directa; si no (o de vez en cuando, por la deriva), pasa antes por la esquina. */
    private var positionKnown = false
    private var directReturns = 0

    /** Va a la posición base. */
    fun goHome(message: (String) -> Unit) {
        val home = ConfigStore.home
        if (home == null) {
            message("Aún no hay posición base: pulsa «Fijar base» (en Depuración)")
            return
        }
        if (homeBusy || settingHome) return
        val direct = positionKnown && directReturns < 3 && values[Dp.TRACKING] != true
        if (direct && kotlin.math.abs(home.first - travelX) < 400 && kotlin.math.abs(home.second - travelY) < 400) {
            message("Ya está en la posición base")
            movedFromHome = false
            return
        }
        homeBusy = true
        val travel = if (direct) kotlin.math.abs(home.first - travelX) + kotlin.math.abs(home.second - travelY)
        else kotlin.math.abs(home.first) + kotlin.math.abs(home.second)
        pauseServers((if (direct) TILT_SWEEP_S else PAN_SWEEP_S + TILT_SWEEP_S) + 20 + (travel / 1000).toInt(), always = true)
        scope.launch {
            try {
                if (direct) {
                    directReturns++
                    homeStatus = "Yendo a la posición base…"
                } else {
                    toCorner("Yendo a la posición base")
                    directReturns = 0
                    homeStatus = "Yendo a la posición base…"
                }
                val dx = home.first - travelX
                run(if (dx >= 0) "2" else "6", hold(dx))
                if (direct) {
                    // Subir y bajar no van a la misma velocidad: en vertical se parte siempre del tope de arriba, que es exacto
                    val seconds = minOf(TILT_SWEEP_S, (maxOf(0L, -travelY) / 1000).toInt() + 2)
                    start("0")
                    for (left in seconds downTo 1) {
                        homeStatus = "Yendo a la posición base…\nSubiendo al tope: faltan $left s"
                        delay(1000)
                    }
                    halt()
                    delay(300)
                    travelY = 0
                    homeStatus = "Yendo a la posición base…"
                }
                val dy = home.second - travelY
                run(if (dy >= 0) "0" else "4", hold(dy))
                message("En la posición base")
                movedFromHome = false
            } finally {
                homeStatus = ""
                homeBusy = false
            }
        }
    }

    /** Paso 1 de fijar la base: la cámara va a la esquina. Después el usuario la mueve y pulsa guardar. */
    fun fixHome() {
        if (homeBusy || settingHome) return
        homeBusy = true
        pauseServers(PAN_SWEEP_S + TILT_SWEEP_S + 25 + ((ConfigStore.home?.let { kotlin.math.abs(it.first) + kotlin.math.abs(it.second) } ?: 0L) / 1000).toInt(), always = true)
        scope.launch {
            try {
                toCorner("Fijar la posición base")
                val previous = ConfigStore.home
                if (previous != null) {
                    homeStatus = "Acercando la cámara a tu posición anterior…"
                    run(if (previous.first >= 0) "2" else "6", hold(previous.first))
                    run(if (previous.second >= 0) "0" else "4", hold(previous.second))
                }
                settingHome = true
                homeStatus = if (previous != null) "Ya está cerca de tu posición anterior.\nAjústala con las flechas y pulsa «Guardar base»."
                else "Ya está en la esquina.\nMueve la cámara con las flechas hasta donde quieras la posición base y pulsa «Guardar base»."
            } catch (e: Exception) {
                homeStatus = ""
                throw e
            } finally {
                homeBusy = false
            }
        }
    }

    /** Paso 2: guarda lo que se ha movido desde la esquina como posición base. */
    fun saveHome() {
        if (!settingHome) return
        accountMove()
        if (moving != null) segment = TimeSource.Monotonic.markNow()
        ConfigStore.home = travelX to travelY
        movedFromHome = false
        settingHome = false
        homeStatus = ""
    }

    fun cancelHome() {
        settingHome = false
        homeStatus = ""
    }
}
