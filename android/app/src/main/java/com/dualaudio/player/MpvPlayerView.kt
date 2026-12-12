package com.dualaudio.player

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.SurfaceView
import com.edde746.mpv.MpvEvent
import com.edde746.mpv.MpvPlayer
import com.edde746.mpv.PropertyFormat

/**
 * Wrapper do MpvPlayer (libmpv via AAR) para tocar vídeo de uma URL
 * com áudio de outra URL — o caso de uso central do projeto.
 *
 * O libmpv EXIGE que a inicialização e todos os comandos rodem fora da
 * main thread. Usamos um HandlerThread dedicado ao mpv.
 *
 * A ordem correta para áudio externo (validada na TV):
 *   1. loadfile(videoUrl) — carrega o vídeo (assíncrono)
 *   2. AGUARDA o evento FileLoaded (vídeo realmente carregou)
 *   3. audio-add(audioUrl, select) — adiciona o áudio externo
 *
 * Equivale ao comando do protótipo:
 *   mpv <videoUrl> --audio-file=<audioUrl> --audio-delay=<seg>
 */
class MpvPlayerView(private val context: Context, private val surface: SurfaceView) {

    private val tag = "MpvPlayerView"

    // Thread dedicada ao mpv (nunca a main thread)
    private val mpvThread = HandlerThread("mpv-thread").apply { start() }
    private val mpvHandler = Handler(mpvThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var player: MpvPlayer? = null

    private var pendingAudioUrl: String? = null
    private var pendingAudioDelay = 0.0

    var onEnded: (() -> Unit)? = null

    /** Cria o player e carrega o par (vídeo + áudio externo). */
    fun play(videoUrl: String, audioUrl: String, audioDelaySeconds: Double) {
        mpvHandler.post {
            runCatching { player?.close() }
            player = null
            pendingAudioUrl = audioUrl
            pendingAudioDelay = audioDelaySeconds

            val p = MpvPlayer.create(
                context,
                object : MpvPlayer.Listener {
                    override fun onEvent(event: MpvEvent) {
                        when (event) {
                            is MpvEvent.FileLoaded -> {
                                // Vídeo carregado → agora sim adiciona o áudio externo
                                Log.i(tag, "FileLoaded — adicionando áudio externo")
                                addExternalAudio()
                            }
                            is MpvEvent.EndFile -> {
                                mainHandler.post { onEnded?.invoke() }
                            }
                            else -> Unit
                        }
                    }
                },
                hookTimeoutMillis = 3_000
            ) {
                setOption("vo", "gpu")
                setOption("hwdec", "mediacodec")
            }
            player = p

            p.observeProperty("pause", PropertyFormat.Flag)
            runCatching {
                p.command("loadfile", videoUrl)
                Log.i(tag, "loadfile OK: $videoUrl")
            }.onFailure { Log.e(tag, "loadfile falhou: ${it.message}") }
            p.attachSurfaces(surface.holder.surface, null, 0, 0, null)
        }
    }

    /** Deve rodar na thread do mpv (chamado de dentro do FileLoaded). */
    private fun addExternalAudio() {
        val p = player ?: return
        val audioUrl = pendingAudioUrl ?: return
        runCatching {
            p.command("audio-add", audioUrl, "select")
            Log.i(tag, "audio-add OK: $audioUrl")
        }.onFailure { Log.e(tag, "audio-add falhou: ${it.message}") }

        if (pendingAudioDelay != 0.0) {
            runCatching { p.setProperty("audio-delay", pendingAudioDelay) }
                .onFailure { Log.e(tag, "set audio-delay falhou: ${it.message}") }
        }
    }

    /** Ajusta o delay de áudio em tempo real (teclas [ / ] ou botões). */
    fun setAudioDelay(seconds: Double) {
        mpvHandler.post {
            runCatching { player?.setProperty("audio-delay", seconds) }
        }
    }

    fun pause(paused: Boolean) {
        mpvHandler.post {
            runCatching { player?.setProperty("pause", paused) }
        }
    }

    fun destroy() {
        mpvHandler.post {
            runCatching { player?.close() }
            player = null
        }
        mpvThread.quitSafely()
    }
}