package app.mirilla

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * Coloca vídeo, panel y barra según la forma de la pantalla:
 * - apaisada: vídeo con la barra debajo y el panel a la derecha, a toda la altura;
 * - vertical: vídeo arriba, panel en medio y barra abajo;
 * - pantalla completa: solo el vídeo.
 *
 * Los tres se quedan siempre en el mismo sitio de la composición, así que al girar
 * o ampliar no se corta el vídeo.
 */
@Composable
internal fun LiveLayout(
    fullscreen: Boolean,
    video: @Composable () -> Unit,
    panel: @Composable () -> Unit,
    bar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(video, { Box { panel() } }, { Box { bar() } }),
        modifier = modifier.fillMaxSize(),
    ) { (videos, panels, bars), constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        fun exactly(w: Int, h: Int) = Constraints.fixed(w.coerceAtLeast(0), h.coerceAtLeast(0))
        layout(width, height) {
            if (fullscreen) {
                videos.first().measure(exactly(width, height)).place(0, 0)
                return@layout
            }
            val landscape = width > height
            val side = if (landscape) (width * 0.38f).toInt().coerceIn(280.dp.roundToPx(), 380.dp.roundToPx()) else 0
            val barPlaced = bars.first().measure(Constraints(minWidth = width - side, maxWidth = width - side))
            val free = height - barPlaced.height
            if (landscape) {
                videos.first().measure(exactly(width - side, free)).place(0, 0)
                panels.first().measure(exactly(side, height)).place(width - side, 0)
                barPlaced.place(0, free)
            } else {
                // La cámara da 16:9; el vídeo no pasa de la mitad del hueco
                val videoHeight = minOf(width * 9 / 16, free / 2)
                videos.first().measure(exactly(width, videoHeight)).place(0, 0)
                panels.first().measure(exactly(width, free - videoHeight)).place(0, videoHeight)
                barPlaced.place(0, free)
            }
        }
    }
}
