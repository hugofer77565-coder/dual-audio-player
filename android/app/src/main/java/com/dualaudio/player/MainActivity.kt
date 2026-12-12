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
import com.dualaudio.player.torrent.TorrentEngine
import com.dualaudio.player.torrent.TorrentHttpServer
import com.dualaudio.player.torrent.TorrentStreamer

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
                all += client.fetchStreams(addon, type, imdbId)
            } catch (e: Exception) {
                Log.w(tag, "addon falhou: $addon — ${e.message}")
            }
        }
        if (all.isEmpty()) return null
        // dedup por infoHash/url
        val seen = HashSet<String>()
        val unique = all.filter {
            val key = it.stream.infoHash ?: it.stream.url ?: it.stream.title
            seen.add(key)
        }
        // agrupar
        val groups = unique.groupBy { it.group }
        return client.bestPair(groups)
    }

    private fun startPlayback() {
        val pair = currentPair ?: return
        val video = pair.video.stream
        val audio = pair.audio.stream

        // Ambos URL direto (Debrid) → toca direto no mpv
        if (video.url != null && audio.url != null) {
            playDirect(video.url, audio.url)
            return
        }

        // Pelo menos um é torrent → precisa do torrent engine
        if (video.infoHash != null && audio.infoHash != null) {
            statusText.text = "Preparando torrent streaming (baixa via peers)..."
            playBtn.isEnabled = false
            scope.launch {
                // Roda em IO (baixar torrent + esperar metadata usa Thread.sleep)
                val ok = withContext(Dispatchers.IO) {
                    setupTorrentPlayback(video.infoHash, video.fileIdx, audio.infoHash, audio.fileIdx)
                }
                if (ok) {
                    runOnUiThread { statusText.text = "Torrent pronto — tocando..." }
                } else {
                    runOnUiThread {
                        statusText.text = "Falha ao preparar torrents (sem peers? tente outro par)."
                        playBtn.isEnabled = true
                    }
                }
            }
            return
        }

        statusText.text = "Caminho misto (url+torrent) ainda não suportado."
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

    /**
     * Sobe o torrent engine, adiciona vídeo+áudio por infoHash, e inicia
     * o servidor HTTP local. Quando pronto, toca via http://127.0.0.1:<porta>.
     */
    private suspend fun setupTorrentPlayback(vInfoHash: String, vFileIdx: Int?, aInfoHash: String, aFileIdx: Int?): Boolean {
        return try {
            TorrentEngine.start(applicationContext)

            val vStreamer: TorrentStreamer = TorrentEngine.streamTorrent(vInfoHash, vFileIdx ?: 0)
            val aStreamer: TorrentStreamer = TorrentEngine.streamTorrent(aInfoHash, aFileIdx ?: 0)

            // Espera metadata dos dois
            val vMeta = vStreamer.awaitMetadata()
            val aMeta = aStreamer.awaitMetadata()
            if (!vMeta || !aMeta) {
                Log.w(tag, "metadata incompleta: v=$vMeta a=$aMeta")
                return false
            }

            vStreamer.prioritizeForStreaming()
            aStreamer.prioritizeForStreaming()

            // Sobe o servidor HTTP
            val server = TorrentHttpServer(vStreamer, aStreamer)
            server.start()
            val port = server.listeningPort
            Log.i(tag, "HTTP local no ar na porta $port")

            // Toca no mpv via URLs locais
            runOnUiThread {
                playDirect("http://127.0.0.1:$port/video", "http://127.0.0.1:$port/audio")
            }
            true
        } catch (e: Exception) {
            Log.e(tag, "falha no torrent playback: ${e.message}", e)
            false
        }
    }

    private fun stopPlayback() {
        player?.destroy()
        player = null
        TorrentEngine.stopAll()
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