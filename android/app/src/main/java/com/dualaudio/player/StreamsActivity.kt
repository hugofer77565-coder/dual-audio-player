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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * StreamsActivity — escolha manual de streams estilo Stremio.
 *
 * Mostra TODOS os streams de todos os addons instalados, AGRUPADOS POR ADDON
 * (como o Stremio: "Torrentio", "BestCine", ...), e dentro de cada addon os
 * streams vêm ordenados do melhor para o pior (ordem Stremio: 4K > 1080p >
 * 720p > resto, depois mais seeders e menor tamanho). O usuário escolhe o
 * VÍDEO (modo 🎬) e o ÁUDIO (modo 🎵); depois "▶ Tocar" abre o DetailActivity
 * com o par escolhido.
 */
class StreamsActivity : AppCompatActivity() {

    private val client = AddonClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "Streams"

    private lateinit var streamsRc: RecyclerView
    private lateinit var filterRc: RecyclerView
    private lateinit var titleText: TextView
    private lateinit var modeVideoBtn: Button
    private lateinit var modeAudioBtn: Button
    private lateinit var pickedVideo: TextView
    private lateinit var pickedAudio: TextView
    private lateinit var playBtn: Button
    private lateinit var selectionPanel: View

    private var imdbId = ""
    private var type = "movie"
    private var contextTitle: String? = null

    // Linhas da lista: cabeçalhos de addon + streams (ordem Stremio por addon)
    private val rows = mutableListOf<Row>()

    // Filtro por addon ("todos" + cada addon com streams)
    private val filterItems = mutableListOf<String>()  // "🎬 Todos" + friendly names
    private var activeFilter = "🎬 Todos"               // addon filtrado atual

    private var mode = MODE_VIDEO
    private var selectedVideo: StreamClassified? = null
    private var selectedAudio: StreamClassified? = null

    private lateinit var adapter: StreamAdapter
    private lateinit var filterAdapter: AddonFilterAdapter

    companion object {
        private const val MODE_VIDEO = 0
        private const val MODE_AUDIO = 1
        private const val TYPE_HEADER = 0
        private const val TYPE_STREAM = 1
        private const val FILTER_ALL = "🎬 Todos"
    }

    /** Uma linha da lista: cabeçalho de addon ou stream. */
    sealed class Row {
        data class Header(val addon: String, val count: Int) : Row()
        data class Item(val entry: StreamEntry) : Row()
    }

