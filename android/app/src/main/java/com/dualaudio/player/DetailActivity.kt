package com.dualaudio.player

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.bumptech.glide.Glide
import com.dualaudio.player.rivulet.RivuletClient
import com.dualaudio.player.rivulet.RivuletEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DetailActivity — detalhe do filme/série + player dual-áudio.
 *
 * Recebe via intent: imdbId (ex: tt1375666) e type (movie|series).
 * Mostra a meta (pôster, nome, ano) e o fluxo de tocar (par 4K + PT-BR)
 * com fallback automático, seleção de faixas e delay A/V.
 */
class DetailActivity : AppCompatActivity() {

    private val client = AddonClient()
    private val catalogClient = CatalogClient()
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
    private lateinit var metaHeader: LinearLayout
    private lateinit var metaPoster: ImageView
    private lateinit var metaName: TextView
    private lateinit var metaYear: TextView
    private lateinit var watchBtn: Button
    private lateinit var seekBack: Button
    private lateinit var seekFwd: Button
    private lateinit var pauseBtn: Button
    private lateinit var fullscreenBtn: Button
    private lateinit var controlsPanel: LinearLayout

    private var player: MpvPlayerView? = null
    private var currentPair: DualPair? = null
    private var candidatePairs: List<DualPair> = emptyList()
    private var currentDelay = 0.0
    private var audioTracks = listOf<AudioTrackInfo>()
    private var trackFocusIndex = 0
    private var tracksVisible = false
    private var streamsLoaded = false
    private var menusVisiveis = true        // controles visíveis
    private var emModoMenu = false          // foco nos botões do menu
    private var fullscreenAtivo = false

