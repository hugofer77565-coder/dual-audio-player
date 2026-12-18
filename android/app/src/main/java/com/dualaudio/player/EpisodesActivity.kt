package com.dualaudio.player

import android.content.Intent
import android.os.Bundle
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
 * EpisodesActivity — escolha de TEMPORADA + EPISÓDIO de uma série (estilo Stremio).
 *
 * Recebe o imdbId e o type=series; busca a meta da série na Cinemeta, mostra as
 * temporadas (chips horizontais) e os episódios da temporada selecionada.
 * Ao escolher um episódio, abre a StreamsActivity com o id `ttXXXX:S:E`.
 */
class EpisodesActivity : AppCompatActivity() {

    private val catalogClient = CatalogClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "Episodes"

    private lateinit var seasonsRc: RecyclerView
    private lateinit var episodesRc: RecyclerView
    private lateinit var titleText: TextView

    private var imdbId = ""
    private var type = "series"
    private var meta: MetaItem? = null
    private var activeSeason = 0

    // Episódios da temporada ativa (ordenados por número)
    private val episodes = mutableListOf<SeriesVideo>()

    private lateinit var seasonAdapter: SeasonAdapter
    private lateinit var episodeAdapter: EpisodeAdapter

    companion object {
        private const val FILTER_SEASON_PREFIX = "Temporada "
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_episodes)

        imdbId = intent.getStringExtra("id") ?: ""
        type = intent.getStringExtra("type") ?: "series"
        titleText = findViewById(R.id.episodes_title)
        titleText.text = "Carregando série..."

        seasonsRc = findViewById(R.id.seasons_rc)
        seasonsRc.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        seasonAdapter = SeasonAdapter { onSeasonSelected(it) }
        seasonsRc.adapter = seasonAdapter

        episodesRc = findViewById(R.id.episodes_rc)
        episodesRc.layoutManager = LinearLayoutManager(this)
        episodeAdapter = EpisodeAdapter { onEpisodeSelected(it) }
        episodesRc.adapter = episodeAdapter

        findViewById<Button>(R.id.episodes_back).setOnClickListener { finish() }

        loadMeta()
    }

    private fun loadMeta() {
        scope.launch {
            val m = withContext(Dispatchers.IO) { catalogClient.meta(this@EpisodesActivity, type, imdbId) }
            if (m == null || m.seasons.isEmpty()) {
                // Sem temporadas na meta — abre streams direto (fallback)
                titleText.text = "Sem temporadas na meta — abrindo streams..."
                openStreams(imdbId)
                return@launch
            }
            meta = m
            titleText.text = "${m.name} — escolha temporada e episódio"
            seasonAdapter.notifyDataSetChanged()
            // Seleciona a primeira temporada
            val first = m.seasons.first()
            selectSeason(first, m)
        }
    }

    private fun selectSeason(season: Int, m: MetaItem) {
        activeSeason = season
        episodes.clear()
        episodes.addAll(
            m.videos
                .filter { it.season == season && it.episode > 0 }
                .sortedBy { it.episode }
        )
        // Ordem Stremio real: se a temporada tem "episódio 0" (specials), mostra primeiro
        m.videos.filter { it.season == season && it.episode == 0 }.forEach { episodes.add(0, it) }
        episodeAdapter.notifyDataSetChanged()
        seasonAdapter.notifyDataSetChanged()
        focusFirstEpisode()
    }

    private fun onSeasonSelected(season: Int) {
        val m = meta ?: return
        selectSeason(season, m)
    }

    private fun onEpisodeSelected(v: SeriesVideo) {
        // id Stremio: "ttXXXX:S:E"
        openStreams("$imdbId:${v.season}:${v.episode}", v)
    }

    private fun openStreams(streamId: String, v: SeriesVideo? = null) {
        val ctx = meta?.name?.let { name ->
            if (v != null) {
                val s = if (v.season == 0) "Especial" else "S${v.season}E${v.episode}"
                "$name · $s"
            } else name
        }
        val intent = Intent(this, StreamsActivity::class.java)
            .putExtra("id", streamId)
            .putExtra("type", "series")
            .putExtra("context_title", ctx)
            .putExtra("meta_title", meta?.name ?: "")
            .putExtra("meta_year", meta?.year ?: "")
            .putExtra("meta_poster", meta?.poster ?: "")
        startActivity(intent)
    }

    private fun focusFirstEpisode() {
        episodesRc.postDelayed({
            if (episodes.isNotEmpty()) {
                val vh = episodesRc.findViewHolderForAdapterPosition(0)
                vh?.itemView?.requestFocus()
            }
        }, 150)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- adapters ----

    /** Barra de temporadas (chips horizontais). */
    inner class SeasonAdapter(private val onClick: (Int) -> Unit) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_addon_filter, parent, false)
            return AddonFilterVH(v)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val season = meta?.seasons?.getOrNull(position) ?: return
            val tv = (holder as AddonFilterVH).text
            tv.text = if (season == 0) "Especiais" else "Temporada $season"
            tv.isSelected = season == activeSeason
            holder.itemView.setOnClickListener { onClick(season) }
        }

        override fun getItemCount() = meta?.seasons?.size ?: 0
    }

    /** Lista de episódios da temporada ativa. */
    inner class EpisodeAdapter(private val onClick: (SeriesVideo) -> Unit) :
        RecyclerView.Adapter<EpisodeVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EpisodeVH {
            val v = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_episode, parent, false)
            return EpisodeVH(v)
        }

        override fun onBindViewHolder(holder: EpisodeVH, position: Int) {
            val v = episodes[position]
            holder.num.text = if (v.episode == 0) "ESPECIAL" else "E${v.episode}"
            holder.name.text = v.name.ifBlank { "Episódio ${v.episode}" }
            holder.badge.text = ""
            holder.itemView.setOnClickListener { onClick(v) }
        }

        override fun getItemCount() = episodes.size
    }
}

/** ViewHolder do episódio. */
class EpisodeVH(v: View) : RecyclerView.ViewHolder(v) {
    val num: TextView = v.findViewById(R.id.episode_num)
    val badge: TextView = v.findViewById(R.id.episode_badge)
    val name: TextView = v.findViewById(R.id.episode_name)
}
