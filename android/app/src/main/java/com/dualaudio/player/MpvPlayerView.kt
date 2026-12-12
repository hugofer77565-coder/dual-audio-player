package com.dualaudio.player

import android.content.Context
import android.view.SurfaceView
import com.edde746.mpv.MpvEvent
import com.edde746.mpv.MpvPlayer
import com.edde746.mpv.MpvPlayerConfig
import com.edde746.mpv.PropertyFormat

/**
 * Wrapper do MpvPlayer (libmpv via AAR) para tocar vídeo de uma URL
 * com áudio de outra URL — o caso de uso central do projeto.
 *
 * Equivale ao comando do protótipo:
 *   mpv <videoUrl> --audio-file=<audioUrl> --audio-delay=<seg>
 */
class MpvPlayerView(private val context: Context, private val surface: SurfaceView) {

    private var player: MpvPlayer? = null
    var onEnded: (() -> Unit)? = null

    /** Cria o player e carrega o par (vídeo + áudio externo). */
    fun play(videoUrl: String, audioUrl: String, audioDelaySeconds: Double) {
        destroy()

        val p = MpvPlayer.create(
            context,
            object : MpvPlayer.Listener {
                override fun onEvent(event: MpvEvent) {
                    if (event is MpvEvent.EndFile) {
                        onEnded?.invoke()
                    }
                }
            },
            hookTimeoutMillis = 3_000
        ) {
            // Receiver: MpvPlayerConfig — pré-configura o mpv (hardware decode + áudio externo)
            setOption("vo", "gpu")
            setOption("hwdec", "mediacodec")
            setOption("audio-file", audioUrl)
            if (audioDelaySeconds != 0.0) {
                setOption("audio-delay", audioDelaySeconds.toString())
            }
        }
        player = p

        p.observeProperty("pause", PropertyFormat.Flag)
        p.command("loadfile", videoUrl)
        p.attachSurfaces(surface.holder.surface, null, 0, 0, null)
    }

    /** Ajusta o delay de áudio em tempo real (teclas [ / ] do controle). */
    fun setAudioDelay(seconds: Double) {
        player?.setProperty("audio-delay", seconds)
    }

    fun pause(paused: Boolean) {
        player?.setProperty("pause", paused)
    }

    fun destroy() {
        player?.close()
        player = null
    }
}
