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

    companion object {
        /**
         * UA padrão do player. É o MESMO usado pelo teste de saúde
         * (`RivuletClient.healthOfUrl`) e pelo cliente de addons: o Cloudflare
         * do BestCine responde 403 para UAs de biblioteca (libmpv/Lavf) em
         * alguns links, então player e checagem precisam falar igual.
         */
        const val DEFAULT_USER_AGENT = "DualAudioPlayer/0.3"

        /**
         * Playlists HLS: o servidor vimeos (BestCine Maya/Ayla) devolve a
         * playlist SEM os tokens quando a requisição leva `Range` — e o
         * stream HTTP do mpv/ffmpeg SEMPRE manda `Range: bytes=0-`. Sem token,
         * variantes e segmentos respondem 403 e o vídeo não abre.
         *
         * - [HLS_DEMUXER_OPTS] (`demuxer-lavf-o`) impede o Range nas
         *   requisições internas do demuxer HLS (variantes/segmentos). A opção
         *   é lida só pelo demuxer HLS, então é segura para o mp4 do par.
         * - [HLS_STREAM_OPTS] (`stream-lavf-o`) desliga o Range no master.
         *   Como é GLOBAL e sem escopo por arquivo (`loadfile`/`file-local-
         *   options` vazam para o áudio externo → mp4 falha com "Cannot seek
         *   backward in linear streams"), é aplicada só em volta da abertura
         *   do master HLS e restaurada no `FileLoaded` do vídeo
         *   ([STREAM_OPTS_DEFAULT]). Para áudio externo HLS ela fica ligada
         *   (o `audio-add` é assíncrono; restaurar antes abriria o master com
         *   Range e perderia os tokens).
         */
        private const val HLS_DEMUXER_OPTS = "http_seekable=0"
        private const val HLS_STREAM_OPTS = "seekable=0"
        private const val STREAM_OPTS_DEFAULT = "seekable=1"
    }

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

    /**
     * Callback de buffering: `true` enquanto o mpv está sem dados suficientes
     * (carregando o primeiro frame ou pausado para encher o cache) e `false`
     * quando voltou a ter imagem/som. Usado para o spinner da UI.
     */
    var onBuffering: ((Boolean) -> Unit)? = null

    /** Cria o player e carrega o par (vídeo + áudio externo). */
    fun play(
        videoUrl: String,
        audioUrl: String,
        audioDelaySeconds: Double,
        headers: Map<String, String> = emptyMap(),
        /** Log verboso (debug): mostra as requisições HTTP do ffmpeg. */
        verbose: Boolean = false,
    ) {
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
                                // O master HLS já foi aberto: volta o
                                // `seekable` ao padrão ANTES do áudio externo,
                                // senão um mp4 do par abriria sem byte-range
                                // ("Cannot seek backward in linear streams").
                                runCatching { player?.setProperty("stream-lavf-o", STREAM_OPTS_DEFAULT) }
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
                setLogLevel(if (verbose) "debug" else "info")
                // vo=mediacodec_embed: o decoder MediaCodec desenha DIRETO na
                // SurfaceView — SEM OpenGL/GPU. Crítico na Mi Stick (2GB RAM):
                // o vo=gpu estoura memória com 4K 10-bit (OpenGL OUT_OF_MEMORY).
                setOption("vo", "mediacodec_embed")
                setOption("hwdec", "mediacodec")
                setOption("ao", "audiotrack,opensles")

                // ---- Buffer/cache para streaming P2P (anti-travamento) ----
                // O engine local guarda as peças em RAM, mas o mpv só pede
                // dados perto do que toca. O cache padrão do mpv (cache-secs
                // ~10s) é curto: qualquer solavanco do torrent (troca de peer,
                // peça lenta) vira underrun e a imagem pica, mesmo com fonte
                // boa. Aqui alargamos a janela de leitura para o engine baixar
                // bem à frente e o player absorver oscilações.
                //
                // demuxer-max-bytes: o mpv 0.41 usa 150 MiB POR demuxer por
                // padrão (vídeo + áudio externo = 2 demuxers → ~450 MiB) — pesa
                // demais na Mi Stick (2 GB). Limitamos a 64 MiB à frente (o
                // engine faz o read-ahead grande de verdade) e 16 MiB atrás
                // (seek/retrocesso). cache-pause = pausa e enche (buffering)
                // em vez de picotar o áudio/vídeo.
                setOption("cache", "yes")
                setOption("cache-pause", "yes")
                setOption("cache-pause-wait", "3")
                setOption("cache-secs", "30")
                setOption("demuxer-readahead-secs", "30")
                setOption("demuxer-max-bytes", "64MiB")
                setOption("demuxer-max-back-bytes", "16MiB")
                setOption("demuxer-seekable-cache", "yes")
                // Buffer de áudio maior: o áudio externo vem de um SEGUNDO
                // torrent (o vídeo dublado), sujeito a microfalhas próprias.
                setOption("audio-buffer", "0.5")

                // Torrents (via engine local) podem segurar a conexão alguns
                // segundos enquanto o piece baixa. O padrão (60s) já é alto, mas
                // deixamos explícito p/ links P2P lentos não abortarem.
                setOption("network-timeout", "120")

                // HLS (BestCine Maya/Ayla, vimeos): o servidor devolve a
                // playlist SEM os tokens quando a requisição tem `Range` — e o
                // stream HTTP do mpv/ffmpeg sempre manda `Range: bytes=0-`.
                // `demuxer-lavf-o=http_seekable=0` impede o Range nas
                // requisições internas do demuxer HLS (lido só por ele — mp4
                // não é afetado); o `Range` do master é desligado em volta do
                // loadfile (ver play()/FileLoaded).
                if (videoUrl.contains(".m3u8", true) || audioUrl.contains(".m3u8", true)) {
                    setOption("demuxer-lavf-o", HLS_DEMUXER_OPTS)
                }
                // Headers HTTP exigidos pelo servidor (ex: BestCine Maya/vimeos
                // exige Referer/Origin). Estilo Stremio behaviorHints.proxyHeaders.
                //
                // Defaults de player (SEMPRE): o Cloudflare do BestCine recusa
                // com 403 qualquer request sem `Accept` — e o ffmpeg/libmpv do
                // mpv não manda esse header por padrão. Sem isto, os links
                // diretos `/r/.../video.mp4` abrem em tela preta.
                val httpHeaders = LinkedHashMap<String, String>()
                httpHeaders["Accept"] = "*/*"
                httpHeaders.putAll(headers)
                // User-Agent NÃO vai em http-header-fields: o ffmpeg manda o
                // próprio UA e o do header em DOIS campos `User-Agent` — alguns
                // CDNs (vimeos, Cloudflare) respondem 400 e o vídeo não abre.
                // O mpv tem a opção dedicada --user-agent (uma única linha).
                val uaKey = httpHeaders.keys.firstOrNull { it.equals("User-Agent", true) }
                val userAgent = uaKey?.let { httpHeaders.remove(it) }?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_USER_AGENT
                setOption("user-agent", userAgent)
                // `http-header-fields` do mpv é uma lista separada por VÍRGULAS:
                // um valor com vírgula (ex: `Accept-Language: pt-BR,pt;q=0.9`)
                // vira DUAS linhas de header inválidas — o servidor responde
                // 400 Bad Request e o vídeo não abre. Só passamos campos sem
                // vírgula; o resto (se existir) fica de fora.
                val safeHeaders = httpHeaders.filter { (_, v) -> !v.contains(',') }
                val dropped = httpHeaders.keys - safeHeaders.keys
                if (dropped.isNotEmpty()) {
                    Log.w(tag, "headers com vírgula ignorados (não suportados pelo mpv): $dropped")
                }
                setOption(
                    "http-header-fields",
                    safeHeaders.entries.joinToString(",") { "${it.key}: ${it.value}" }
                )
                Log.i(tag, "user-agent: $userAgent · headers: ${safeHeaders.keys.joinToString(", ")}")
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
                // Sem `Range` no master HLS: senão o servidor devolve a
                // playlist SEM tokens e tudo dá 403. Restaurado no FileLoaded,
                // antes de abrir o áudio externo (ver listener).
                if (videoUrl.contains(".m3u8", true)) {
                    p.setProperty("stream-lavf-o", HLS_STREAM_OPTS)
                }
                p.command("loadfile", videoUrl)
                Log.i(tag, "loadfile OK: $videoUrl")
            }.onFailure { Log.e(tag, "loadfile falhou: ${it.message}") }

            // Polling de diagnóstico: loga time-pos a cada segundo para
            // confirmar que o vídeo AVANÇA (mesmo se o screencap mostrar preto
            // por composição de hardware).
            startProgressPolling(p)
        }
    }

    /** Loga o progresso de reprodução a cada ~1s (diagnóstico + UI). */
    private fun startProgressPolling(p: MpvPlayer) {
        mpvHandler.post(object : Runnable {
            var lastT = -1.0
            var count = 0
            var lastBuffering: Boolean? = null
            var stalledTicks = 0
            override fun run() {
                if (player !== p) return
                count++
                val t = runCatching { p.getDouble("time-pos") }.getOrNull() ?: -1.0
                val d = runCatching { p.getDouble("duration") }.getOrNull()?.takeIf { it > 0 }
                val w = runCatching { p.getInt("video-params/w") }.getOrNull()
                val h = runCatching { p.getInt("video-params/h") }.getOrNull()
                val hw = runCatching { p.getString("hwdec-current") }.getOrNull() ?: "?"
                val paused = runCatching { p.getFlag("pause") }.getOrNull()
                // Buffering: ainda sem primeiro frame (t < 0), o mpv pausou por
                // underrun do cache (`cache-pause=yes`) OU a posição parou de
                // avançar por 3s sem o usuário pausar (torrent sem dados após
                // seek — nesse caso o mpv NÃO liga o `paused-for-cache`).
                val pausedForCache = runCatching { p.getFlag("paused-for-cache") }
                    .getOrNull() ?: false
                if (t >= 0 && paused != true) {
                    if (t > lastT + 0.1) stalledTicks = 0 else stalledTicks++
                } else {
                    stalledTicks = 0
                }
                val buffering = t < 0 || pausedForCache || stalledTicks >= 3
                if (count % 3 == 0 || t != lastT) {
                    Log.i(tag, "PROG t=${"%.1f".format(t)}s d=${d?.let { "%.1f".format(it) } ?: "?"} ${w}x${h} hwdec=$hw pause=$paused buf=$buffering")
                }
                lastT = t
                if (buffering != lastBuffering) {
                    lastBuffering = buffering
                    mainHandler.post { onBuffering?.invoke(buffering) }
                }
                if (t >= 0) {
                    mainHandler.post { onProgress?.invoke(t, d) }
                }
                mpvHandler.postDelayed(this, 1000)
            }
        })
    }

    /** Nº máximo de tentativas do audio-add (a fonte pode estar carregando). */
    private val maxAudioAddRetries = 12

    /**
     * URL do áudio para a tentativa N.
     *
     * Só mexe em URLs do engine local (P2P): se a primeira tentativa falhou
     * por falta de dados, repetir o MESMO URL pode ser recusado na hora pelo
     * mpv. Um query param inofensivo (o engine ignora params desconhecidos)
     * força uma abertura nova. Links remotos (BestCine/CDN, com token na URL)
     * NUNCA são alterados — acrescentar params poderia invalidar a assinatura.
     */
    private fun audioAttemptUrl(base: String, retry: Int): String {
        val engine = com.dualaudio.player.rivulet.RivuletEngine.baseUrl
        if (retry == 0 || !base.startsWith(engine)) return base
        val sep = if (base.contains('?')) '&' else '?'
        return "$base${sep}_audio_try=$retry"
    }

    /** Deve rodar na thread do mpv (chamado de dentro do FileLoaded). */
    private fun addExternalAudio(retry: Int = 0) {
        val p = player ?: return
        val audioUrl = pendingAudioUrl ?: return
        val url = audioAttemptUrl(audioUrl, retry)
        val added = runCatching {
            // Áudio externo HLS: sem Range no master (mesma armadilha do
            // vídeo). NÃO restauramos logo após o comando: o `audio-add` é
            // assíncrono (o mpv abre a URL depois), então voltar o `seekable`
            // para 1 na hora faria a requisição do master sair com `Range` e o
            // servidor devolver a playlist sem tokens. As faixas/segmentos
            // seguem usando `demuxer-lavf-o=http_seekable=0` (init); deixar o
            // `stream-lavf-o` em 0 não afeta o vídeo já aberto.
            val hls = url.contains(".m3u8", true)
            if (hls) p.setProperty("stream-lavf-o", HLS_STREAM_OPTS)
            Log.i(tag, "audio-add: chamando mpv (retry=$retry): ${url.take(100)}")
            // title explícito: sem ele o mpv usa o último segmento da URL
            // ("announce", por causa do ?tr=...) no menu de faixas.
            p.command("audio-add", url, "select", "Áudio externo")
        }.isSuccess
        if (!added) {
            // Fonte P2P ainda sem metadata / primeiros bytes? A re-tentativa é
            // ESSENCIAL no par misto "vídeo URL direto + áudio torrent": o
            // vídeo carrega em ~1s, mas o torrent pode demorar bem mais —
            // antes o audio-add falhava de vez e a TV ficava SEM áudio.
            if (retry < maxAudioAddRetries) {
                Log.w(tag, "audio-add falhou — tentativa ${retry + 1}/$maxAudioAddRetries em 2s (fonte carregando?)")
                mpvHandler.postDelayed({
                    if (player === p) addExternalAudio(retry + 1)
                }, 2_000)
            } else {
                Log.e(tag, "audio-add desistiu após $maxAudioAddRetries tentativas: $audioUrl")
            }
            return
        }
        Log.i(tag, "audio-add OK: $url")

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

    /** Seek ABSOLUTO: vai direto para uma posição em segundos (retomar de onde parou). */
    fun seekTo(seconds: Double) {
        mpvHandler.post {
            runCatching { player?.setProperty("time-pos", seconds) }
                .onFailure {
                    // Fallback: comando seek absolute
                    runCatching { player?.command("seek", seconds.toString(), "absolute") }
                        .onFailure { e -> Log.e(tag, "seekTo falhou: ${e.message}") }
                }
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