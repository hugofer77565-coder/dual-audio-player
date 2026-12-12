package com.dualaudio.player

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MainActivity — UI Android TV do player dual-áudio.
 *
 * Fluxo:
 *  1. Ao abrir, busca os addons padrão para um filme (IMDb ID fixo por enquanto)
 *  2. Mostra o par sugerido (VÍDEO 4K + ÁUDIO PT-BR)
 *  3. Botão ▶ toca no mpv; D-pad ajusta o delay A/V em ±50ms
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
        surface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {}
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                player?.destroy()
                player = null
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
            statusText.text = "Par sugerido (entrega: ${if (pair.playable) "url" else "torrent"})"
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

        // Sem Debrid, os streams são torrent (infoHash). O app Android ainda não tem
        // torrent engine embutido (TODO: webtorrent-android / jlibtorrent).
        // Por enquanto: exige url. O fluxo torrent fica para a próxima etapa.
        if (video.url == null || audio.url == null) {
            statusText.text = "Streams são torrent (infoHash). Debrid/url ainda não implementado no app."
            return
        }

        if (player == null) {
            player = MpvPlayerView(this, surface).also {
                it.onEnded = { runOnUiThread { statusText.text = "Fim da reprodução" } }
            }
        }
        statusText.text = "Tocando..."
        player?.play(video.url, audio.url, currentDelay)
        delayMinus.isEnabled = true
        delayPlus.isEnabled = true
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
        player?.destroy()
        super.onDestroy()
    }
}
