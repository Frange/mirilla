package app.mirilla

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.nio.ByteBuffer

/** Ancho máximo al que se pinta: la cámara da 4 MP y copiar cada fotograma entero es caro. */
private const val MAX_WIDTH = 1280

// Usa el VLC instalado en el equipo (libVLC), que Compose no puede incrustar como ventana:
// se le piden los fotogramas en memoria y se pintan como imagen.
@Composable
actual fun VideoPlayer(
    config: CameraConfig,
    quality: Quality,
    muted: Boolean,
    modifier: Modifier,
    onState: (VideoState) -> Unit,
    onAspect: (Float) -> Unit,
) {
    val currentMuted by rememberUpdatedState(muted)
    val currentOnAspect by rememberUpdatedState(onAspect)
    var active by remember { mutableStateOf<MediaPlayer?>(null) }
    val currentOnState by rememberUpdatedState(onState)
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(Unit) {
        if (!NativeDiscovery().discover()) {
            currentOnState(VideoState.Failed("no encuentro VLC. Instálalo desde videolan.org"))
            return@DisposableEffect onDispose {}
        }
        val factory = MediaPlayerFactory("--quiet")
        val player = factory.mediaPlayers().newEmbeddedMediaPlayer()
        val formatCallback = object : BufferFormatCallback {
            override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                currentOnAspect(sourceWidth.toFloat() / sourceHeight)
                val width = minOf(sourceWidth, MAX_WIDTH)
                return RV32BufferFormat(width, sourceHeight * width / sourceWidth)
            }

            override fun allocatedBuffers(buffers: Array<out ByteBuffer>) = Unit
        }
        val renderCallback = RenderCallback { _, nativeBuffers, format ->
            val buffer = nativeBuffers[0]
            buffer.rewind()
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            // RV32 en little-endian son bytes B, G, R, X
            val info = ImageInfo(format.width, format.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
            frame = org.jetbrains.skia.Image.makeRaster(info, bytes, format.width * 4).toComposeImageBitmap()
        }
        player.videoSurface().set(factory.videoSurfaces().newVideoSurface(formatCallback, renderCallback, true))
        player.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
            override fun playing(mediaPlayer: MediaPlayer) {
                // Fuera del hilo de VLC, que no admite llamadas desde sus propios avisos
                mediaPlayer.submit { mediaPlayer.audio().setVolume(if (currentMuted) 0 else 100) }
                currentOnState(VideoState.Playing)
            }
            override fun finished(mediaPlayer: MediaPlayer) = currentOnState(VideoState.Failed("vídeo cortado"))
            override fun error(mediaPlayer: MediaPlayer) =
                currentOnState(VideoState.Failed("revisa la IP, el usuario y la contraseña"))
        })
        player.media().play(
            config.rtspUrl(quality, withCredentials = false),
            ":rtsp-user=${config.user}",
            ":rtsp-pwd=${config.password}",
            ":rtsp-tcp",
            ":network-caching=500",
        )
        active = player
        onDispose {
            active = null
            player.controls().stop()
            player.release()
            factory.release()
        }
    }

    LaunchedEffect(active, muted) { active?.audio()?.setVolume(if (muted) 0 else 100) }

    frame?.let { Image(it, contentDescription = "Vídeo de la cámara", modifier = modifier, contentScale = ContentScale.Fit) }
}
