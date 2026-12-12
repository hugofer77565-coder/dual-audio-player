package com.dualaudio.player

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dualaudio.player.rivulet.RivuletClient
import com.dualaudio.player.rivulet.RivuletEngine

/**
 * MainActivity — UI Android TV do player dual-áudio.
 *
 * Fluxo:
 *  1. Busca streams nos addons padrão para o filme (IMDb ID fixo por enquanto)
 *  2. Mostra o par sugerido (VÍDEO 4K + ÁUDIO PT-BR)
 *  3. Botão ▶ toca:
 *     - se os streams forem `url` (Debrid): toca direto no libmpv
 *     - se forem `infoHash` (torrent): sobe o torrent engine + servidor
 *       HTTP local e toca (igual ao stremio-server do PC)
 *  4. Botões na tela / D-pad ajustam o delay A/V
 *
 * TODO: catálogo, busca por título, escolha manual na lista.
 */
class MainActivity : AppCompatActivity() {

    private val client = AddonClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "DualAudio"

    private lateinit var surface: SurfaceView
    private lateinit var statusText: TextView
    private lateinit var videoText: TextView
    private lateinit var audioText: TextView
    private lateinit var playBtn: Button
    private lateinit var delayMinus: Button
    private lateinit var delayPlus: Button
    private lateinit var delayText: TextView

    private var player: MpvPlayerView? = null
    private var currentPair: Pair? = null
    private var currentDelay = 0.0

    // Por enquanto: filme fixo (Inception). TODO: tela de busca.
    private val imdbId = "tt1375666"
    private val type = "movie"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        surface = findViewById(R.id.player_surface)
        statusText = findViewById(R.id.status_text)
        videoText = findViewById(R.id.video_text)
        audioText = findViewById(R.id.audio_text)
        playBtn = findViewById(R.id.play_btn)
        delayMinus = findViewById(R.id.delay_minus)
        delayPlus = findViewById(R.id.delay_plus)
        delayText = findViewById(R.id.delay_text)

        playBtn.setOnClickListener { startPlayback() }
        delayMinus.setOnClickListener { adjustDelay(-0.5) }
        delayPlus.setOnClickListener { adjustDelay(0.5) }

