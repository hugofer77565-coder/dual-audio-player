package com.dualaudio.player

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.dualaudio.player.rivulet.RivuletClient
import com.dualaudio.player.rivulet.RivuletEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * StreamsActivity — escolha de streams em FLUXO GUIADO (vídeo → áudio → iniciar),
 * estilo Stremio mas com navegação progressiva feita para o controle da TV:
 *
 *  1. O usuário ESCOLHE O VÍDEO primeiro (lista de streams).
 *  2. Ao marcar um stream como VÍDEO, a UI passa automaticamente para a etapa
 *     de escolha do ÁUDIO (mesma lista, outro papel).
 *  3. "← Voltar" na etapa de áudio volta para a escolha de vídeo.
 *  4. Ao marcar o ÁUDIO, aparece o botão "▶ Iniciar" (reproduzir o par).
 *  5. "← Voltar" na etapa final volta para a escolha de áudio.
 *
 * Os streams vêm agrupados por addon (como o Stremio) e ordenados do melhor
 * para o pior (ordem Stremio: 4K > 1080p > 720p > resto, seeders, menor tamanho).
 */
class StreamsActivity : AppCompatActivity() {

    private val client = AddonClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "Streams"

    private lateinit var streamsRc: RecyclerView
    private lateinit var filterRc: RecyclerView
    private lateinit var titleText: TextView
    private lateinit var mediaBanner: View
    private lateinit var mediaTitleText: TextView
    private lateinit var mediaYearText: TextView
    private lateinit var mediaPoster: android.widget.ImageView
    private lateinit var stepText: TextView
    private lateinit var loadingBar: View
    private lateinit var loadingText: TextView
    private lateinit var pickedVideo: TextView
    private lateinit var pickedAudio: TextView
    private lateinit var playBtn: Button
    private lateinit var selectionPanel: View
    private lateinit var backBtn: Button

    private var imdbId = ""
    private var type = "movie"
    private var contextTitle: String? = null

    /** Info da mídia (nome/ano/pôster) — mostrada em destaque no topo. */
    private var metaTitle: String? = null
    private var metaYear: String? = null
    private var metaPoster: String? = null

    /** Posição para retomar (vinda do "Continuar assistindo" da Home). */
    private var resumePos = 0.0

    // Linhas da lista: cabeçalhos de addon + streams (ordem Stremio por addon)
    private val rows = mutableListOf<Row>()

    // Filtro por addon ("todos" + cada addon com streams)
    private val filterItems = mutableListOf<String>()  // "Todos" + friendly names
    private var activeFilter = "Todos"                  // addon filtrado atual

    // Resultado do teste de saúde por linha (chave: o próprio StreamEntry).
    // O adapter mostra no lugar do botão 🩺 (o usuário pediu: resultado NA linha).
    private val healthResults = mutableMapOf<StreamEntry, String>()

    /** Linha de stream atualmente FOCADA (para navegação de teste na TV). */
    private var focusedRow: StreamEntry? = null

    // Etapa do fluxo guiado
    private var step = STEP_VIDEO
    private var selectedVideo: StreamClassified? = null
    private var selectedAudio: StreamClassified? = null

    // Flag: o usuário escolheu vídeo e está na etapa de áudio
    private var videoChosen = false

    private lateinit var adapter: StreamAdapter
    private lateinit var filterAdapter: AddonFilterAdapter

    companion object {
        private const val STEP_VIDEO = 0
        private const val STEP_AUDIO = 1
        private const val STEP_READY = 2
        private const val TYPE_HEADER = 0
        private const val TYPE_STREAM = 1
        private const val TYPE_LOADING = 2
        private const val FILTER_ALL = "Todos"
    }

    /** Uma linha da lista: cabeçalho de addon, stream, ou addon ainda carregando. */
    sealed class Row {
        data class Header(val addon: String, val count: Int) : Row()
        data class Item(val entry: StreamEntry) : Row()
        data class Loading(val addon: String) : Row()
    }

