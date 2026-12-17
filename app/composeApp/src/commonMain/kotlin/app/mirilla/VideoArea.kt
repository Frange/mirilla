package app.mirilla

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

const val CONNECTION_ERROR = "No se puede conectar con la cámara.\nRevisa los ajustes."

/** El vídeo, con reconexión automática, reloj y movimiento al arrastrar. */
@Composable
fun VideoArea(
    config: CameraConfig,
    quality: Quality,
    reconnect: Int,
    muted: Boolean,
    controller: CameraController?,
    canMove: Boolean,
    onBroken: (Boolean) -> Unit,
    onDoubleTap: () -> Unit,
    modifier: Modifier,
) {
    // Se mantiene durante los reintentos, hasta que el vídeo vuelve a verse
    var broken by remember(config) { mutableStateOf(false) }
    var state by remember { mutableStateOf<VideoState>(VideoState.Connecting) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var retry by remember { mutableIntStateOf(0) }
    var failures by remember { mutableIntStateOf(0) }
    // Pasados 30 s sin ver el vídeo se deja de reintentar y sale un botón
    var gaveUp by remember(config, reconnect) { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    // Fuera de casa el vídeo gasta datos del móvil: pasado el límite se para hasta que se confirme
    var limitHit by remember { mutableStateOf(false) }
    var session by remember { mutableIntStateOf(0) }
    val away = remoteActive
    LaunchedEffect(away, session) {
        limitHit = false
        val minutes = ConfigStore.remoteMinutes
        if (away && minutes > 0) {
            delay(minutes * 60_000L)
            limitHit = true
        }
    }
    var wasPrivate by remember { mutableStateOf(false) }
    val privacy = controller?.privacy == true

    // Al quitar el modo privacidad se da tiempo a que la cámara vuelva y se abre el vídeo de nuevo
    LaunchedEffect(privacy) {
        if (privacy) {
            wasPrivate = true
            visible = false
        } else if (wasPrivate) {
            state = VideoState.Connecting
            delay(3000)
            wasPrivate = false
            visible = true
        }
    }
    val playing = state == VideoState.Playing
    LaunchedEffect(playing, gaveUp, privacy, visible, limitHit) {
        if (!playing && !gaveUp && !privacy && visible && !limitHit) {
            delay(30_000)
            gaveUp = true
            broken = true
            onBroken(true)
        }
    }
    // Si en 8 s no hay imagen (ni error), se vuelve a abrir la conexión sola: así no hace falta cambiar de calidad
    LaunchedEffect(state, retry, visible, limitHit) {
        if (state == VideoState.Connecting && visible && !limitHit && !gaveUp && !privacy) {
            delay(8_000)
            if (state == VideoState.Connecting) state = VideoState.Failed("sin imagen")
        }
    }
    LaunchedEffect(state, retry) {
        if (gaveUp) return@LaunchedEffect
        if (state == VideoState.Playing) {
            failures = 0
            broken = false
            onBroken(false)
        }
        if (state is VideoState.Failed) {
            failures++
            // Un corte suelto se reintenta enseguida y sin avisar; el error solo sale si se repite
            if (!privacy && failures >= 3) {
                broken = true
                onBroken(true)
            }
            delay(if (failures < 3) 1500 else 5000)
            state = VideoState.Connecting
            retry++
        }
    }

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(aspect)) {
            if (visible && !gaveUp && !limitHit) {
                key(config, quality, reconnect, retry) {
                    VideoPlayer(
                        config, quality, muted, Modifier.fillMaxSize(),
                        onState = { state = it }, onAspect = { aspect = it },
                    )
                }
            }
        }
        // «Conectando…» solo sale si pasan unos segundos sin vídeo (se cambia en admin)
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(state, failures, session) {
            slow = false
            if (state != VideoState.Playing) { delay(ConfigStore.loadingDelay * 1000L); slow = true }
        }
        val message = when {
            privacy -> "Modo privacidad activado"
            limitHit -> "Vídeo parado para no gastar datos del móvil.\nHas usado ${formatBytes(ConfigStore.remoteBytes)} fuera de casa."
            !visible -> "Volviendo del modo privacidad…"
            broken -> CONNECTION_ERROR
            state == VideoState.Playing -> null
            !slow -> null
            failures > 0 -> "Reconectando…"
            else -> "Conectando…"
        }
        if (message != null) Text(message, color = Color.White, modifier = Modifier.padding(24.dp), textAlign = TextAlign.Center)
        // Capa por encima del vídeo: recoge el doble toque y, si se puede mover la cámara, el arrastre
        val doubleTap by rememberUpdatedState(onDoubleTap)
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures(onDoubleTap = { doubleTap() }) }) {
            if (canMove && controller != null && controller.connected == true && !privacy && !broken) DragToMove(controller, Modifier.fillMaxSize())
        }
        if (limitHit && !privacy) {
            Button(
                onClick = { state = VideoState.Connecting; session++ },
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
            ) { Text("Seguir viendo ${ConfigStore.remoteMinutes} min más") }
        } else if (gaveUp && !privacy) {
            Button(
                onClick = {
                    gaveUp = false
                    broken = false
                    failures = 0
                    state = VideoState.Connecting
                    retry++
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
            ) { Text("Reintentar") }
        }
    }
}

/** Capa transparente: la cámara se mueve hacia donde se arrastra, hasta que se suelta. */
@Composable
private fun DragToMove(controller: CameraController, modifier: Modifier) {
    Box(
        modifier.pointerInput(controller) {
            val threshold = 24.dp.toPx()
            var total = Offset.Zero
            detectDragGestures(
                onDragStart = { total = Offset.Zero },
                onDragEnd = { controller.stop() },
                onDragCancel = { controller.stop() },
                onDrag = { change, amount ->
                    change.consume()
                    total += amount
                    if (total.getDistance() > threshold) controller.move(direction(total))
                },
            )
        },
    )
}

/** Convierte un arrastre en una de las 8 direcciones de la cámara: 0 arriba, 2 derecha, 4 abajo, 6 izquierda. */
internal fun direction(offset: Offset): String {
    val clockwiseFromUp = atan2(offset.x, -offset.y)
    return ((clockwiseFromUp / (PI / 4)).roundToInt() + 8).mod(8).toString()
}