        // o SurfaceView precisa estar pronto antes do mpv attach
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                stopPlayback()
            }
        })

        loadPair()
    }

    private fun loadPair() {
        statusText.text = "Buscando streams nos addons..."
        scope.launch {
            val pair = withContext(Dispatchers.IO) { findBestPair() }
            if (pair == null) {
                statusText.text = "Nenhum par encontrado. Confira os addons."
                return@launch
            }
            currentPair = pair
            val delivery = if (pair.playable) "url" else "torrent (infoHash)"
            statusText.text = "Par sugerido — entrega: $delivery"
            videoText.text = "VÍDEO: ${pair.video.stream.title.take(90)}"
            audioText.text = "ÁUDIO: ${pair.audio.stream.title.take(90)}"
            playBtn.isEnabled = true
        }
    }

    /** Busca em todos os addons e escolhe o melhor par. */
    private suspend fun findBestPair(): Pair? {
        val all = mutableListOf<StreamClassified>()
        for (addon in AddonClient.DEFAULT_ADDONS) {
            try {
                val streams = client.fetchStreams(addon, type, imdbId)
                Log.i(tag, "addon OK: $addon → ${streams.size} streams")
                all += streams
            } catch (e: Exception) {
                Log.w(tag, "addon falhou: $addon — ${e.message}")
            }
        }
        if (all.isEmpty()) return null
        Log.i(tag, "total coletado: ${all.size}")
        // dedup por infoHash/url
        val seen = HashSet<String>()
        val unique = all.filter {
            val key = it.stream.infoHash ?: it.stream.url ?: it.stream.title
            seen.add(key)
        }
        Log.i(tag, "após dedup: ${unique.size}")
        // agrupar
        val groups = unique.groupBy { it.group }
        Log.i(tag, "grupos: ${groups.mapValues { it.value.size }}")
        val pair = client.bestPair(groups)
        Log.i(tag, "bestPair: ${pair?.video?.stream?.title?.take(40)} / ${pair?.audio?.stream?.title?.take(40)}")
        return pair
    }

    private fun startPlayback() {
        val pair = currentPair ?: return
        val video = pair.video.stream
        val audio = pair.audio.stream

        // Resolve a URL tocável de cada stream:
        //  - url direto (Debrid) → usa como veio
        //  - infoHash (torrent)  → URL local via rivulet-engine (RAM cache)
        val needsTorrent = video.isTorrent || audio.isTorrent
        if (needsTorrent && !RivuletEngine.isStarted) {
            statusText.text = "Subindo motor de streaming (rivulet-engine)..."
            playBtn.isEnabled = false
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    RivuletEngine.start(applicationContext)
                }
                if (!ok) {
                    runOnUiThread {
                        statusText.text = "Falha ao iniciar o motor de streaming."
                        playBtn.isEnabled = true
                    }
                    return@launch
                }
                startPlaybackResolved(video, audio)
            }
            return
        }

        // Toca com o que temos (ambos URL direto OU rivulet já no ar)
        val videoUrl = video.url ?: torrentUrl(video)
        val audioUrl = audio.url ?: torrentUrl(audio)
        if (videoUrl == null || audioUrl == null) {
            statusText.text = "Stream sem forma tocável (url nem infoHash)."
            return
        }
        playDirect(videoUrl, audioUrl)
    }

    /** Monta a URL enginefs local de um stream torrent. */
    private fun torrentUrl(s: Stream): String? {
        val ih = s.infoHash ?: return null
        return RivuletClient.streamUrlWithTrackers(ih, s.fileIdx, sourcesOf(s))
    }

    /** Extrai behaviorHints.sources do stream (trackers do torrent). */
    private fun sourcesOf(s: Stream): List<String>? =
        s.behaviorHints?.optJSONArray("sources")
            ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }

    /** Dispara o rivulet e toca com os URLs resolvidos. */
    private fun startPlaybackResolved(video: Stream, audio: Stream) {
        val vUrl = video.url ?: torrentUrl(video)
        val aUrl = audio.url ?: torrentUrl(audio)
        if (vUrl == null || aUrl == null) {
            runOnUiThread {
                statusText.text = "Não consegui montar URLs tocáveis."
                playBtn.isEnabled = true
            }
            return
        }
        // Espera a metadata dos torrents (o GET do rivulet adiciona o torrent
        // e serve quando pronto — o mpv bloqueia até lá; aguardamos aqui para
        // dar feedback e não "pendurar" o mpv às cegas).
        runOnUiThread { statusText.text = "Conectando aos torrents (peers)... aguarde" }
        scope.launch {
            val bothReady = withContext(Dispatchers.IO) {
                val vOk = video.url != null || RivuletClient.waitReady(video.infoHash!!, video.fileIdx, sourcesOf(video))
                val aOk = audio.url != null || RivuletClient.waitReady(audio.infoHash!!, audio.fileIdx, sourcesOf(audio))
                vOk && aOk
            }
            if (!bothReady) {
                runOnUiThread {
                    statusText.text = "Torrents não ficaram prontos (sem peers? tente outro par)."
                    playBtn.isEnabled = true
                }
                return@launch
            }
            runOnUiThread {
                statusText.text = "Tocando (vídeo + áudio de fontes diferentes)..."
                playDirect(vUrl, aUrl)
            }
        }
    }

    private fun playDirect(videoUrl: String, audioUrl: String) {
        if (player == null) {
            player = MpvPlayerView(this, surface).also {
                it.onEnded = { runOnUiThread { statusText.text = "Fim da reprodução" } }
            }
        }
        statusText.text = "Tocando..."
        player?.play(videoUrl, audioUrl, currentDelay)
        delayMinus.isEnabled = true
        delayPlus.isEnabled = true
    }

    private fun stopPlayback() {
        player?.destroy()
        player = null
        // RivuletEngine fica vivo entre playbacks (cache quente); para de fato
        // quando a Activity destrói (onDestroy chama stopPlayback + onDestroy).
        RivuletEngine.stop()
    }

    /** D-pad: esquerda/direita ajustam o delay A/V (±50ms). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && player != null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { adjustDelay(-0.05); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { adjustDelay(0.05); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun adjustDelay(delta: Double) {
        currentDelay = (currentDelay + delta).let { kotlin.math.round(it * 20) / 20.0 }
        player?.setAudioDelay(currentDelay)
        val text = "Delay: %.1fs".format(currentDelay)
        statusText.text = "Delay áudio: ${text}  (←/→ ou botões)"
        delayText.text = text
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}