    private var imdbId = "tt1375666"
    private var type = "movie"
    private var pendingChosenPair: DualPair? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)

        imdbId = intent.getStringExtra("id") ?: "tt1375666"
        type = intent.getStringExtra("type") ?: "movie"

        // Par pré-escolhido na StreamsActivity (vídeo + áudio do usuário)
        val vIh = intent.getStringExtra("video_ih")?.takeIf { it.isNotBlank() }
        val aIh = intent.getStringExtra("audio_ih")?.takeIf { it.isNotBlank() }
        val vUrl = intent.getStringExtra("video_url")?.takeIf { it.isNotBlank() }
        val aUrl = intent.getStringExtra("audio_url")?.takeIf { it.isNotBlank() }
        val vSources = intent.getStringArrayListExtra("video_sources")?.toList().orEmpty()
        val aSources = intent.getStringArrayListExtra("audio_sources")?.toList().orEmpty()
        val vProxy = parseProxy(intent.getStringExtra("video_proxy"))
        val aProxy = parseProxy(intent.getStringExtra("audio_proxy"))
        pendingChosenPair = if ((vIh != null || vUrl != null) && (aIh != null || aUrl != null)) {
            val v = Stream(
                title = intent.getStringExtra("video_title") ?: "Vídeo",
                url = vUrl,
                infoHash = vIh,
                fileIdx = intent.getIntExtra("video_fileidx", 0),
                seeders = null,
                sizeBytes = null,
                behaviorHints = null,
                sources = vSources,
                proxyHeaders = vProxy,
            )
            val a = Stream(
                title = intent.getStringExtra("audio_title") ?: "Áudio",
                url = aUrl,
                infoHash = aIh,
                fileIdx = intent.getIntExtra("audio_fileidx", 0),
                seeders = null,
                sizeBytes = null,
                behaviorHints = null,
                sources = aSources,
                proxyHeaders = aProxy,
            )
            val vc = StreamClassified(v, "video4k", false, false, 0)
            val ac = StreamClassified(a, "audioOther", false, false, 0)
            DualPair(vc, ac)
        } else null

        surface = findViewById(R.id.player_surface)
        surface.isFocusable = true
        surface.isFocusableInTouchMode = false
        // Fullscreen verdadeiro: esconde status bar e navigation bar
        window.decorView.systemUiVisibility =
            (android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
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
        metaHeader = findViewById(R.id.meta_header)
        metaPoster = findViewById(R.id.meta_poster)
        metaName = findViewById(R.id.meta_name)
        metaYear = findViewById(R.id.meta_year)
        watchBtn = findViewById(R.id.watch_btn)
        seekBack = findViewById(R.id.seek_back)
        seekFwd = findViewById(R.id.seek_fwd)
        pauseBtn = findViewById(R.id.pause_btn)
        fullscreenBtn = findViewById(R.id.fullscreen_btn)
        controlsPanel = findViewById(R.id.controls)

        playBtn.setOnClickListener { startPlayback() }
        seekBack.setOnClickListener { player?.seek(-10.0); statusText.text = "⏪ Voltando 10s" }
        seekFwd.setOnClickListener { player?.seek(10.0); statusText.text = "10s ⏩ Avançando" }
        pauseBtn.setOnClickListener { togglePause() }
        delayMinus.setOnClickListener { adjustDelay(-0.5) }
        delayPlus.setOnClickListener { adjustDelay(0.5) }
        tracksBtn.setOnClickListener { showAudioTracks() }
        fullscreenBtn.setOnClickListener { toggleFullscreen() }
        watchBtn.setOnClickListener { loadAndPlay() }

        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) { stopPlayback() }
        })

        loadMeta()
    }

    private fun loadMeta() {
        scope.launch {
            val meta = withContext(Dispatchers.IO) { catalogClient.meta(this@DetailActivity, type, imdbId) }
            val chosPattern = pendingChosenPair
            if (meta != null) {
                metaHeader.visibility = View.VISIBLE
                metaName.text = meta.name
                metaYear.text = meta.year ?: ""
                if (meta.poster != null) {
                    Glide.with(metaPoster).load(meta.poster).fitCenter().into(metaPoster)
                }
                Log.i(tag, "meta carregado: ${meta.name} (${meta.year}) — id=$imdbId")
                if (chosPattern != null) {
                    // Par pré-escolhido na tela de streams → toca direto
                    metaHeader.visibility = View.GONE  // não deixa a capa por cima
                    controlsVisible(true)
                    candidatePairs = listOf(chosPattern)
                    startPlayback()
                    return@launch
                }
                // Foco inicial no botão ▶ (controle da TV)
                watchBtn.requestFocus()
            } else {
                Log.w(tag, "meta não encontrado para $imdbId")
                statusText.text = "Meta não encontrada — tocar mesmo assim?"
                controlsVisible(true)
                if (chosPattern != null) {
                    candidatePairs = listOf(chosPattern)
                    startPlayback()
                    return@launch
                }
            }
        }
    }

    /** Carrega os streams dos addons instalados e mostra o par sugerido. */
    private fun loadAndPlay() {
        watchBtn.isEnabled = false
        metaHeader.visibility = View.GONE
        statusText.text = "Buscando streams nos addons..."
        controlsVisible(true)
        scope.launch {
            val pairs = withContext(Dispatchers.IO) { findBestPairs() }
            if (pairs.isEmpty()) {
                statusText.text = "Nenhum par encontrado. Confira os addons."
                watchBtn.isEnabled = true
                return@launch
            }
            streamsLoaded = true
            candidatePairs = pairs
            currentPair = pairs.first()
            val pair = pairs.first()
            val delivery = if (pair.playable) "url" else "torrent (infoHash)"
            statusText.text = "Par sugerido — entrega: $delivery (${pairs.size} opções)"
            videoText.text = "VÍDEO: ${pair.video.stream.title.take(90)}"
            audioText.text = "ÁUDIO: ${pair.audio.stream.title.take(90)}"
            playBtn.isEnabled = true
            playBtn.isFocusable = true
            playBtn.isFocusableInTouchMode = true
            playBtn.requestFocus()
            Log.i(tag, "par sugerido pronto — foco no ▶ Tocar")
        }
    }

    private fun controlsVisible(show: Boolean) {
        controlsPanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) menusVisiveis = true else menusVisiveis = false
    }

    /** Busca os streams nos addons instalados e monta os pares. */
    private suspend fun findBestPairs(): List<DualPair> {
        val addons = AddonManager.getInstalled(this)
        val all = mutableListOf<StreamClassified>()
        for (addon in addons) {
            try {
                val streams = client.fetchStreams(addon, type, imdbId)
                if (streams.isNotEmpty()) Log.i(tag, "addon OK: $addon → ${streams.size} streams")
                all += streams
            } catch (e: Exception) {
                Log.w(tag, "addon falhou: $addon — ${e.message}")
            }
        }
        if (all.isEmpty()) return emptyList()
        Log.i(tag, "total coletado: ${all.size}")
        val seen = HashSet<String>()
        val unique = all.filter {
            val key = it.stream.infoHash ?: it.stream.url ?: it.stream.title
            seen.add(key)
        }
        val groups = unique.groupBy { it.group }
        Log.i(tag, "grupos: ${groups.mapValues { it.value.size }}")
        return client.bestPairs(groups, 8)
    }

    private fun startPlayback() {
        if (candidatePairs.isEmpty()) return
        playBtn.isEnabled = false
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

    private fun torrentUrl(s: Stream): String? {
        val ih = s.infoHash ?: return null
        return RivuletClient.streamUrlWithTrackers(ih, s.fileIdx, sourcesOf(s))
    }

    private fun sourcesOf(s: Stream): List<String>? {
        // Prioridade: sources no topo (BestCine) > behaviorHints.sources (Torrentio).
        if (!s.sources.isNullOrEmpty()) return s.sources
        return s.behaviorHints?.optJSONArray("sources")
            ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }
    }

    /** Converte o proxyHeaders serializado ("chave=valor\n...") de volta em mapa. */
    private fun parseProxy(raw: String?): Map<String, String>? {
        if (raw.isNullOrBlank()) return null
        val out = LinkedHashMap<String, String>()
        for (line in raw.split("\n")) {
            val eq = line.indexOf('=')
            if (eq > 0) {
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun playDirect(videoUrl: String, audioUrl: String) {
        // Nunca deixa a capa/meta por cima do vídeo
        metaHeader.visibility = View.GONE
        if (player == null) {
            player = MpvPlayerView(this, surface).also {
                it.onEnded = { runOnUiThread { statusText.text = "Fim da reprodução" } }
                // Estima a hora de término: hora atual + (duração - posição)
                it.onProgress = { pos, dur ->
                    runOnUiThread { updateEta(pos, dur) }
                }
            }
        }
        // Headers HTTP exigidos pelos servidores (proxyHeaders do Stremio).
        // Para o par, combina os headers do vídeo e do áudio (o mpv aplica
        // http-header-fields globalmente a todos os streams HTTP).
        val headers = LinkedHashMap<String, String>()
        val vp = currentPair?.video?.stream?.proxyHeaders
        val ap = currentPair?.audio?.stream?.proxyHeaders
        vp?.let { headers.putAll(it) }
        ap?.let { headers.putAll(it) }
        if (headers.isNotEmpty()) {
            Log.i(tag, "proxyHeaders aplicados: ${headers.keys.joinToString(", ")}")
        }
        statusText.text = "Tocando..."
        player?.play(videoUrl, audioUrl, currentDelay, headers)
        delayMinus.isEnabled = true
        delayPlus.isEnabled = true
        tracksBtn.isEnabled = true
        seekBack.isEnabled = true
        seekFwd.isEnabled = true
        pauseBtn.isEnabled = true
        fullscreenBtn.isEnabled = true
        controlsVisible(true)
    }

    /**
     * Estima a hora de término: hora atual + (duração - posição).
     * Ex: agora 02:14, filme de 1h → termina 03:14.
     */
    private fun updateEta(pos: Double, dur: Double?) {
        val d = dur ?: return
        if (pos < 0 || d <= 0) return
        val remaining = (d - pos).coerceAtLeast(0.0)
        val etaMillis = System.currentTimeMillis() + (remaining * 1000).toLong()
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = etaMillis }
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val m = cal.get(java.util.Calendar.MINUTE)
        val totalMin = (d / 60).toInt()
        val totalH = totalMin / 60
        val remainM = totalMin % 60
        // "⏱ 00:35:12 / 01:45:00 — termina às 03:14"
        val posTxt = formatClock(pos)
        val durTxt = formatClock(d)
        val etaTxt = "%02d:%02d".format(h, m)
        statusText.text = "⏱ $posTxt / $durTxt  •  termina às $etaTxt"
    }

    private fun formatClock(seconds: Double): String {
        val s = seconds.toInt().coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%02d:%02d:%02d".format(h, m, sec)
        else "%02d:%02d".format(m, sec)
    }

    /** Alterna play/pause e atualiza o botão. */
    private fun togglePause() {
        val p = player ?: return
        p.togglePause()
        p.isPaused { paused ->
            pauseBtn.text = if (paused) "▶ Retomar" else "⏸ Pausar"
            statusText.text = if (paused) "Pausado" else "Reproduzindo"
        }
    }

    private fun stopPlayback() {
        player?.destroy()
        player = null
        RivuletEngine.stop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        // Sobreposição de faixas: navegação própria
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

        // Estado PRÉ-playback (player ainda não criado): o usuário precisa
        // navegar até o botão ▶ (Assistir ou Tocar) e ativar com OK.
        if (player == null) {
            val target = if (playBtn.isEnabled) playBtn else watchBtn
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (playBtn.isEnabled) {
                        startPlayback(); return true
                    } else if (watchBtn.visibility == View.VISIBLE) {
                        watchBtn.performClick(); return true
                    }
                    return super.dispatchKeyEvent(event)
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (target.visibility == View.VISIBLE) {
                        target.requestFocus()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE ->
                    return super.dispatchKeyEvent(event) // sai do Detail
            }
        }

        if (player != null) {
            when {
                // ENTER/OK ativa o botão focado (janela de menu/fullscreen)
                !emModoMenu && !menusVisiveis &&
                    (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) -> {
                    showMenu(); return true
                }
                // Seta para baixo: mostra o menu e entra no modo botões
                !emModoMenu && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    showMenu(); focusFirstControl(); return true
                }
                // No modo menu: navega entre os botões, OK ativa, UP sai
                emModoMenu -> {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> { leaveMenu(); return true }
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { leaveMenu(); return true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            // deixa o sistema navegar o foco para baixo
                            return super.dispatchKeyEvent(event)
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> return controlLeft()
                        KeyEvent.KEYCODE_DPAD_RIGHT -> return controlRight()
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                            return super.dispatchKeyEvent(event) // ativa botão focado
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePause(); return true }
                        else -> return super.dispatchKeyEvent(event)
                    }
                }
                // Fora do menu: setas = seek, play/pause = pausa
                else -> {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> { player?.seek(-10.0); resetMenuTimer(); statusText.text = "⏪ Voltando 10s"; return true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { player?.seek(10.0); resetMenuTimer(); statusText.text = "10s ⏩ Avançando"; return true }
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { togglePause(); resetMenuTimer(); return true }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            // Sem botão focado: alterna o menu
                            if (menusVisiveis) hideMenu() else showMenu()
                            return true
                        }
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                            if (menusVisiveis) { hideMenu(); return true }
                            return super.dispatchKeyEvent(event) // sai do player
                        }
                        else -> return super.dispatchKeyEvent(event)
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- Menu do player / fullscreen -------------------------------

    /** Lista de botões do menu, em ordem de navegação esquerda→direita. */
    private val controlButtons: List<Button>
        get() = listOf(seekBack, pauseBtn, seekFwd, delayMinus, delayPlus, tracksBtn, fullscreenBtn)

    private var menuTimer: Runnable? = null

    /** Mostra o menu de controles (sem auto-foco). */
    private fun showMenu() {
        menusVisiveis = true
        controlsPanel.visibility = View.VISIBLE
        resetMenuTimer()
    }

    /** Esconde o menu (fullscreen). */
    private fun hideMenu() {
        menusVisiveis = false
        emModoMenu = false
        controlsPanel.visibility = View.GONE
        controlsPanel.clearFocus()
        menuTimer?.let { controlsPanel.removeCallbacks(it) }
        menuTimer = null
        surface.requestFocus()
    }

    /** Esconde o menu com auto-timer (fullscreen automático). */
    private fun resetMenuTimer() {
        menuTimer?.let { controlsPanel.removeCallbacks(it) }
        menuTimer = Runnable { hideMenu() }
        controlsPanel.postDelayed(menuTimer, 5_000)
    }

    /** Alterna fullscreen (esconde/mostra o menu). */
    private fun toggleFullscreen() {
        fullscreenAtivo = !fullscreenAtivo
        if (fullscreenAtivo) {
            hideMenu()
            statusText.text = "⛶ Tela cheia — aperte ↓ ou OK para o menu"
        } else {
            showMenu()
            statusText.text = "Menu visível"
        }
    }

    /** Foca o primeiro botão do menu e entra no modo navegação. */
    private fun focusFirstControl() {
        emModoMenu = true
        resetMenuTimer()
        val first = controlButtons.firstOrNull()
        first?.requestFocus()
    }

    /** Move o foco dentro do menu (esquerda/direita). */
    private fun moveControlFocus(delta: Int) {
        resetMenuTimer()
        val current = controlButtons.indexOfFirst { it.hasFocus() }
        val next = if (current < 0) 0 else (current + delta + controlButtons.size) % controlButtons.size
        controlButtons[next]?.requestFocus()
    }

    /** Seta esquerda no modo menu. */
    private fun controlLeft(): Boolean {
        moveControlFocus(-1); return true
    }

    /** Seta direita no modo menu. */
    private fun controlRight(): Boolean {
        moveControlFocus(1); return true
    }

    /** Sai do modo menu (volta ao modo seek/play). */
    private fun leaveMenu() {
        emModoMenu = false
        controlsPanel.clearFocus()
        surface.requestFocus()
        resetMenuTimer()
    }

    private fun showAudioTracks() {
        val p = player ?: return
        statusText.text = "Lendo faixas de áudio..."
        p.fetchAudioTracks { tracks ->
            audioTracks = tracks
            if (tracks.isEmpty()) {
                statusText.text = "Nenhuma faixa de áudio encontrada."
                return@fetchAudioTracks
            }
            trackFocusIndex = tracks.indexOfFirst { it.selected }.coerceAtLeast(0)
            renderTracks()
            tracksVisible = true
            tracksOverlay.visibility = View.VISIBLE
            applyTrackFocus()
        }
    }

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

    private fun applyTrackFocus() {
        for (i in 0 until tracksList.childCount) {
            val child = tracksList.getChildAt(i) as? Button ?: continue
            child.isFocusable = true
            child.setBackgroundColor(if (i == trackFocusIndex) 0xFFE94560.toInt() else 0x66000000)
            child.setTextColor(if (i == trackFocusIndex) 0xFFFFFFFF.toInt() else 0xFFCCCCCC.toInt())
        }
        (tracksList.getChildAt(trackFocusIndex) as? Button)?.let {
            it.requestFocus()
            it.setBackgroundColor(0xFFE94560.toInt())
            it.setTextColor(0xFFFFFFFF.toInt())
        }
    }

    private fun moveTrackFocus(delta: Int) {
        if (audioTracks.isEmpty()) return
        trackFocusIndex = (trackFocusIndex + delta + audioTracks.size) % audioTracks.size
        applyTrackFocus()
    }

    private fun selectFocusedTrack() {
        val t = audioTracks.getOrNull(trackFocusIndex) ?: return
        player?.selectAudioTrack(t.id)
        statusText.text = "Áudio → ${t.title.ifBlank { "faixa ${t.id}" }}${if (t.lang.isNotBlank()) " [${t.lang}]" else ""}"
        closeTracksOverlay()
    }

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