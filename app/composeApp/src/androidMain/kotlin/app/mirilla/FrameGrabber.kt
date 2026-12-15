package app.mirilla

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

private const val GRAB_WIDTH = 640
private const val GRAB_HEIGHT = 360
private const val SETTLE_FRAMES = 10

/**
 * Abre un momento el vídeo de baja calidad (640x360) y devuelve un fotograma como JPEG.
 * Debe llamarse desde el hilo principal. Devuelve null si no hay vídeo en 15 segundos.
 */
@OptIn(UnstableApi::class)
suspend fun grabFrame(context: Context, config: CameraConfig): ByteArray? = withTimeoutOrNull(15_000) {
    suspendCancellableCoroutine { continuation ->
        val main = Handler(Looper.getMainLooper())
        val reader = ImageReader.newInstance(GRAB_WIDTH, GRAB_HEIGHT, ImageFormat.YUV_420_888, 3)
        val player = ExoPlayer.Builder(context).build()
        var open = true
        fun close() {
            if (!open) return
            open = false
            player.release()
            reader.close()
        }
        // Se cierra siempre en el hilo principal, también si se cancela desde otro
        continuation.invokeOnCancellation { main.post { close() } }

        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        player.setVideoSurface(reader.surface)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                close()
                continuation.resume(null)
            }
        })
        var frames = 0
        reader.setOnImageAvailableListener({ source ->
            val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                // Los primeros fotogramas suelen venir a medias: se deja pasar un instante
                if (open && ++frames >= SETTLE_FRAMES) {
                    val jpeg = image.toJpeg()
                    close()
                    continuation.resume(jpeg)
                }
            } finally {
                image.close()
            }
        }, main)

        val source = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .createMediaSource(MediaItem.fromUri(config.rtspUrl(Quality.SD, withCredentials = true)))
        player.setMediaSource(source)
        player.volume = 0f
        player.playWhenReady = true
        player.prepare()
    }
}

/** YUV_420_888 a JPEG, respetando el ancho de fila y el salto de píxel de cada plano. */
private fun Image.toJpeg(): ByteArray {
    val nv21 = ByteArray(width * height * 3 / 2)
    val luma = planes[0]
    var out = 0
    for (row in 0 until height) {
        luma.buffer.position(row * luma.rowStride)
        luma.buffer.get(nv21, out, width)
        out += width
    }
    val u = planes[1]
    val v = planes[2]
    for (row in 0 until height / 2) {
        for (col in 0 until width / 2) {
            nv21[out++] = v.buffer.get(row * v.rowStride + col * v.pixelStride)
            nv21[out++] = u.buffer.get(row * u.rowStride + col * u.pixelStride)
        }
    }
    val jpeg = ByteArrayOutputStream()
    YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), 85, jpeg)
    return jpeg.toByteArray()
}
