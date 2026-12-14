package app.mirilla

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/** El vídeo, con reconexión automática, reloj y movimiento al arrastrar. */
@Composable
fun VideoArea(
    config: CameraConfig,
    quality: Quality,
    reconnect: Int,
    muted: Boolean,
    showClock: Boolean,
    controller: CameraController?,
    modifier: Modifier,
) {
    var state by remember { mutableStateOf<VideoState>(VideoState.Connecting) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var retry by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(true) }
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
    LaunchedEffect(state, retry) {
        if (state is VideoState.Failed) {
            delay(5000)
            state = VideoState.Connecting
            retry++
        }
    }

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(aspect)) {
            if (visible) {
                key(config, quality, reconnect, retry) {
                    VideoPlayer(
                        config, quality, muted, Modifier.fillMaxSize(),
                        onState = { state = it }, onAspect = { aspect = it },
                    )
                }
            }
            if (showClock && visible) Clock(Modifier.align(Alignment.BottomEnd))
        }
        val message = when {
            privacy -> "Modo privacidad activado"
            !visible -> "Volviendo del modo privacidad…"
            else -> when (val s = state) {
                VideoState.Playing -> null
                VideoState.Connecting -> "Conectando con ${config.host}…"
                is VideoState.Failed -> "No se pudo abrir el vídeo: ${s.message}\nSe reintenta en unos segundos."
            }
        }
        if (message != null) Text(message, color = Color.White, modifier = Modifier.padding(24.dp))
        if (controller != null && !privacy) DragToMove(controller, Modifier.matchParentSize())
    }
}

@Composable
private fun Clock(modifier: Modifier) {
    var now by remember { mutableStateOf(currentDateTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = currentDateTime()
            delay(500)
        }
    }
    Text(
        now, color = Color.White,
        modifier = modifier.padding(8.dp).background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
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
