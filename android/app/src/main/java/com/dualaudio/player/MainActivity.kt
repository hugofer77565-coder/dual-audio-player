package com.dualaudio.player

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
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
    private lateinit var tracksBtn: Button
    private lateinit var tracksOverlay: LinearLayout
    private lateinit var tracksList: LinearLayout
    private lateinit var tracksTitle: TextView

    private var player: MpvPlayerView? = null
    private var currentPair: Pair? = null
    private var candidatePairs: List<Pair> = emptyList()
    private var currentDelay = 0.0
    private var audioTracks = listOf<AudioTrackInfo>()
    private var trackFocusIndex = 0
    private var tracksVisible = false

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
        tracksBtn = findViewById(R.id.tracks_btn)
        tracksOverlay = findViewById(R.id.audio_tracks_overlay)
        tracksList = findViewById(R.id.tracks_list)
        tracksTitle = findViewById(R.id.tracks_title)

        playBtn.setOnClickListener { startPlayback() }
        delayMinus.setOnClickListener { adjustDelay(-0.5) }
        delayPlus.setOnClickListener { adjustDelay(0.5) }
        tracksBtn.setOnClickListener { showAudioTracks() }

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
            val pairs = withContext(Dispatchers.IO) { findBestPairs() }
            if (pairs.isEmpty()) {
                statusText.text = "Nenhum par encontrado. Confira os addons."
                return@launch
            }
            candidatePairs = pairs
            currentPair = pairs.first()
            val pair = pairs.first()
            val delivery = if (pair.playable) "url" else "torrent (infoHash)"
            statusText.text = "Par sugerido — entrega: $delivery (${pairs.size} opções)"
            videoText.text = "VÍDEO: ${pair.video.stream.title.take(90)}"
            audioText.text = "ÁUDIO: ${pair.audio.stream.title.take(90)}"
            playBtn.isEnabled = true
        }
    }

    /** Busca em todos os addons e retorna os melhores pares (para fallback). */
    private suspend fun findBestPairs(): List<Pair> {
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
        if (all.isEmpty()) return emptyList()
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
        Log.i(tag, "audioPt: ${groups["audioPt"].orEmpty().map { it.stream.title.take(60) }}")
        val pairs = client.bestPairs(groups, 8)
        Log.i(tag, "melhores pares: ${pairs.size}")
        pairs.forEachIndexed { i, p ->
            Log.i(tag, "  [$i] ${p.video.stream.title.take(35)} / ${p.audio.stream.title.take(35)}")
        }
        return pairs
    }

    private fun startPlayback() {
        if (candidatePairs.isEmpty()) {
            statusText.text = "Sem pares disponíveis — busque de novo."
            return
        }
        playBtn.isEnabled = false

        // Sobe o motor de streaming se houver torrent no par.
        val needsTorrent = candidatePairs.any { it.video.stream.isTorrent || it.audio.stream.isTorrent }
        if (needsTorrent && !RivuletEngine.isStarted) {
            statusText.text = "Subindo motor de streaming (rivulet-engine)..."
            scope.launch {
                val ok = withContext(Dispatchers.IO) { RivuletEngine.start(applicationContext) }
                if (!ok) {
                    runOnUiThread {
                        statusText.text = "Falha ao iniciar o motor de streaming."
                        playBtn.isEnabled = true
                    }
                    return@launch
                }
                tryNextPair(0)
            }
            return
        }

        tryNextPair(0)
    }

    /**
     * Tenta tocar o par [index]. Se os torrents não conectarem (sem peers),
     * avança para o próximo par automaticamente (fallback).
     */
    private fun tryNextPair(index: Int) {
        val pair = candidatePairs.getOrNull(index) ?: run {
            runOnUiThread {
                statusText.text = "Nenhum par conectou (todos sem peers). Tente de novo."
                playBtn.isEnabled = true
            }
            return
        }
        val video = pair.video.stream
        val audio = pair.audio.stream
        currentPair = pair

        val vUrl = video.url ?: torrentUrl(video)
        val aUrl = audio.url ?: torrentUrl(audio)
        if (vUrl == null || aUrl == null) {
            // Stream sem forma tocável — pula para o próximo
            Log.w(tag, "par $index sem URL tocável — tentando próximo")
            tryNextPair(index + 1)
            return
        }

        runOnUiThread {
            statusText.text = "Tentando par ${index + 1}/${candidatePairs.size} — conectando aos torrents..."
            videoText.text = "VÍDEO: ${video.title.take(90)}"
            audioText.text = "ÁUDIO: ${audio.title.take(90)}"
        }

        scope.launch {
            val ready = withContext(Dispatchers.IO) {
                val vOk = video.url != null || RivuletClient.waitReady(video.infoHash!!, video.fileIdx, sourcesOf(video), 30_000)
                val aOk = audio.url != null || RivuletClient.waitReady(audio.infoHash!!, audio.fileIdx, sourcesOf(audio), 30_000)
                vOk && aOk
            }
            if (!ready) {
                Log.w(tag, "par $index não conectou (sem peers) — tentando próximo")
                tryNextPair(index + 1)
                return@launch
            }
            runOnUiThread {
                statusText.text = "Tocando (vídeo + áudio de fontes diferentes)..."
                playDirect(vUrl, aUrl)
            }
        }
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
        tracksBtn.isEnabled = true
    }

    private fun stopPlayback() {
        player?.destroy()
        player = null
        // RivuletEngine fica vivo entre playbacks (cache quente); para de fato
        // quando a Activity destrói (onDestroy chama stopPlayback + onDestroy).
        RivuletEngine.stop()
    }

    /** D-pad: com o overlay de faixas aberto, navega; senão, ajusta delay A/V. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        // Navegação no overlay de faixas de áudio
        if (tracksVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { moveTrackFocus(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { moveTrackFocus(1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    selectFocusedTrack(); return true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    closeTracksOverlay(); return true
                }
            }
            return true
        }

        // Playback: esquerda/direita ajustam o delay A/V
        if (player != null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { adjustDelay(-0.05); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { adjustDelay(0.05); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Busca as faixas de áudio no mpv e mostra o overlay de seleção. */
    private fun showAudioTracks() {
        val p = player ?: return
        statusText.text = "Lendo faixas de áudio..."
        p.fetchAudioTracks { tracks ->
            audioTracks = tracks
            if (tracks.isEmpty()) {
                statusText.text = "Nenhuma faixa de áudio encontrada."
                return@fetchAudioTracks
            }
            // Seleciona o índice da faixa ativa como padrão
            trackFocusIndex = tracks.indexOfFirst { it.selected }.coerceAtLeast(0)
            renderTracks()
            tracksVisible = true
            tracksOverlay.visibility = View.VISIBLE
            applyTrackFocus()
        }
    }

    /** Preenche a lista de faixas no overlay. */
    private fun renderTracks() {
        tracksList.removeAllViews()
        val ctx = this
        audioTracks.forEach { t ->
            val label = buildString {
                if (t.external) append("📦 ") else append("🎬 ")
                append(t.title.ifBlank { "Áudio ${t.id}" })
                if (t.lang.isNotBlank()) append("  [${t.lang}]")
            }
            val btn = Button(ctx)
            btn.text = label
            btn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            btn.setOnClickListener {
                trackFocusIndex = audioTracks.indexOf(t).coerceAtLeast(0)
                selectFocusedTrack()
            }
            tracksList.addView(btn)
        }
        tracksTitle.text = "🎵 ${audioTracks.size} faixa(s) — escolha a que tem o áudio (↑/↓ + OK)"
    }

    /** Aplica o destaque visual no item focado. */
    private fun applyTrackFocus() {
        for (i in 0 until tracksList.childCount) {
            val child = tracksList.getChildAt(i) as Button
            child.isFocusable = true
            child.requestFocus()
            // Pinta o focado
            child.setBackgroundColor(if (i == trackFocusIndex) 0xFFE94560.toInt() else 0x66000000)
            child.setTextColor(if (i == trackFocusIndex) 0xFFFFFFFF.toInt() else 0xFFCCCCCC.toInt())
        }
        (tracksList.getChildAt(trackFocusIndex) as? Button)?.let {
            it.requestFocus()
            it.setBackgroundColor(0xFFE94560.toInt())
            it.setTextColor(0xFFFFFFFF.toInt())
        }
    }

    /** Move o foco do overlay (cima/baixo). */
    private fun moveTrackFocus(delta: Int) {
        if (audioTracks.isEmpty()) return
        trackFocusIndex = (trackFocusIndex + delta + audioTracks.size) % audioTracks.size
        applyTrackFocus()
    }

    /** Seleciona a faixa focada (aplica o `aid` no mpv). */
    private fun selectFocusedTrack() {
        val t = audioTracks.getOrNull(trackFocusIndex) ?: return
        player?.selectAudioTrack(t.id)
        statusText.text = "Áudio → ${t.title.ifBlank { "faixa ${t.id}" }}${if (t.lang.isNotBlank()) " [${t.lang}]" else ""}"
        closeTracksOverlay()
    }

    /** Fecha o overlay de faixas. */
    private fun closeTracksOverlay() {
        tracksVisible = false
        tracksOverlay.visibility = View.GONE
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