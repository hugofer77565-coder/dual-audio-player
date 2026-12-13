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

/** Uma faixa de áudio do mpv (track-list). */
data class AudioTrackInfo(
    val id: Int,
    val lang: String,
    val title: String,
    val selected: Boolean,
    val external: Boolean,
)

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

    /** Callback de progresso: (posSegundos, duracaoSegundos) — chamado ~1x/s. */
    var onProgress: ((Double, Double?) -> Unit)? = null

    /** Cria o player e carrega o par (vídeo + áudio externo). */
    fun play(videoUrl: String, audioUrl: String, audioDelaySeconds: Double, headers: Map<String, String> = emptyMap()) {
        mpvHandler.post {
            runCatching { player?.close() }
            player = null
            pendingAudioUrl = audioUrl
            pendingAudioDelay = audioDelaySeconds

            // Diagnóstico da surface (a SurfaceView deve estar criada).
            val sfc = surface.holder.surface
            Log.i(tag, "surface valid=${sfc?.isValid} bounds=${surface.width}x${surface.height}")

            val p = MpvPlayer.create(
                context,
                object : MpvPlayer.Listener {
                    override fun onEvent(event: MpvEvent) {
                        when (event) {
                            is MpvEvent.FileLoaded -> {
                                Log.i(tag, "FileLoaded — adicionando áudio externo")
                                addExternalAudio()
                            }
                            is MpvEvent.EndFile -> {
                                mainHandler.post { onEnded?.invoke() }
                            }
                            // Captura o log do mpv (vd/hwdec/vo/gpu) p/ diagnóstico
                            is MpvEvent.LogMessage -> {
                                Log.i("MpvLog", "[${event.prefix}] ${event.text.trim()}")
                            }
                            else -> Unit
                        }
                    }
                },
                hookTimeoutMillis = 3_000
            ) {
                setLogLevel("info")
                // vo=mediacodec_embed: o decoder MediaCodec desenha DIRETO na
                // SurfaceView — SEM OpenGL/GPU. Crítico na Mi Stick (2GB RAM):
                // o vo=gpu estoura memória com 4K 10-bit (OpenGL OUT_OF_MEMORY).
                setOption("vo", "mediacodec_embed")
                setOption("hwdec", "mediacodec")
                setOption("ao", "audiotrack,opensles")
                // Headers HTTP exigidos pelo servidor (ex: BestCine Maya/vimeos
                // exige Referer/Origin). Estilo Stremio behaviorHints.proxyHeaders.
                if (headers.isNotEmpty()) {
                    setOption("http-header-fields", headers.entries.joinToString(", ") { "${it.key}: ${it.value}" })
                }
            }
            player = p

            // Entrega a surface ANTES do loadfile (como o mpv-android faz com
            // o --wid): o vo/gpu precisa dela para abrir o context Android.
            runCatching {
                p.attachSurfaces(sfc, null, 0, 0, null)
                Log.i(tag, "attachSurfaces OK")
            }.onFailure { Log.e(tag, "attachSurfaces falhou: ${it.message}") }

            p.observeProperty("pause", PropertyFormat.Flag)

            runCatching {
                p.command("loadfile", videoUrl)
                Log.i(tag, "loadfile OK: $videoUrl")
            }.onFailure { Log.e(tag, "loadfile falhou: ${it.message}") }

            // Polling de diagnóstico: loga time-pos a cada segundo para
            // confirmar que o vídeo AVANÇA (mesmo se o screencap mostrar preto
            // por composição de hardware).
            startProgressPolling(p)
        }
    }

    /** Loga o progresso de reprodução a cada ~1s (diagnóstico). */
    private fun startProgressPolling(p: MpvPlayer) {
        mpvHandler.post(object : Runnable {
            var lastT = -1.0
            var count = 0
            override fun run() {
                if (player !== p) return
                count++
                val t = runCatching { p.getDouble("time-pos") }.getOrNull() ?: -1.0
                val d = runCatching { p.getDouble("duration") }.getOrNull()?.takeIf { it > 0 }
                val w = runCatching { p.getInt("video-params/w") }.getOrNull()
                val h = runCatching { p.getInt("video-params/h") }.getOrNull()
                val hw = runCatching { p.getString("hwdec-current") }.getOrNull() ?: "?"
                val playing = runCatching { p.getFlag("pause") }.getOrNull()
                if (count % 3 == 0 || t != lastT) {
                    Log.i(tag, "PROG t=${"%.1f".format(t)}s d=${d?.let { "%.1f".format(it) } ?: "?"} ${w}x${h} hwdec=$hw pause=$playing")
                    lastT = t
                }
                if (t >= 0) {
                    mainHandler.post { onProgress?.invoke(t, d) }
                }
                mpvHandler.postDelayed(this, 1000)
            }
        })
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

    /**
     * Lê as faixas de áudio do player (track-list) na thread do mpv e chama
     * [callback] na main thread com o resultado.
     *
     * Inclui as faixas do vídeo principal e as do áudio externo (second source).
     * É isso que permite escolher a faixa PT-BR do segundo vídeo.
     */
    fun fetchAudioTracks(callback: (List<AudioTrackInfo>) -> Unit) {
        mpvHandler.post {
            val p = player
            if (p == null) {
                mainHandler.post { callback(emptyList()) }
                return@post
            }
            val count = runCatching { p.getInt("track-list/count") }.getOrNull() ?: 0
            val out = ArrayList<AudioTrackInfo>(count)
            for (i in 0 until count) {
                val type = runCatching { p.getString("track-list/$i/type") }.getOrNull() ?: ""
                if (type != "audio") continue
                val id = runCatching { p.getInt("track-list/$i/id") }.getOrNull() ?: 0
                val lang = runCatching { p.getString("track-list/$i/lang") }.getOrNull() ?: ""
                val title = runCatching { p.getString("track-list/$i/title") }.getOrNull() ?: ""
                val selected = runCatching { p.getFlag("track-list/$i/selected") }.getOrNull() ?: false
                val external = runCatching { p.getFlag("track-list/$i/external") }.getOrNull() ?: false
                out.add(AudioTrackInfo(id, lang, title, selected, external))
            }
            Log.i(tag, "faixas de áudio: $out")
            mainHandler.post { callback(out) }
        }
    }

    /** Seleciona uma faixa de áudio pelo id (a propriedade `aid`). */
    fun selectAudioTrack(id: Int) {
        mpvHandler.post {
            runCatching { player?.setProperty("aid", id) }
                .onFailure { Log.e(tag, "set aid($id) falhou: ${it.message}") }
        }
    }

    /** Avança/retrocede o vídeo (seek relativo). Ex: +10 ou -10 segundos. */
    fun seek(seconds: Double) {
        mpvHandler.post {
            runCatching { player?.command("seek", seconds.toString(), "relative") }
                .onFailure { Log.e(tag, "seek falhou: ${it.message}") }
        }
    }

    /** Alterna play/pause. */
    fun togglePause() {
        mpvHandler.post {
            val p = player ?: return@post
            val paused = runCatching { p.getFlag("pause") }.getOrNull() ?: true
            runCatching { p.setProperty("pause", !paused) }
                .onFailure { Log.e(tag, "toggle pause falhou: ${it.message}") }
        }
    }

    /** Pausa de verdade (feedback visual). */
    fun isPaused(callback: (Boolean) -> Unit) {
        mpvHandler.post {
            val p = player
            val paused = runCatching { p?.getFlag("pause") }.getOrNull()
            mainHandler.post { callback(paused ?: true) }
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