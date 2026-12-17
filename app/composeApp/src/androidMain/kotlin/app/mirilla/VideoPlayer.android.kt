package app.mirilla

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource

@OptIn(UnstableApi::class)
@Composable
actual fun VideoPlayer(
    config: CameraConfig,
    quality: Quality,
    muted: Boolean,
    modifier: Modifier,
    onState: (VideoState) -> Unit,
    onAspect: (Float) -> Unit,
) {
    val context = LocalContext.current
    val currentOnState by rememberUpdatedState(onState)
    val currentOnAspect by rememberUpdatedState(onAspect)
    val player = remember {
        // Por defecto ExoPlayer junta unos 2,5 s de vídeo antes de empezar y se queda con ese retraso.
        // Aquí se arranca casi enseguida y se mantiene poco colchón: va más "en directo", con algo más de riesgo de saltos.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(800, 2_500, 250, 500)
            .build()
        // Si el descodificador por hardware falla (imagen verde, errores raros), se prueba con otro
        val renderers = androidx.media3.exoplayer.DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderers).setLoadControl(loadControl).build().apply {
            // RTP sobre TCP: más fiable por wifi que UDP
            val source = RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .createMediaSource(MediaItem.fromUri(config.rtspUrl(quality, withCredentials = true)))
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    // «Reproduciendo» solo cuando ya hay una imagen en pantalla (ver onRenderedFirstFrame)
                    if (playbackState == Player.STATE_ENDED) currentOnState(VideoState.Failed("vídeo cortado"))
                    if (playbackState == Player.STATE_BUFFERING) currentOnState(VideoState.Connecting)
                }

                override fun onRenderedFirstFrame() {
                    currentOnState(VideoState.Playing)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.height > 0) currentOnAspect(videoSize.width.toFloat() / videoSize.height)
                }

                override fun onPlayerError(error: PlaybackException) {
                    currentOnState(VideoState.Failed(error.cause?.message ?: error.message ?: error.errorCodeName))
                }
            })
            setMediaSource(source)
            playWhenReady = true
            prepare()
        }
    }
    // Con la app en segundo plano ni vídeo ni sonido: se corta la conexión y se retoma al volver
    val visible by appVisible.collectAsState()
    LaunchedEffect(player, visible) {
        if (!visible) player.stop() else if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }
    LaunchedEffect(player, muted) {
        player.volume = if (muted) 0f else 1f
        // Sin sonido de verdad: ni se descarga ni se decodifica el audio
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, muted).build()
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(
        modifier = modifier,
        // TextureView en vez de la superficie normal: evita la pantalla verde de algunos móviles al cambiar de calidad
        factory = { android.view.TextureView(it).also { view -> player.setVideoTextureView(view) } },
    )
}