    /** Um stream na lista, com o nome do addon de origem. */
    data class StreamEntry(val addon: String, val addonBase: String, val stream: StreamClassified)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_streams)

        imdbId = intent.getStringExtra("id") ?: ""
        type = intent.getStringExtra("type") ?: "movie"
        titleText = findViewById(R.id.streams_title)
        // Contexto opcional (ex: "Squid Game S01E01" vindo da EpisodesActivity)
        contextTitle = intent.getStringExtra("context_title")
        titleText.text = contextTitle?.let { "Escolher streams — $it" } ?: "Escolher streams"

        streamsRc = findViewById(R.id.streams_rc)
        streamsRc.layoutManager = LinearLayoutManager(this)
        adapter = StreamAdapter { markSelected(it) }
        streamsRc.adapter = adapter

        // Barra de filtro de addons (chips horizontais, estilo TV)
        filterRc = findViewById(R.id.addons_filter_rc)
        filterRc.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        filterAdapter = AddonFilterAdapter { onFilterSelected(it) }
        filterRc.adapter = filterAdapter

        modeVideoBtn = findViewById(R.id.mode_video_btn)
        modeAudioBtn = findViewById(R.id.mode_audio_btn)
        pickedVideo = findViewById(R.id.picked_video)
        pickedAudio = findViewById(R.id.picked_audio)
        playBtn = findViewById(R.id.streams_play_btn)
        selectionPanel = findViewById(R.id.streams_selection_panel)

        modeVideoBtn.setOnClickListener { setMode(MODE_VIDEO) }
        modeAudioBtn.setOnClickListener { setMode(MODE_AUDIO) }
        playBtn.setOnClickListener { startWithSelection() }
        findViewById<Button>(R.id.streams_back).setOnClickListener { finish() }

        loadStreams()
    }

    private fun loadStreams() {
        scope.launch {
            val byAddon = withContext(Dispatchers.IO) { fetchAllByAddon() }
            allByAddon = byAddon
            buildFilterItems(byAddon)
            buildRows(byAddon, activeFilter)
            adapter.notifyDataSetChanged()
            filterAdapter.notifyDataSetChanged()
            titleText.text = if (rows.isEmpty()) {
                "Nenhum stream encontrado nos addons."
            } else {
                val total = rows.filterIsInstance<Row.Item>().count()
                val ctx = contextTitle?.let { " — $it" } ?: ""
                if (activeFilter == FILTER_ALL) {
                    "Escolher streams — $total opções$ctx"
                } else {
                    "Escolher streams — $total opções de $activeFilter$ctx"
                }
            }
            // Foco inicial: no chip do addon ativo (para o usuário poder trocar a fonte)
            focusFilter(activeFilter)
        }
    }

    private var allByAddon = LinkedHashMap<String, List<StreamClassified>>()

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
        titleText.text = if (rows.isEmpty()) {
            "Nenhum stream de $label."
        } else {
            val total = rows.filterIsInstance<Row.Item>().count()
            val ctx = contextTitle?.let { " — $it" } ?: ""
            "Escolher streams — $total opções de $label$ctx"
        }
        focusFirstStream()
    }

    private fun focusFilter(label: String) {
        filterRc.postDelayed({
            val pos = filterItems.indexOf(label).coerceAtLeast(0)
            val vh = filterRc.findViewHolderForAdapterPosition(pos)
            if (vh != null) vh.itemView.requestFocus() else filterRc.requestFocus()
        }, 150)
    }

    private suspend fun fetchAllByAddon(): LinkedHashMap<String, List<StreamClassified>> {
        val addons = AddonManager.getInstalled(this)
        val map = LinkedHashMap<String, List<StreamClassified>>()
        for (addon in addons) {
            try {
                val streams = client.fetchStreams(addon, type, imdbId)
                if (streams.isNotEmpty()) {
                    Log.i(tag, "addon OK: $addon → ${streams.size} streams")
                    map[addon] = streams
                }
            } catch (e: Exception) {
                Log.w(tag, "addon falhou: $addon — ${e.message}")
            }
        }
        return map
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

    /** Marca o stream como VÍDEO ou ÁUDIO conforme o modo atual. */
    private fun markSelected(entry: StreamEntry) {
        if (mode == MODE_VIDEO) {
            selectedVideo = entry.stream
        } else {
            selectedAudio = entry.stream
        }
        refreshSelection()
    }

    private fun refreshSelection() {
        val v = selectedVideo?.stream?.shownTitle ?: "—"
        pickedVideo.text = "VÍDEO: ${v.take(80)}"
        val a = selectedAudio?.stream?.shownTitle ?: "—"
        pickedAudio.text = "ÁUDIO: ${a.take(80)}"
        selectionPanel.visibility = View.VISIBLE
        playBtn.isEnabled = selectedVideo != null && selectedAudio != null
        updateBadgeOnly()
    }

    private fun updateBadgeOnly() {
        val positions = rows.indices.filter { i ->
            val item = rows[i] as? Row.Item ?: return@filter false
            item.entry.stream == selectedVideo || item.entry.stream == selectedAudio
        }
        for (p in positions) adapter.notifyItemChanged(p)
    }

    private fun setMode(m: Int) {
        mode = m
        modeVideoBtn.setBackgroundColor(if (m == MODE_VIDEO) 0xFFE94560.toInt() else 0x33000000)
        modeAudioBtn.setBackgroundColor(if (m == MODE_AUDIO) 0xFF4ECDC4.toInt() else 0x33000000)
    }

    private fun startWithSelection() {
        val v = selectedVideo ?: return
        val a = selectedAudio ?: return
        val intent = Intent(this, DetailActivity::class.java)
            .putExtra("id", imdbId)
            .putExtra("type", type)
            .putExtra("video_ih", v.stream.infoHash?.ifBlank { null } ?: "")
            .putExtra("video_url", v.stream.url?.ifBlank { null } ?: "")
            .putExtra("video_title", v.stream.title)
            .putExtra("video_fileidx", v.stream.fileIdx ?: 0)
            .putExtra("audio_ih", a.stream.infoHash?.ifBlank { null } ?: "")
            .putExtra("audio_url", a.stream.url?.ifBlank { null } ?: "")
            .putExtra("audio_title", a.stream.title)
            .putExtra("audio_fileidx", a.stream.fileIdx ?: 0)
            .putStringArrayListExtra("video_sources", ArrayList(v.stream.sources ?: emptyList()))
            .putStringArrayListExtra("audio_sources", ArrayList(a.stream.sources ?: emptyList()))
            .putExtra("video_proxy", v.stream.proxyHeaders?.entries?.joinToString("\n") { "${it.key}=${it.value}" })
            .putExtra("audio_proxy", a.stream.proxyHeaders?.entries?.joinToString("\n") { "${it.key}=${it.value}" })
        startActivity(intent)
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
            tv.text = label + if (label == activeFilter) " ●" else ""
            holder.itemView.setOnClickListener { onClick(label) }
        }

        override fun getItemCount() = filterItems.size
    }

    inner class StreamAdapter(private val onClick: (StreamEntry) -> Unit) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Header) TYPE_HEADER else TYPE_STREAM

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == TYPE_HEADER) {
                HeaderVH(android.view.LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_addon_header, parent, false))
            } else {
                StreamVH(android.view.LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_stream, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> {
                    (holder as HeaderVH).text.text = "◈ ${row.addon} (${row.count})"
                    holder.itemView.isFocusable = false
                }
                is Row.Item -> {
                    val h = holder as StreamVH
                    val s = row.entry.stream
                    // Cabeçalho estilo Stremio: "BestCine · 1080p" (resolução do `name` do addon)
                    val resLabel = s.stream.res
                    h.addon.text = if (!resLabel.isNullOrBlank()) "${row.entry.addon} · $resLabel" else row.entry.addon
                    h.title.text = s.stream.shownTitle
                    h.meta.text = client.describe(s)
                    val isV = selectedVideo == s
                    val isA = selectedAudio == s
                    h.badge.text = when {
                        isV && isA -> "🎬🎵"
                        isV -> "🎬 VÍDEO"
                        isA -> "🎵 ÁUDIO"
                        else -> ""
                    }
                    h.root.setOnClickListener { onClick(row.entry) }
                    h.root.isFocusable = true
                    h.root.isClickable = true
                }
            }
        }

        override fun getItemCount() = rows.size
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/** ViewHolder do item de stream. */
class StreamVH(v: View) : RecyclerView.ViewHolder(v) {
    val root: View = v
    val badge: TextView = v.findViewById(R.id.stream_badge)
    val addon: TextView = v.findViewById(R.id.stream_addon)
    val title: TextView = v.findViewById(R.id.stream_title)
    val meta: TextView = v.findViewById(R.id.stream_meta)
}

/** ViewHolder do cabeçalho de addon. */
class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
    val text: TextView = v as TextView
}

/** ViewHolder do chip de filtro de addon. */
class AddonFilterVH(v: View) : RecyclerView.ViewHolder(v) {
    val text: TextView = v as TextView
}