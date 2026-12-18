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
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.bumptech.glide.Glide
import com.dualaudio.player.rivulet.RivuletClient
import com.dualaudio.player.rivulet.RivuletEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingText: TextView
    private lateinit var progressBar: SeekBar
    private lateinit var posText: TextView
    private lateinit var durText: TextView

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

    /** Duração conhecida do vídeo (s) e posição atual, para a timeline. */
    private var durationSec = 0.0
    private var currentPosSec = 0.0

    /** Posição sendo pré-visualizada na timeline (null = seguindo o vídeo). */
    private var scrubPosSec: Double? = null

    private var loadingVisible = false

    /** true enquanto o mpv está sem dados (spinner não pode sumir no onProgress). */
    private var bufferingActive = false

    private var imdbId = "tt1375666"
    private var type = "movie"
    private var pendingChosenPair: DualPair? = null

    /**
     * Debug (adb): pula o teste de saúde e toca a URL crua recebida no intent.
     * Só vale em builds debug (app depurável) — em release é sempre ignorado.
     * Usado para diagnosticar como o mpv abre um link direto específico.
     */
    private var skipHealth = false

    /** Posição inicial para retomar (segundos) — "Continuar assistindo". */
    private var resumePositionSec = 0.0
    private var isResuming = false

    /** Nomes dos addons e da mídia (mostrados no player, vindos da StreamsActivity). */
    private var videoAddon = ""
    private var audioAddon = ""
    private var metaTitle = ""
    private var metaYearStr = ""
    private var metaPosterUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)

        imdbId = intent.getStringExtra("id") ?: "tt1375666"
        type = intent.getStringExtra("type") ?: "movie"
        skipHealth = intent.getBooleanExtra("skip_health", false) &&
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        resumePositionSec = intent.getDoubleExtra("resume_pos", 0.0)
        isResuming = resumePositionSec > 10.0
        videoAddon = intent.getStringExtra("video_addon") ?: ""
        audioAddon = intent.getStringExtra("audio_addon") ?: ""
        metaTitle = intent.getStringExtra("meta_title") ?: ""
        metaYearStr = intent.getStringExtra("meta_year") ?: ""
        metaPosterUrl = intent.getStringExtra("meta_poster") ?: ""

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
        // Pôster conhecido (vindo da Home/Streams) aparece antes do meta do addon.
        if (metaPosterUrl.isNotBlank()) {
            com.bumptech.glide.Glide.with(metaPoster)
                .load(metaPosterUrl)
                .centerCrop()
                .into(metaPoster)
        }
        metaName = findViewById(R.id.meta_name)
        metaYear = findViewById(R.id.meta_year)
        watchBtn = findViewById(R.id.watch_btn)
        seekBack = findViewById(R.id.seek_back)
        seekFwd = findViewById(R.id.seek_fwd)
        pauseBtn = findViewById(R.id.pause_btn)
        fullscreenBtn = findViewById(R.id.fullscreen_btn)
        controlsPanel = findViewById(R.id.controls)
        loadingOverlay = findViewById(R.id.loading_overlay)
        loadingText = findViewById(R.id.loading_text)
        progressBar = findViewById(R.id.player_progress)
        posText = findViewById(R.id.pos_text)
        durText = findViewById(R.id.dur_text)

        // Timeline: arrastar/escorregar (controle remoto com ponteiro, mouse ou
        // app de celular) também funciona; no D-pad usamos o dispatchKeyEvent.
        progressBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || durationSec <= 0) return
                val target = progress / 1000.0 * durationSec
                scrubPosSec = target
                posText.text = formatClock(target)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                if (durationSec > 0) scrubPosSec = currentPosSec
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                commitScrub()
            }
        })
        progressBar.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                resetMenuTimer()
                if (durationSec > 0) {
                    scrubPosSec = currentPosSec
                    statusText.text = "${formatClock(currentPosSec)} / ${formatClock(durationSec)}  ·  ←/→ move  ·  OK confirma"
                }
            } else {
                // Saiu da timeline sem confirmar → desfaz a pré-visualização.
                cancelScrub()
            }
        }

        playBtn.setOnClickListener { startPlayback() }
        seekBack.setOnClickListener { player?.seek(-10.0); statusText.text = "Voltando 10 s" }
        seekFwd.setOnClickListener { player?.seek(10.0); statusText.text = "Avançando 10 s" }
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
        showLoading("Carregando informações...")
        scope.launch {
            val meta = withContext(Dispatchers.IO) { catalogClient.meta(this@DetailActivity, type, imdbId) }
            val chosPattern = pendingChosenPair
            if (meta != null) {
                hideLoading()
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
                hideLoading()
                // Fallback: usa o nome passado da tela de streams (meta_title)
                intent.getStringExtra("meta_title")?.takeIf { it.isNotBlank() }?.let { t ->
                    metaName.text = t
                    metaHeader.visibility = View.VISIBLE
                }
                intent.getStringExtra("meta_year")?.takeIf { it.isNotBlank() }?.let { y ->
                    metaYear.text = y
                }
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
        showLoading("Buscando streams nos addons...")
        controlsVisible(true)
        scope.launch {
            val pairs = withContext(Dispatchers.IO) { findBestPairs() }
            if (pairs.isEmpty()) {
                hideLoading()
                statusText.text = "Nenhum par encontrado. Confira os addons."
                watchBtn.isEnabled = true
                return@launch
            }
            hideLoading()
            streamsLoaded = true
            candidatePairs = pairs
            currentPair = pairs.first()
            val pair = pairs.first()
            val delivery = if (pair.playable) "url" else "torrent (infoHash)"
            statusText.text = "Par sugerido — entrega: $delivery (${pairs.size} opções)"
            videoText.text = "VÍDEO  ·  ${UiText.clean(pair.video.stream.title).take(90)}"
            audioText.text = "ÁUDIO  ·  ${UiText.clean(pair.audio.stream.title).take(90)}"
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
        showLoading("Conectando às fontes...")
        val needsTorrent = candidatePairs.any { it.video.stream.isTorrent || it.audio.stream.isTorrent }
        // Se nenhum lado precisa de torrent, não sobe o motor (mais rápido,
        // menos RAM). URL direta → toca direto com verificação.
        if (needsTorrent) {
            if (!RivuletEngine.isStarted) {
                statusText.text = "Subindo motor de streaming (rivulet-engine)..."
                loadingText.text = "Subindo motor de streaming..."
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { RivuletEngine.start(applicationContext) }
                    if (!ok) {
                        runOnUiThread {
                            hideLoading()
                            statusText.text = "Falha ao iniciar o motor de streaming."
                            playBtn.isEnabled = true
                        }
                        return@launch
                    }
                    tryNextPair(0)
                }
                return
            }
        }
        tryNextPair(0)
    }

    private fun tryNextPair(index: Int) {
        val pair = candidatePairs.getOrNull(index) ?: run {
            runOnUiThread {
                hideLoading()
                statusText.text = "Nenhum par conectou (todos sem peers). Tente de novo."
                playBtn.isEnabled = true
            }
            return
        }
        val video = pair.video.stream
        val audio = pair.audio.stream
        currentPair = pair

        runOnUiThread {
            statusText.text = "Tentando par ${index + 1}/${candidatePairs.size} — conectando às fontes..."
            loadingText.text = "Conectando às fontes... (par ${index + 1}/${candidatePairs.size})"
            showLoading(loadingText.text.toString())
            videoText.text = describeSide("VÍDEO", video, videoAddon)
            audioText.text = describeSide("ÁUDIO", audio, audioAddon)
        }

        scope.launch {
            // Verifica os DOIS lados EM PARALELO: em torrent cada checagem pode
            // levar dezenas de segundos (metadata/peers). Sequencial dobrava o
            // tempo até começar a tocar.
            val urls: Pair<String, String>? = withContext(Dispatchers.IO) {
                coroutineScope {
                    if (skipHealth) {
                        // Debug (adb): toca a URL crua sem teste de saúde. Usado
                        // para diagnosticar exatamente o que o mpv faz ao abrir
                        // um link direto (o teste de saúde poderia mascarar).
                        val vUrl = video.url ?: torrentUrl(video)
                        val aUrl = audio.url ?: torrentUrl(audio)
                        return@coroutineScope if (vUrl != null && aUrl != null) vUrl to aUrl else null
                    }
                    val vHealthD = async {
                        when {
                            video.url != null -> RivuletClient.healthOfUrl(video.url, video.proxyHeaders, 10_000)
                            else -> RivuletClient.healthOfTorrent(
                                video.infoHash!!, video.fileIdx, sourcesOf(video),
                                timeoutMs = 35_000, requireMetadata = true,
                            )
                        }
                    }
                    val aHealthD = async {
                        when {
                            audio.url != null -> RivuletClient.healthOfUrl(audio.url, audio.proxyHeaders, 10_000)
                            else -> RivuletClient.healthOfTorrent(
                                audio.infoHash!!, audio.fileIdx, sourcesOf(audio),
                                timeoutMs = 35_000, requireMetadata = true,
                            )
                        }
                    }
                    val vHealth = vHealthD.await()
                    val aHealth = aHealthD.await()
                    if (!(vHealth.isUsableForPlayback() && aHealth.isUsableForPlayback())) {
                        Log.w(tag, "saúde reprovada — vídeo: ${vHealth.status} | áudio: ${aHealth.status}")
                        null
                    } else {
                        // Para torrents, a URL é montada DEPOIS da verificação:
                        // agora o metadata existe e dá para escolher o arquivo de
                        // vídeo real (o BestCine manda fileIdx=0 até quando o
                        // índice 0 não é o vídeo — ex: .nfo/sample). PRECISA ser
                        // aqui no IO: a resolução consulta /stats.json do engine.
                        //
                        // Para links diretos, usamos a URL FINAL do redirect
                        // (BestCine /r/<token>/video.mp4 → 307 → http://cdn...):
                        // o mpv não lida bem com a cadeia https→http e o token
                        // já vem validado pela checagem.
                        val vUrl = video.url?.let { vHealth.finalUrl.ifBlank { it } } ?: torrentUrl(video)
                        val aUrl = audio.url?.let { aHealth.finalUrl.ifBlank { it } } ?: torrentUrl(audio)
                        if (vUrl == null || aUrl == null) return@coroutineScope null
                        // "Esquenta" best-effort até o engine servir bytes.
                        //
                        // Par MISTO (um lado URL direta, outro torrent): exigimos
                        // os dois prontos, porque sem bytes o `audio-add` do mpv
                        // falha e a TV fica sem o áudio PT-BR (motivo original
                        // do warmUp).
                        //
                        // Par P2P+P2P: o `healthOfTorrent` JÁ garantiu metadata +
                        // peers — o warmUp aqui é só uma pré-busca. Peças grandes
                        // (8-16 MiB) podem levar mais que o timeout para o
                        // PRIMEIRO offset ficar completo mesmo com swarm bom
                        // (visto: 4K com 257 seeders reprovado). Não reprovamos
                        // mais o par por isso: o mpv abre com o spinner de
                        // carregamento e o engine baixa enquanto toca.
                        val mixed = (video.url != null) != (audio.url != null)
                        val warmTimeout = if (mixed) 35_000L else 20_000L
                        val vWarmD = async { video.url != null || RivuletClient.warmUpUrl(vUrl, warmTimeout) }
                        val aWarmD = async { audio.url != null || RivuletClient.warmUpUrl(aUrl, warmTimeout) }
                        val vWarm = vWarmD.await()
                        val aWarm = aWarmD.await()
                        val warmed = if (mixed) (vWarm && aWarm) else true
                        if (warmed) vUrl to aUrl else null
                    }
                }
            }
            if (urls == null) {
                Log.w(tag, "par $index reprovado (saúde sem peers ou sem URL tocável) — tentando próximo")
                tryNextPair(index + 1)
                return@launch
            }
            runOnUiThread {
                statusText.text = "Tocando (vídeo + áudio de fontes diferentes)..."
                playDirect(urls.first, urls.second)
            }
        }
    }

    /**
     * O teste de saúde manda um GET mínimo só para decidir o par. Para link
     * DIRETO, timeout é inconclusivo (CDN lento): vale tentar tocar. Para
     * torrent, o teste já olha peers/metadata — `soft` não existe e continua
     * reprovando.
     */
    private fun RivuletClient.HealthResult.isUsableForPlayback(): Boolean =
        ok || (kind == "url" && soft)

    private fun torrentUrl(s: Stream): String? {
        val ih = s.infoHash ?: return null
        // Agora que o metadata pode existir, resolve o índice do ARQUIVO DE
        // VÍDEO de verdade (BestCine manda 0 para quase tudo).
        val idx = RivuletClient.resolveVideoFileIdx(ih, s.fileIdx)
        return RivuletClient.streamUrlWithTrackers(ih, idx, sourcesOf(s))
    }

    /**
     * Descrição amigável de um lado do par para o player:
     * "VÍDEO · Torrentio · You Can See Everything (2026) — Clayface.2026...mkv"
     */
    private fun describeSide(icon: String, s: Stream, addon: String): String {
        val cleanTitle = UiText.clean(s.title).take(45)
        val movieCtx = if (metaTitle.isNotBlank()) {
            val year = if (metaYearStr.isNotBlank()) " ($metaYearStr)" else ""
            "$metaTitle$year — "
        } else ""
        val addonTxt = if (addon.isNotBlank()) "$addon · " else ""
        return "$icon  ·  $addonTxt$movieCtx$cleanTitle"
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
        // Aceita \n (formato normal) e | (formato usado em testes via adb).
        for (line in raw.split("\n", "|")) {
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
                it.onEnded = {
                    runOnUiThread {
                        hideLoading()
                        // Mostra o menu para o usuário ver o fim e poder voltar
                        // pela timeline (sem timer: fica até uma tecla).
                        controlsVisible(true)
                        statusText.text = "Fim da reprodução"
                    }
                }
                // Estima a hora de término: hora atual + (duração - posição)
                it.onProgress = { pos, dur ->
                    runOnUiThread {
                        updateEta(pos, dur)
                        updateProgressUi(pos, dur)
                    }
                    // Salva posição no histórico (para "Continuar assistindo")
                    if (pos > 0) {
                        updateHistoryPosition(pos, dur)
                    }
                }
                // Spinner durante o buffering (primeiro frame ou underrun).
                it.onBuffering = { buffering ->
                    runOnUiThread {
                        bufferingActive = buffering
                        if (buffering) {
                            if (!loadingVisible) showLoading("Carregando...")
                        } else if (currentPosSec > 0) {
                            hideLoading()
                        }
                    }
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
        statusText.text = if (isResuming) "Retomando de ${formatClock(resumePositionSec)}..." else "Tocando..."
        // Nova reprodução: zera a timeline (a duração chega no primeiro
        // onProgress, e só então a barra é habilitada).
        durationSec = 0.0
        currentPosSec = 0.0
        scrubPosSec = null
        progressBar.progress = 0
        progressBar.secondaryProgress = 0
        progressBar.isEnabled = false
        posText.text = "00:00"
        durText.text = "--:--"
        showLoading(if (isResuming) "Retomando..." else "Carregando vídeo...")
        player?.play(videoUrl, audioUrl, currentDelay, headers, verbose = skipHealth)
        startStatsPolling()
        if (isResuming) {
            // Retoma da posição salva (após o FileLoaded — o mpv seek fica pronto
            // assim que o vídeo carregar; chamamos com delay pequeno).
            player?.seekTo(resumePositionSec)
        }
        recordHistoryTouch()
        delayMinus.isEnabled = true
        delayPlus.isEnabled = true
        tracksBtn.isEnabled = true
        seekBack.isEnabled = true
        seekFwd.isEnabled = true
        pauseBtn.isEnabled = true
        fullscreenBtn.isEnabled = true
        controlsVisible(true)
    }

    /** Registra o item no histórico ("Continuar assistindo"). */
    private fun recordHistoryTouch() {
        try {
            val saved = HistoryManager.getRecent(this).firstOrNull { it.id == imdbId }
            HistoryManager.touch(
                this,
                HistoryManager.HistoryItem(
                    id = imdbId,
                    type = type,
                    name = metaName.text.toString().ifBlank { saved?.name ?: "Vídeo" },
                    poster = metaPosterUrl.ifBlank { null } ?: saved?.poster,
                    year = metaYearStr.ifBlank { null } ?: saved?.year,
                    lastPositionSec = resumePositionSec,
                    durationSec = null,
                )
            )
        } catch (e: Exception) {
            Log.w(tag, "history touch falhou: ${e.message}")
        }
    }

    /** Salva a posição atual periodicamente (a cada ~10s de reprodução). */
    private var lastHistorySave = 0.0
    private fun updateHistoryPosition(pos: Double, dur: Double?) {
        if (pos - lastHistorySave < 10.0) return
        lastHistorySave = pos
        try {
            HistoryManager.updatePosition(this, imdbId, pos, dur)
        } catch (e: Exception) {
            Log.w(tag, "history pos falhou: ${e.message}")
        }
    }

    /**
     * Estima a hora de término: hora atual + (duração - posição).
     * Ex: agora 02:14, filme de 1h → termina 03:14.
     */
    private fun updateEta(pos: Double, dur: Double?) {
        // Enquanto o usuário pré-visualiza na timeline, o texto dela manda.
        if (scrubPosSec != null) return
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
        // "00:35:12 / 01:45:00  ·  termina às 03:14"
        val posTxt = formatClock(pos)
        val durTxt = formatClock(d)
        val etaTxt = "%02d:%02d".format(h, m)
        statusText.text = "$posTxt / $durTxt  ·  termina às $etaTxt"
    }

    // ---- Timeline (barra de progresso) -----------------------------

    /** Atualiza a barra e os tempos; ignora enquanto o usuário pré-visualiza. */
    private fun updateProgressUi(pos: Double, dur: Double?) {
        currentPosSec = pos
        if (dur != null && dur > 0) durationSec = dur
        if (pos > 0 && !bufferingActive) hideLoading()
        if (durationSec > 0 && !progressBar.isEnabled) {
            progressBar.isEnabled = true
            durText.text = formatClock(durationSec)
        }
        if (scrubPosSec != null) return  // usuário está escolhendo a posição
        if (durationSec > 0) {
            progressBar.progress =
                ((pos / durationSec) * 1000).toInt().coerceIn(0, 1000)
        }
        posText.text = formatClock(pos)
    }

    /** Inicia a pré-visualização a partir da posição atual. */
    private fun beginScrubIfNeeded(): Boolean {
        if (player == null || durationSec <= 0) {
            statusText.text = "Aguardando a duração do vídeo..."
            return false
        }
        if (scrubPosSec == null) scrubPosSec = currentPosSec
        return true
    }

    /** Move a pré-visualização na timeline (←/→). */
    private fun scrubBy(deltaSec: Double) {
        if (!beginScrubIfNeeded()) return
        val dur = durationSec
        val base = scrubPosSec ?: currentPosSec
        val target = (base + deltaSec).coerceIn(0.0, dur)
        scrubPosSec = target
        progressBar.progress = ((target / dur) * 1000).toInt().coerceIn(0, 1000)
        posText.text = formatClock(target)
        statusText.text = "${formatClock(target)} / ${formatClock(dur)}  ·  OK confirma  ·  ↑ sai"
        resetMenuTimer()
    }

    /** Confirma o seek da pré-visualização (OK na timeline). */
    private fun commitScrub() {
        val target = scrubPosSec
        scrubPosSec = null
        if (target == null) return
        player?.seekTo(target)
        showLoading("Buscando ${formatClock(target)}")
        statusText.text = "Indo para ${formatClock(target)}..."
        resetMenuTimer()
    }

    /** Desfaz a pré-visualização (saiu da timeline sem confirmar). */
    private fun cancelScrub() {
        if (scrubPosSec == null) return
        scrubPosSec = null
        posText.text = formatClock(currentPosSec)
        if (durationSec > 0) {
            progressBar.progress =
                ((currentPosSec / durationSec) * 1000).toInt().coerceIn(0, 1000)
        }
    }

    // ---- Spinner de carregamento ------------------------------------

    /** Mostra o spinner com uma mensagem (mantém se já visível). */
    private fun showLoading(message: String) {
        loadingVisible = true
        loadingText.text = message
        loadingOverlay.visibility = View.VISIBLE
    }

    /** Esconde o spinner. */
    private fun hideLoading() {
        if (!loadingVisible && loadingOverlay.visibility != View.VISIBLE) return
        loadingVisible = false
        loadingOverlay.visibility = View.GONE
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
            setPauseUi(paused)
            statusText.text = if (paused) "Pausado" else "Reproduzindo"
        }
    }

    /** Texto + ícone do botão de pausa. */
    private fun setPauseUi(paused: Boolean) {
        pauseBtn.setText(if (paused) "Retomar" else "Pausar")
        pauseBtn.setCompoundDrawablesWithIntrinsicBounds(
            if (paused) R.drawable.ic_play else R.drawable.ic_pause, 0, 0, 0
        )
        pauseBtn.compoundDrawableTintList = getColorStateList(R.color.button_text)
    }

    /**
     * Loga a saúde do download a cada ~5s enquanto toca (diagnóstico).
     * Confirma na prática se o engine está entregando acima do antigo teto de
     * 3.5 MiB/s e quantos peers/swarm cada lado (vídeo e áudio) tem.
     * Formato: `STREAM STATS — 🎬 12.34 MB/s peers=18 swarm=210 | 🎵 ...`.
     */
    private var statsJob: kotlinx.coroutines.Job? = null
    private fun startStatsPolling() {
        statsJob?.cancel()
        val vIh = currentPair?.video?.stream?.infoHash
        val aIh = currentPair?.audio?.stream?.infoHash
        if (vIh == null && aIh == null) return
        statsJob = scope.launch {
            while (player != null) {
                val line = withContext(Dispatchers.IO) {
                    fun fmt(ih: String?): String {
                        if (ih == null) return "URL direta"
                        val st = RivuletClient.stats(ih) ?: return "sem stats"
                        val mbps = st.optDouble("downloadSpeed", 0.0) / 1024.0 / 1024.0
                        return "%.2f MB/s peers=%d swarm=%d".format(
                            mbps, st.optInt("peers", 0), st.optInt("swarmSize", 0)
                        )
                    }
                    "VÍDEO ${fmt(vIh)}  |  ÁUDIO ${fmt(aIh)}"
                }
                Log.i(tag, "STREAM STATS — $line")
                kotlinx.coroutines.delay(5_000)
            }
        }
    }

    private fun stopPlayback() {
        statsJob?.cancel()
        statsJob = null
        hideLoading()
        bufferingActive = false
        scrubPosSec = null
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
                // No modo menu: navega entre timeline e botões, OK ativa, UP sai
                emModoMenu -> {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            // Linha 2 → linha 1; botões → timeline; timeline → sai.
                            when {
                                progressBar.hasFocus() -> leaveMenu()
                                (currentFocus?.tag as? String) == "row2" -> pauseBtn.requestFocus()
                                progressBar.isShown && progressBar.isEnabled ->
                                    progressBar.requestFocus()
                                else -> leaveMenu()
                            }
                            resetMenuTimer()
                            return true
                        }
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { leaveMenu(); return true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            when {
                                progressBar.hasFocus() -> seekBack.requestFocus()
                                (currentFocus?.tag as? String) == "row1" ->
                                    delayMinus.requestFocus()
                            }
                            resetMenuTimer()
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT ->
                            if (progressBar.hasFocus()) { scrubBy(-10.0); return true } else return controlLeft()
                        KeyEvent.KEYCODE_DPAD_RIGHT ->
                            if (progressBar.hasFocus()) { scrubBy(10.0); return true } else return controlRight()
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (progressBar.hasFocus()) { commitScrub(); return true }
                            return super.dispatchKeyEvent(event) // ativa botão focado
                        }
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePause(); return true }
                        else -> return super.dispatchKeyEvent(event)
                    }
                }
                // Fora do menu: setas = seek, play/pause = pausa
                else -> {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            // Mostra o painel (com a timeline atualizada) ao buscar.
                            if (!menusVisiveis) showMenu()
                            player?.seek(-10.0); resetMenuTimer(); statusText.text = "Voltando 10 s"; return true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (!menusVisiveis) showMenu()
                            player?.seek(10.0); resetMenuTimer(); statusText.text = "Avançando 10 s"; return true
                        }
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
            statusText.text = "Tela cheia — pressione ↓ ou OK para o menu"
        } else {
            showMenu()
            statusText.text = "Menu visível"
        }
    }

    /** Foca a timeline (ou o primeiro botão) e entra no modo navegação. */
    private fun focusFirstControl() {
        emModoMenu = true
        resetMenuTimer()
        val target = if (progressBar.isEnabled) progressBar else controlButtons.firstOrNull()
        target?.requestFocus()
    }

    /** Move o foco dentro da MESMA linha de botões (esquerda/direita). */
    private fun moveInRow(direction: Int): Boolean {
        resetMenuTimer()
        val tag = currentFocus?.tag as? String ?: return true
        val row = controlButtons.filter { it.tag == tag }
        val idx = row.indexOfFirst { it.hasFocus() }
        if (idx < 0) return true
        row[(idx + direction).coerceIn(0, row.size - 1)].requestFocus()
        return true
    }

    /** Seta esquerda no modo menu. */
    private fun controlLeft(): Boolean = moveInRow(-1)

    /** Seta direita no modo menu. */
    private fun controlRight(): Boolean = moveInRow(1)

    /** Sai do modo menu (volta ao modo seek/play). */
    private fun leaveMenu() {
        emModoMenu = false
        cancelScrub()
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
        val pad = (18 * resources.displayMetrics.density).toInt()
        audioTracks.forEach { t ->
            val label = buildString {
                if (t.external) append("Externa  ·  ")
                append(t.title.ifBlank { "Áudio ${t.id}" })
                if (t.lang.isNotBlank()) append("  ·  ${t.lang}")
            }
            val btn = Button(ctx)
            btn.text = label
            btn.isAllCaps = false
            btn.setTextSize(14f)
            btn.setTextColor(getColorStateList(R.color.button_text))
            btn.background = getDrawable(R.drawable.bg_button)
            btn.minHeight = (44 * resources.displayMetrics.density).toInt()
            btn.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            btn.setPadding(pad, pad / 2, pad, pad / 2)
            btn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * resources.displayMetrics.density).toInt() }
            btn.setOnClickListener {
                trackFocusIndex = audioTracks.indexOf(t).coerceAtLeast(0)
                selectFocusedTrack()
            }
            tracksList.addView(btn)
        }
        tracksTitle.text = "${audioTracks.size} faixa(s) de áudio"
    }

    private fun applyTrackFocus() {
        for (i in 0 until tracksList.childCount) {
            val child = tracksList.getChildAt(i) as? Button ?: continue
            child.isFocusable = true
            child.isSelected = i == trackFocusIndex
        }
        (tracksList.getChildAt(trackFocusIndex) as? Button)?.requestFocus()
    }

    private fun moveTrackFocus(delta: Int) {
        if (audioTracks.isEmpty()) return
        trackFocusIndex = (trackFocusIndex + delta + audioTracks.size) % audioTracks.size
        applyTrackFocus()
    }

    private fun selectFocusedTrack() {
        val t = audioTracks.getOrNull(trackFocusIndex) ?: return
        player?.selectAudioTrack(t.id)
        statusText.text = "Áudio: ${t.title.ifBlank { "faixa ${t.id}" }}${if (t.lang.isNotBlank()) " · ${t.lang}" else ""}"
        closeTracksOverlay()
    }

    private fun closeTracksOverlay() {
        tracksVisible = false
        tracksOverlay.visibility = View.GONE
    }

    private fun adjustDelay(delta: Double) {
        currentDelay = (currentDelay + delta).let { kotlin.math.round(it * 20) / 20.0 }
        player?.setAudioDelay(currentDelay)
        val text = "%.1f s".format(currentDelay)
        statusText.text = "Sincronia do áudio: $text  ·  ←/→ ajusta"
        delayText.text = text
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}