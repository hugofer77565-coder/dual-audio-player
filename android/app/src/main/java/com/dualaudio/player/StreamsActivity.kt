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
 * Mostra TODOS os streams de todos os addons instalados, ordenados do melhor
 * para o pior (ordem Stremio: 4K > 1080p > 720p > resto, depois mais seeders
 * e menor tamanho). O usuário escolhe o VÍDEO (modo 🎬) e o ÁUDIO (modo 🎵);
 * depois "▶ Tocar" abre o DetailActivity com o par escolhido.
 */
class StreamsActivity : AppCompatActivity() {

    private val client = AddonClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "Streams"

    private lateinit var streamsRc: RecyclerView
    private lateinit var titleText: TextView
    private lateinit var modeVideoBtn: Button
    private lateinit var modeAudioBtn: Button
    private lateinit var pickedVideo: TextView
    private lateinit var pickedAudio: TextView
    private lateinit var playBtn: Button
    private lateinit var selectionPanel: View

    private var imdbId = ""
    private var type = "movie"

    // streams por addon, ordenados (melhores primeiro)
    private val byAddon = LinkedHashMap<String, List<StreamClassified>>()
    private val flattened = mutableListOf<StreamEntry>()

    private var mode = MODE_VIDEO
    private var selectedVideo: StreamClassified? = null
    private var selectedAudio: StreamClassified? = null

    private lateinit var adapter: StreamAdapter

    companion object {
        private const val MODE_VIDEO = 0
        private const val MODE_AUDIO = 1
    }

    /** Um stream na lista, com o nome do addon de origem. */
    data class StreamEntry(val addon: String, val stream: StreamClassified)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_streams)

        imdbId = intent.getStringExtra("id") ?: ""
        type = intent.getStringExtra("type") ?: "movie"
        titleText = findViewById(R.id.streams_title)
        titleText.text = "Escolher streams"

        streamsRc = findViewById(R.id.streams_rc)
        streamsRc.layoutManager = LinearLayoutManager(this)
        adapter = StreamAdapter { markSelected(it) }
        streamsRc.adapter = adapter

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
            val result = withContext(Dispatchers.IO) {
                val addons = AddonManager.getInstalled(this@StreamsActivity)
                val map = LinkedHashMap<String, MutableList<StreamClassified>>()
                for (addon in addons) {
                    try {
                        val streams = client.fetchStreams(addon, type, imdbId)
                        if (streams.isNotEmpty()) {
                            Log.i(tag, "addon OK: $addon → ${streams.size} streams")
                            map[addon] = streams.toMutableList()
                        }
                    } catch (e: Exception) {
                        Log.w(tag, "addon falhou: $addon — ${e.message}")
                    }
                }
                map
            }
            byAddon.clear()
            byAddon.putAll(result)
            renderList()
        }
    }

    /** Monta a lista plana (por addon, com ordem Stremio dentro de cada um). */
    private fun renderList() {
        flattened.clear()
        for ((addon, streams) in byAddon) {
            // Ordena dentro do addon: melhores primeiro (ordem Stremio)
            val ordered = client.orderStremio(streams)
            for (s in ordered) {
                flattened.add(StreamEntry(friendlyName(addon), s))
            }
        }
        adapter.notifyDataSetChanged()
        if (flattened.isEmpty()) {
            titleText.text = "Nenhum stream encontrado nos addons."
        } else {
            titleText.text = "Escolher streams — ${flattened.size} opções"
        }
        // Foco inicial no primeiro item
        streamsRc.postDelayed({
            val vh = streamsRc.findViewHolderForAdapterPosition(0) as? StreamVH
            vh?.root?.requestFocus()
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
        val v = selectedVideo?.stream?.title ?: "—"
        pickedVideo.text = "VÍDEO: ${v.take(80)}"
        val a = selectedAudio?.stream?.title ?: "—"
        pickedAudio.text = "ÁUDIO: ${a.take(80)}"
        selectionPanel.visibility = View.VISIBLE
        playBtn.isEnabled = selectedVideo != null && selectedAudio != null
        // Atualiza só o item afetado (preserva o foco do RecyclerView na TV)
        updateBadgeOnly()
    }

    private fun updateBadgeOnly() {
        // Re-binda apenas os 1-2 itens que mudaram de badge
        val positions = flattened.indices.filter { i ->
            val s = flattened[i].stream
            s == selectedVideo || s == selectedAudio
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
        startActivity(intent)
    }

    private fun friendlyName(url: String): String {
        val host = url.replace("https://", "").replace("http://", "").split("/").firstOrNull() ?: url
        return when {
            host.contains("torrentio") -> "Torrentio"
            host.contains("mediafusion") -> "MediaFusion"
            host.contains("comet") -> "Comet"
            host.contains("jackettio") -> "Jackettio"
            host.contains("cinemeta") -> "Cinemeta"
            else -> host
        }
    }

    // ---- adapter ----

    inner class StreamAdapter(private val onClick: (StreamEntry) -> Unit) :
        RecyclerView.Adapter<StreamVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StreamVH {
            val v = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_stream, parent, false)
            return StreamVH(v)
        }

        override fun onBindViewHolder(holder: StreamVH, position: Int) {
            val entry = flattened[position]
            val s = entry.stream
            holder.addon.text = entry.addon
            holder.title.text = s.stream.title
            holder.meta.text = client.describe(s)

            // Badge: indica se é o VÍDEO ou ÁUDIO escolhido (ou ambos)
            val isV = selectedVideo == s
            val isA = selectedAudio == s
            holder.badge.text = when {
                isV && isA -> "🎬🎵"
                isV -> "🎬 VÍDEO"
                isA -> "🎵 ÁUDIO"
                else -> ""
            }
            holder.root.setOnClickListener { onClick(entry) }
            holder.root.isFocusable = true
            holder.root.isClickable = true
        }

        override fun getItemCount() = flattened.size
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/** ViewHolder do item de stream (fora do adapter — Kotlin proíbe classe dentro de inner). */
class StreamVH(v: View) : RecyclerView.ViewHolder(v) {
    val root: View = v
    val badge: TextView = v.findViewById(R.id.stream_badge)
    val addon: TextView = v.findViewById(R.id.stream_addon)
    val title: TextView = v.findViewById(R.id.stream_title)
    val meta: TextView = v.findViewById(R.id.stream_meta)
}