    /** Um stream na lista, com o nome do addon de origem. */
    data class StreamEntry(val addon: String, val addonBase: String, val stream: StreamClassified)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_streams)

        imdbId = intent.getStringExtra("id") ?: ""
        type = intent.getStringExtra("type") ?: "movie"
        resumePos = intent.getDoubleExtra("resume_pos", 0.0)
        // Info da mídia (nome/ano/pôster) para mostrar em destaque
        metaTitle = intent.getStringExtra("meta_title")?.takeIf { it.isNotBlank() }
        metaYear = intent.getStringExtra("meta_year")?.takeIf { it.isNotBlank() }
        metaPoster = intent.getStringExtra("meta_poster")?.takeIf { it.isNotBlank() }
        titleText = findViewById(R.id.streams_title)
        // Inicializa cedo: o refreshTitle() (chamado no banner abaixo) usa o
        // loadingBar para decidir a mensagem de "carregando"/"nenhum stream".
        loadingBar = findViewById(R.id.loading_bar)
        loadingText = findViewById(R.id.loading_text)
        // Contexto opcional (ex: "Squid Game S01E01" vindo da EpisodesActivity)
        contextTitle = intent.getStringExtra("context_title")

        // Banner da mídia: mostra SEMPRE o nome do filme/série (o que o usuário quer saber)
        mediaBanner = findViewById(R.id.media_banner)
        mediaTitleText = findViewById(R.id.media_title)
        mediaYearText = findViewById(R.id.media_year)
        mediaPoster = findViewById(R.id.media_poster)
        if (!metaPoster.isNullOrBlank()) {
            com.bumptech.glide.Glide.with(mediaPoster)
                .load(metaPoster)
                .centerCrop()
                .placeholder(R.drawable.bg_poster_fallback)
                .error(R.drawable.bg_poster_fallback)
                .into(mediaPoster)
        }
        val shownTitle = contextTitle?.let { ctx ->
            // Episódio: "Squid Game · S1E1" — já vem do EpisodesActivity
            if (metaTitle == null) ctx else "${metaTitle!!} · ${ctx.substringAfter(metaTitle!! + " ·")}"
        } ?: metaTitle
        mediaTitleText.text = shownTitle?.let { UiText.clean(it) } ?: titleText.text
        if (metaYear != null) {
            mediaYearText.text = metaYear
            mediaYearText.visibility = View.VISIBLE
        } else {
            mediaYearText.visibility = View.GONE
        }
        mediaBanner.visibility = View.VISIBLE
        refreshTitle()

        stepText = findViewById(R.id.step_text)
        pickedVideo = findViewById(R.id.picked_video)
        pickedAudio = findViewById(R.id.picked_audio)
        playBtn = findViewById(R.id.streams_play_btn)
        selectionPanel = findViewById(R.id.streams_selection_panel)
        backBtn = findViewById(R.id.streams_back)

        streamsRc = findViewById(R.id.streams_rc)
        streamsRc.layoutManager = LinearLayoutManager(this)
        adapter = StreamAdapter { markSelected(it) }
        streamsRc.adapter = adapter

        // Barra de filtro de addons (chips horizontais, estilo TV)
        filterRc = findViewById(R.id.addons_filter_rc)
        filterRc.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        filterAdapter = AddonFilterAdapter { onFilterSelected(it) }
        filterRc.adapter = filterAdapter

        playBtn.setOnClickListener { startWithSelection() }
        backBtn.setOnClickListener { onBack() }

        loadStreams()
    }

    /** Botão voltar comporta-se por etapa: READY→ÁUDIO→VÍDEO→sai. */
    private fun onBack() {
        when (step) {
            STEP_AUDIO -> { step = STEP_VIDEO; videoChosen = false; refreshUi(); }
            STEP_READY -> { step = STEP_AUDIO; refreshUi(); }
            else -> finish()
        }
    }

    private fun loadStreams() {
        // Estado inicial: nenhum addon carregado ainda — mostra LOADING
        allByAddon.clear()
        finishedAddons.clear()
        rows.clear()
        pendingAddons = AddonManager.getInstalled(this)
        loadingBar.visibility = View.VISIBLE
        loadingText.text = "Buscando fontes nos addons (${pendingAddons.size})..."
        // Linhas de "carregando" para cada addon (vão sumindo/substituídas)
        buildLoadingRows(pendingAddons)
        adapter.notifyDataSetChanged()
        filterAdapter.notifyDataSetChanged()
        refreshTitle()

        // Busca em background (IO); publica cada resultado na Main thread.
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                fetchAllByAddonIncremental(onAddonDone = { map ->
                    withContext(Dispatchers.Main) {
                        publishAddonResult(map)
                    }
                })
            }
            // Fim: fecha a barra de loading e monta a lista final
            withContext(Dispatchers.Main) {
                loadingBar.visibility = View.GONE
                allByAddon = result
                buildFilterItems(result)
                buildRows(result, activeFilter)
                adapter.notifyDataSetChanged()
                filterAdapter.notifyDataSetChanged()
                refreshTitle()
                // Foco inicial: no chip do addon ativo (para o usuário poder trocar a fonte)
                focusFilter(activeFilter)
            }
        }
    }

    /** Publica (na UI thread) o estado após mais um addon terminar. */
    private fun publishAddonResult(map: Map<String, List<StreamClassified>>) {
        allByAddon = LinkedHashMap(map)
        rebuildIncrementalRows(map)
        adapter.notifyDataSetChanged()
        filterAdapter.notifyDataSetChanged()
        val done = finishedAddons.size
        val total = pendingAddons.size
        loadingText.text = "Buscando fontes nos addons ($done/$total)..."
        refreshTitle()
    }

    /** Linhas provisórias de "carregando" — uma por addon instalado. */
    private fun buildLoadingRows(addons: List<String>) {
        rows.clear()
        for (addon in addons) {
            rows.add(Row.Loading(friendlyName(addon)))
        }
    }

    private var allByAddon = LinkedHashMap<String, List<StreamClassified>>()
    private var pendingAddons = emptyList<String>()

    /** Addons que JÁ terminaram de buscar (com ou sem streams). */
    private val finishedAddons = mutableSetOf<String>()

    private fun buildFilterItems(byAddon: Map<String, List<StreamClassified>>) {
        filterItems.clear()
        filterItems.add(FILTER_ALL)
        for (addon in byAddon.keys) {
            val label = friendlyName(addon)
            if (label !in filterItems) filterItems.add(label)
        }
    }

    private fun onFilterSelected(label: String) {
        activeFilter = label
        buildRows(allByAddon, label)
        adapter.notifyDataSetChanged()
        filterAdapter.notifyDataSetChanged()
        refreshTitle()
        focusFirstStream()
    }

    private fun focusFilter(label: String) {
        filterRc.postDelayed({
            val pos = filterItems.indexOf(label).coerceAtLeast(0)
            val vh = filterRc.findViewHolderForAdapterPosition(pos)
            if (vh != null) vh.itemView.requestFocus() else filterRc.requestFocus()
        }, 150)
    }

    /**
     * Busca os streams de CADA addon instalado (sequencial, thread IO),
     * chamando onAddonDone (suspend, Main) após cada addon terminar — assim a
     * lista cresce em tempo real como no Stremio e addon sem fonte some.
     */
    private suspend fun fetchAllByAddonIncremental(
        onAddonDone: suspend (Map<String, List<StreamClassified>>) -> Unit
    ): LinkedHashMap<String, List<StreamClassified>> {
        val map = LinkedHashMap<String, List<StreamClassified>>()
        val installed = AddonManager.getInstalled(this)
        for (addon in installed) {
            try {
                val streams = client.fetchStreams(addon, type, imdbId)
                finishedAddons.add(addon)
                if (streams.isNotEmpty()) {
                    Log.i(tag, "addon OK: $addon → ${streams.size} streams")
                    map[addon] = streams
                } else {
                    Log.i(tag, "addon sem streams: $addon")
                }
            } catch (e: Exception) {
                finishedAddons.add(addon)
                Log.w(tag, "addon falhou: $addon — ${e.message}")
            }
            onAddonDone(map)
        }
        return map
    }

    /** Constrói as linhas na ordem atual: streams carregados + restantes "carregando". */
    private fun rebuildIncrementalRows(map: Map<String, List<StreamClassified>>) {
        // Ordem original dos addons instalados
        rows.clear()
        for (addon in pendingAddons) {
            val streams = map[addon]
            if (!streams.isNullOrEmpty()) {
                val label = friendlyName(addon)
                val ordered = client.orderStremio(streams)
                rows.add(Row.Header(label, ordered.size))
                for (s in ordered) {
                    rows.add(Row.Item(StreamEntry(label, addon, s)))
                }
            } else if (addon !in finishedAddons) {
                // Ainda carregando → mostra linha de loading
                rows.add(Row.Loading(friendlyName(addon)))
            }
            // addon terminado sem streams → some (igual Stremio, não adiciona nada)
        }
    }

    /** Monta as linhas: um cabeçalho por addon + streams ordenados (melhor primeiro). */
    private fun buildRows(byAddon: Map<String, List<StreamClassified>>, filter: String) {
        rows.clear()
        for ((addon, streams) in byAddon) {
            val label = friendlyName(addon)
            if (filter != FILTER_ALL && label != filter) continue
            val ordered = client.orderStremio(streams)
            rows.add(Row.Header(label, ordered.size))
            for (s in ordered) {
                rows.add(Row.Item(StreamEntry(label, addon, s)))
            }
        }
    }

    private fun focusFirstStream() {
        streamsRc.postDelayed({
            val first = rows.indexOfFirst { it is Row.Item }
            if (first >= 0) {
                val vh = streamsRc.findViewHolderForAdapterPosition(first) as? StreamVH
                vh?.root?.requestFocus()
            }
        }, 150)
    }

    /**
     * Marca o stream conforme a etapa atual. Fluxo guiado:
     *  - STEP_VIDEO: marca como VÍDEO e passa para a etapa de ÁUDIO.
     *  - STEP_AUDIO: marca como ÁUDIO e passa para a etapa final (Iniciar).
     */
    private fun markSelected(entry: StreamEntry) {
        when (step) {
            STEP_VIDEO -> {
                selectedVideo = entry.stream
                // Se o áudio escolhido era o MESMO stream, limpa (não pode ser igual)
                if (selectedAudio === entry.stream) selectedAudio = null
                videoChosen = true
                step = STEP_AUDIO
            }
            STEP_AUDIO -> {
                // Vídeo e áudio devem ser streams DIFERENTES
                if (selectedVideo === entry.stream) {
                    stepText.text = "Escolha um stream diferente do vídeo."
                    return
                }
                selectedAudio = entry.stream
                step = STEP_READY
            }
            else -> { /* READY: ignora clique na lista */ }
        }
        refreshUi()
    }

    /** Rótulo amigável do stream escolhido: "Torrentio · <nome do filme> — <arquivo>". */
    private fun pickedLabel(s: StreamClassified?): String {
        if (s == null) return "—"
        val addon = rows.filterIsInstance<Row.Item>()
            .firstOrNull { it.entry.stream == s }?.entry?.addon
            ?: ""
        val addonTxt = if (addon.isNotBlank()) "$addon · " else ""
        val clean = UiText.clean(s.stream.shownTitle).take(55)
        return "$addonTxt$clean"
    }

    /** Atualiza tudo: painel inferior, título, badges e foco. */
    private fun refreshUi() {
        val vLabel = pickedLabel(selectedVideo)
        pickedVideo.text = vLabel
        val aLabel = pickedLabel(selectedAudio)
        pickedAudio.text = aLabel

        // Painel + botão conforme a etapa
        selectionPanel.visibility = View.VISIBLE
        when (step) {
            STEP_VIDEO -> {
                setStep("Etapa 1 de 3 — escolha o vídeo")
                playBtn.isEnabled = false
                playBtn.text = "Iniciar"
                backBtn.text = "Sair"
            }
            STEP_AUDIO -> {
                setStep(
                    "Etapa 2 de 3 — escolha o áudio",
                    "Prefira 720p ou 1080p dublado: a fonte de áudio é baixada inteira " +
                        "(o vídeo dela também conta no download) — 4K no áudio dobra o tráfego."
                )
                playBtn.isEnabled = false
                playBtn.text = "Iniciar"
                backBtn.text = "Voltar ao vídeo"
            }
            STEP_READY -> {
                val warn = if (selectedAudio?.is4k == true) {
                    "Áudio em 4K baixa o vídeo inteiro junto (dobra o tráfego). " +
                        "Se travar, volte e troque por 720p/1080p dublado."
                } else null
                setStep("Etapa 3 de 3 — par completo, toque em Iniciar", warn)
                playBtn.isEnabled = true
                playBtn.text = "Iniciar"
                backBtn.text = "Voltar ao áudio"
            }
        }
        playBtn.requestFocus()
        refreshTitle()
        updateBadgeOnly()
    }

    /**
     * Texto da etapa: manchete em destaque (acento) e, opcionalmente, uma
     * segunda linha mais discreta — antes a dica inteira ficava menta e pesava.
     */
    private fun setStep(headline: String, hint: String? = null) {
        if (hint.isNullOrBlank()) {
            stepText.text = headline
            return
        }
        val full = "$headline\n$hint"
        val s = android.text.SpannableString(full)
        val start = full.indexOf('\n')
        s.setSpan(
            android.text.style.ForegroundColorSpan(getColor(R.color.text_secondary)),
            start, full.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        s.setSpan(
            android.text.style.RelativeSizeSpan(0.92f),
            start, full.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        stepText.text = s
    }

    private fun refreshTitle() {
        val total = rows.filterIsInstance<Row.Item>().count()
        if (rows.isEmpty()) {
            titleText.text = if (loadingBar.visibility == View.VISIBLE) {
                "Buscando fontes..."
            } else {
                "Nenhum stream encontrado nos addons."
            }
            return
        }
        if (rows.any { it is Row.Loading }) {
            val loaded = rows.filterIsInstance<Row.Item>().count()
            val pending = rows.filterIsInstance<Row.Loading>().count()
            titleText.text = if (activeFilter == FILTER_ALL) {
                "Carregando — $loaded fontes, $pending addon(s) restantes"
            } else {
                "Carregando fontes de $activeFilter..."
            }
            return
        }
        val base = when (step) {
            STEP_VIDEO -> "Escolher o vídeo"
            STEP_AUDIO -> "Escolher o áudio"
            else -> "Par pronto"
        }
        titleText.text = if (activeFilter == FILTER_ALL) {
            "$base — $total opções"
        } else {
            "$base — $total opções de $activeFilter"
        }
    }

    private fun updateBadgeOnly() {
        val positions = rows.indices.filter { i ->
            val item = rows[i] as? Row.Item ?: return@filter false
            item.entry.stream == selectedVideo || item.entry.stream == selectedAudio
        }
        for (p in positions) adapter.notifyItemChanged(p)
    }

    private fun startWithSelection() {
        if (step != STEP_READY) return
        val v = selectedVideo ?: return
        val a = selectedAudio ?: return
        // Nome do addon de origem (Torrentio/BestCine...) para mostrar no player
        val vAddon = rows.filterIsInstance<Row.Item>()
            .firstOrNull { it.entry.stream == v }?.entry?.addon
            ?: ""
        val aAddon = rows.filterIsInstance<Row.Item>()
            .firstOrNull { it.entry.stream == a }?.entry?.addon
            ?: ""
        val intent = Intent(this, DetailActivity::class.java)
            .putExtra("id", imdbId)
            .putExtra("type", type)
            .putExtra("video_ih", v.stream.infoHash?.ifBlank { null } ?: "")
            .putExtra("video_url", v.stream.url?.ifBlank { null } ?: "")
            .putExtra("video_title", v.stream.title)
            .putExtra("video_addon", vAddon)
            .putExtra("video_fileidx", v.stream.fileIdx ?: 0)
            .putExtra("audio_ih", a.stream.infoHash?.ifBlank { null } ?: "")
            .putExtra("audio_url", a.stream.url?.ifBlank { null } ?: "")
            .putExtra("audio_title", a.stream.title)
            .putExtra("audio_addon", aAddon)
            .putExtra("audio_fileidx", a.stream.fileIdx ?: 0)
            .putExtra("resume_pos", resumePos)
            .putExtra("meta_title", metaTitle ?: "")
            .putExtra("meta_year", metaYear ?: "")
            .putExtra("meta_poster", metaPoster ?: "")
            .putStringArrayListExtra("video_sources", ArrayList(v.stream.sources ?: emptyList()))
            .putStringArrayListExtra("audio_sources", ArrayList(a.stream.sources ?: emptyList()))
            .putExtra("video_proxy", v.stream.proxyHeaders?.entries?.joinToString("\n") { "${it.key}=${it.value}" })
            .putExtra("audio_proxy", a.stream.proxyHeaders?.entries?.joinToString("\n") { "${it.key}=${it.value}" })
        startActivity(intent)
    }

    /** Testa a saúde da mídia focada (torrent ou URL) e mostra avaliação. */
    private fun testHealth(entry: StreamEntry) {
        val s = entry.stream.stream
        // Estado imediato na linha: botão mostra "Testando..."
        healthResults[entry] = "Testando..."
        notifyStreamChanged(entry)
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                when {
                    s.isUrl -> RivuletClient.healthOfUrl(s.url!!, s.proxyHeaders, 12_000)
                    else -> {
                        // Garante o motor para testar torrent
                        if (!RivuletEngine.isStarted) {
                            RivuletEngine.start(applicationContext)
                        }
                        RivuletClient.healthOfTorrent(s.infoHash!!, s.fileIdx, s.sources, 25_000)
                    }
                }
            }
            // Resumo curto para caber no botão da linha: qualidade, IGUAL para
            // link direto e P2P. O detalhe técnico completo vai para o log.
            val httpCode = Regex("HTTP (\\d+)").find(res.status)?.groupValues?.get(1)
            val resultTxt = if (res.ok) {
                if (res.grade.isNotBlank()) res.grade else "Disponível"
            } else {
                when (res.kind) {
                    "torrent" -> "Sem peers"
                    "url" -> when {
                        res.soft -> "Lento"
                        httpCode != null -> "HTTP $httpCode"
                        else -> "Offline"
                    }
                    else -> "Falhou"
                }
            }
            healthResults[entry] = resultTxt
            notifyStreamChanged(entry)
            Log.i(tag, "health ${s.shownTitle.take(40)}: ${res.status} ${res.detail} (${res.latencyMs}ms)")
        }
    }

    /** Notifica o adapter para re-renderizar a linha deste stream. */
    private fun notifyStreamChanged(entry: StreamEntry) {
        val pos = rows.indexOfFirst { it is Row.Item && it.entry == entry }
        if (pos >= 0) adapter.notifyItemChanged(pos)
    }

    private fun friendlyName(url: String): String {
        val host = url.replace("https://", "").replace("http://", "").split("/").firstOrNull() ?: url
        return when {
            host.contains("torrentio") -> "Torrentio"
            host.contains("bestcine") -> "BestCine"
            host.contains("mediafusion") -> "MediaFusion"
            host.contains("comet") -> "Comet"
            host.contains("jackettio") -> "Jackettio"
            host.contains("cinemeta") -> "Cinemeta"
            host.contains("opensubtitles") -> "Subtitles"
            else -> host
        }
    }

    // ---- adapter ----

    /** Adapter da barra de filtro de addons (chips horizontais navegáveis). */
    inner class AddonFilterAdapter(private val onClick: (String) -> Unit) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_addon_filter, parent, false)
            return AddonFilterVH(v)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val label = filterItems[position]
            val tv = (holder as AddonFilterVH).text
            tv.text = label
            tv.isSelected = label == activeFilter
            holder.itemView.setOnClickListener { onClick(label) }
        }

        override fun getItemCount() = filterItems.size
    }

    inner class StreamAdapter(private val onClick: (StreamEntry) -> Unit) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is Row.Header -> TYPE_HEADER
            is Row.Loading -> TYPE_LOADING
            else -> TYPE_STREAM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_HEADER -> HeaderVH(android.view.LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_addon_header, parent, false))
                TYPE_LOADING -> LoadingVH(android.view.LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_loading, parent, false))
                else -> StreamVH(android.view.LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_stream, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Loading -> {
                    val h = holder as LoadingVH
                    h.name.text = "${row.addon} — carregando fontes..."
                    holder.itemView.isFocusable = false
                }
                is Row.Header -> {
                    (holder as HeaderVH).text.text = "${row.addon} (${row.count})"
                    holder.itemView.isFocusable = false
                }
                is Row.Item -> {
                    val h = holder as StreamVH
                    val s = row.entry.stream
                    // Cabeçalho estilo Stremio: "BestCine · 1080p" (resolução do `name` do addon)
                    val resLabel = s.stream.res
                    h.addon.text = UiText.clean(
                        if (!resLabel.isNullOrBlank()) "${row.entry.addon} · $resLabel" else row.entry.addon
                    )
                    h.title.text = UiText.clean(s.stream.shownTitle)
                    h.meta.text = UiText.clean(client.describe(s))
                    val isV = selectedVideo == s
                    val isA = selectedAudio == s
                    h.badge.text = when {
                        isV && isA -> "Vídeo + áudio"
                        isV -> "Vídeo"
                        isA -> "Áudio"
                        else -> ""
                    }
                    h.badge.visibility = if (isV || isA) View.VISIBLE else View.GONE
                    h.badge.setTextColor(
                        getColor(if (isA && !isV) R.color.accent_audio else R.color.accent_video)
                    )
                    // Botão de teste de saúde (torrent ou URL): quando há resultado,
                    // o botão mostra o resultado NA PRÓPRIA LINHA (lugar do botão).
                    h.healthBtn.tag = row.entry
                    h.healthBtn.setOnClickListener { testHealth(row.entry) }
                    h.healthBtn.setOnFocusChangeListener { _, has ->
                        if (has) focusedRow = row.entry
                    }
                    val result = healthResults[row.entry]
                    if (result != null) {
                        h.healthBtn.text = result
                        h.healthBtn.visibility = View.VISIBLE
                    } else {
                        h.healthBtn.text = "Testar"
                        h.healthBtn.visibility = View.VISIBLE
                    }
                    h.root.setOnClickListener { onClick(row.entry) }
                    h.root.isFocusable = true
                    h.root.isClickable = true
                    // Tag no root para localizar a linha pelo foco
                    h.root.tag = row.entry
                    // Rastreia a linha focada (para o fluxo →teste / ←volta)
                    h.root.setOnFocusChangeListener { _, has ->
                        if (has) focusedRow = row.entry
                    }
                }
            }
        }

        override fun getItemCount() = rows.size
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            onBack()
            return true
        }
        // Fluxo de teste da fonte por linha (controle TV):
        //   → (DIREITA): com a linha focada, foca o botão 🩺 da linha;
        //                 com o botão focado, inicia o teste (OK também).
        //   OK: ativa o que está focado (botão = testa; cartão = seleciona a fonte).
        //   ← (ESQUERDA): do botão volta ao cartão; do cartão navega normal.
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val entry = focusedRow ?: return super.dispatchKeyEvent(event)
                    val vh = findStreamVH(entry) ?: return super.dispatchKeyEvent(event)
                    val focused = currentFocus
                    when {
                        // Cartão focado → vai para o botão 🩺 da linha
                        focused === vh.root -> {
                            vh.healthBtn.requestFocus()
                            return true
                        }
                        // Botão 🩺 focado → inicia o teste
                        focused === vh.healthBtn -> {
                            testHealth(entry)
                            return true
                        }
                        // Foco em outro lugar (chips, botões do topo): navegação normal
                        // — antes o → era sempre capturado e prendia o foco na linha.
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    // Se estamos no botão 🩺, volta ao cartão (para OK selecionar)
                    val vh = focusedRow?.let { findStreamVH(it) }
                    if (vh != null && currentFocus === vh.healthBtn) {
                        vh.root.requestFocus()
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Encontra o ViewHolder da linha de stream (visível em tela). */
    private fun findStreamVH(entry: StreamEntry): StreamVH? {
        for (i in 0 until streamsRc.childCount) {
            val child = streamsRc.getChildAt(i)
            val vh = streamsRc.getChildViewHolder(child) as? StreamVH ?: continue
            if (vh.root.tag == entry) return vh
        }
        return null
    }
}

/** ViewHolder do item de stream. */
class StreamVH(v: View) : RecyclerView.ViewHolder(v) {
    val root: View = v
    val badge: TextView = v.findViewById(R.id.stream_badge)
    val addon: TextView = v.findViewById(R.id.stream_addon)
    val title: TextView = v.findViewById(R.id.stream_title)
    val meta: TextView = v.findViewById(R.id.stream_meta)
    val healthBtn: Button = v.findViewById(R.id.stream_health_btn)
}

/** ViewHolder do item "addon carregando". */
class LoadingVH(v: View) : RecyclerView.ViewHolder(v) {
    val name: TextView = v.findViewById(R.id.loading_addon_name)
}

/** ViewHolder do cabeçalho de addon. */
class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
    val text: TextView = v as TextView
}

/** ViewHolder do chip de filtro de addon. */
class AddonFilterVH(v: View) : RecyclerView.ViewHolder(v) {
    val text: TextView = v as TextView
}
