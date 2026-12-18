package com.dualaudio.player

import android.os.Bundle
import android.util.Log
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
 * DiscoverActivity — catálogos de TODOS os addons instalados, estilo Stremio.
 *
 * Lê o manifest de cada addon e mostra cada catálogo como uma row de filmes/séries
 * (ex: BestCine — Filmes Populares, BestCine — Séries em Destaque, Cinemeta top...).
 * Tocar num item → StreamsActivity (filme) ou EpisodesActivity (série).
 */
class DiscoverActivity : AppCompatActivity() {

    private val catalogClient = CatalogClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "Discover"

    private lateinit var discoverRc: RecyclerView
    private lateinit var status: TextView

    private lateinit var adapter: CatalogRowAdapter

    companion object {
        // Trunca cada row para não pesar na Mi TV Stick (2GB RAM)
        private const val MAX_ITEMS_PER_ROW = 40
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_discover)

        discoverRc = findViewById(R.id.discover_rc)
        discoverRc.layoutManager = LinearLayoutManager(this)
        adapter = CatalogRowAdapter(onMovieClick = ::onItemClick)
        discoverRc.adapter = adapter

        status = findViewById(R.id.discover_status)
        findViewById<Button>(R.id.discover_back).setOnClickListener { finish() }

        loadDiscover()
    }

    private fun loadDiscover() {
        status.text = "Carregando catálogos dos addons..."
        status.visibility = android.view.View.VISIBLE
        scope.launch {
            val catalogs = withContext(Dispatchers.IO) { catalogClient.discoverCatalogs(this@DiscoverActivity) }
            if (catalogs.isEmpty()) {
                status.text = "Nenhum addon com catálogo encontrado."
                return@launch
            }
            status.text = "Carregando itens de ${catalogs.size} catálogos..."
            val rows = mutableListOf<Pair<String, List<MetaItem>>>()
            for (c in catalogs) {
                val items = withContext(Dispatchers.IO) {
                    catalogClient.catalogFrom(c.addonBase, c.type, c.catalogId)
                }
                if (items.isNotEmpty()) {
                    // Trunca cada row para não pesar na TV (Mi Stick 2GB RAM)
                    val capped = items.take(MAX_ITEMS_PER_ROW)
                    rows.add(c.name to capped)
                    Log.i(tag, "row: ${c.name} → ${capped.size} itens")
                }
            }
            status.visibility = android.view.View.GONE
            if (rows.isEmpty()) {
                status.text = "Catálogos vazios (alguns addons precisam de configuração)."
                status.visibility = android.view.View.VISIBLE
                return@launch
            }
            adapter.setRows(rows)
        }
    }

    private fun onItemClick(meta: MetaItem) {
        if (meta.type == "series") {
            val i = android.content.Intent(this, EpisodesActivity::class.java)
                .putExtra("id", meta.id)
                .putExtra("type", "series")
                .putExtra("meta_title", meta.name)
                .putExtra("meta_year", meta.year ?: "")
                .putExtra("meta_poster", meta.poster ?: "")
            startActivity(i)
        } else {
            val i = android.content.Intent(this, StreamsActivity::class.java)
                .putExtra("id", meta.id)
                .putExtra("type", meta.type)
                .putExtra("meta_title", meta.name)
                .putExtra("meta_year", meta.year ?: "")
                .putExtra("meta_poster", meta.poster ?: "")
            startActivity(i)
        }
    }
}
