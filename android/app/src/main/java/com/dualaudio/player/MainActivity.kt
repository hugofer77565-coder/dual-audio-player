package com.dualaudio.player

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MainActivity — Home estilo Stremio.
 *  - Busca por título
 *  - Rows de catálogo (Top Filmes, etc.) com pôsteres, navegáveis por D-pad
 *  - Botão Addons (gerenciar addons)
 *  - Tocar num filme → DetailActivity (detalhe + player dual-áudio)
 */
class MainActivity : AppCompatActivity() {

    private val catalogClient = CatalogClient()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val tag = "Home"

    private lateinit var searchInput: EditText
    private lateinit var searchBtn: Button
    private lateinit var addonsBtn: Button
    private lateinit var catalogRc: RecyclerView
    private lateinit var homeStatus: TextView

    private lateinit var navHome: TextView
    private lateinit var navDiscover: TextView

    private lateinit var adapter: CatalogRowAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)

        searchInput = findViewById(R.id.search_input)
        searchBtn = findViewById(R.id.search_btn)
        addonsBtn = findViewById(R.id.addons_btn)
        catalogRc = findViewById(R.id.catalog_rc)
        homeStatus = findViewById(R.id.home_status)
        navHome = findViewById(R.id.nav_home)
        navDiscover = findViewById(R.id.nav_discover)

        adapter = CatalogRowAdapter(onMovieClick = ::onItemClick)
        catalogRc.layoutManager = LinearLayoutManager(this)
        catalogRc.adapter = adapter

        searchBtn.setOnClickListener { performSearch() }
        addonsBtn.setOnClickListener { openAddons() }
        navHome.setOnClickListener { showHome() }
        navDiscover.setOnClickListener { openDiscover() }
        searchInput.setOnEditorActionListener { _, _, _ -> performSearch(); true }
        searchInput.setOnKeyListener { v, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER ->
                    { performSearch(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    // Sai da busca e foca o catálogo (controle da TV)
                    focusCatalog(); true
                }
                else -> false
            }
        }

        loadCatalog()
    }

    override fun onResume() {
        super.onResume()
        // Ao voltar de outra Activity, devolve o foco ao catálogo (se já carregado)
        catalogRc.postDelayed({ focusCatalog() }, 300)
    }

    /** Foca o primeiro card do catálogo, com retries até o viewholder existir. */
    private fun focusCatalog() {
        var attempts = 0
        val max = 10
        fun tryFocus() {
            attempts++
            val rowVh = catalogRc.findViewHolderForAdapterPosition(0) as? CatalogRowAdapter.VH
            val cardVh = rowVh?.list?.findViewHolderForAdapterPosition(0) as? MovieAdapter.VH
            if (cardVh?.card != null) {
                cardVh.card.requestFocus()
                Log.i(tag, "foco no card do filme (tentativa $attempts)")
            } else if (attempts < max) {
                catalogRc.postDelayed({ tryFocus() }, 250)
            } else {
                // Fallback: foca o próprio RecyclerView (o D-pad desce para os cards)
                catalogRc.requestFocus()
                Log.i(tag, "fallback: foco na lista de catálogo")
            }
        }
        catalogRc.postDelayed({ tryFocus() }, 200)
    }

    private fun onItemClick(meta: MetaItem) {
        // Séries → escolher temporada/episódio (estilo Stremio); Filmes → streams direto
        if (meta.type == "series") {
            val intent = Intent(this, EpisodesActivity::class.java)
                .putExtra("id", meta.id)
                .putExtra("type", "series")
            startActivity(intent)
        } else {
            val intent = Intent(this, StreamsActivity::class.java)
                .putExtra("id", meta.id)
                .putExtra("type", meta.type)
            startActivity(intent)
        }
    }

    /** Mostra a aba Home (catálogo Cinemeta) — já é a tela atual. */
    private fun showHome() {
        navHome.setTextColor(0xFFFFFFFF.toInt())
        navDiscover.setTextColor(0xFFAAAAAA.toInt())
        loadCatalog()
        focusCatalog()
    }

    /** Abre o Discover (catálogos de todos os addons, estilo Stremio). */
    private fun openDiscover() {
        startActivity(Intent(this, DiscoverActivity::class.java))
    }

    private fun openAddons() {
        startActivity(Intent(this, AddonsActivity::class.java))
    }

    private fun performSearch() {
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) {
            loadCatalog()
            return
        }
        homeStatus.text = "Buscando \"$q\"..."
        homeStatus.visibility = android.view.View.VISIBLE
        scope.launch {
            val movies = withContext(Dispatchers.IO) { catalogClient.search(this@MainActivity, "movie", q) }
            val series = withContext(Dispatchers.IO) { catalogClient.search(this@MainActivity, "series", q) }
            homeStatus.visibility = android.view.View.GONE
            val rows = mutableListOf<Pair<String, List<MetaItem>>>()
            if (movies.isNotEmpty()) rows.add("Filmes encontrados" to movies)
            if (series.isNotEmpty()) rows.add("Séries encontradas" to series)
            if (rows.isEmpty()) {
                homeStatus.text = "Nenhum resultado para \"$q\"."
                homeStatus.visibility = android.view.View.VISIBLE
                adapter.setRows(emptyList())
                return@launch
            }
            adapter.setRows(rows)
        }
    }

    /** Carrega rows de catálogo (Cinemeta: Top Filmes e Séries). */
    private fun loadCatalog() {
        homeStatus.text = "Carregando catálogo..."
        homeStatus.visibility = android.view.View.VISIBLE
        scope.launch {
            try {
                val movies = withContext(Dispatchers.IO) { catalogClient.catalog(this@MainActivity, "movie", "top") }
                Log.i(tag, "catalog movie/top → ${movies.size} itens")
                val series = withContext(Dispatchers.IO) { catalogClient.catalog(this@MainActivity, "series", "top") }
                Log.i(tag, "catalog series/top → ${series.size} itens")
                homeStatus.visibility = android.view.View.GONE
                val rows = mutableListOf<Pair<String, List<MetaItem>>>()
                if (movies.isNotEmpty()) rows.add("🎬 Filmes Populares" to movies)
                if (series.isNotEmpty()) rows.add("📺 Séries Populares" to series)
                if (rows.isEmpty()) {
                    homeStatus.text = "Sem catálogo. Adicione a Cinemeta ou um addon de catálogo em ⚙ Addons."
                    homeStatus.visibility = android.view.View.VISIBLE
                    return@launch
                }
                adapter.setRows(rows)
                Log.i(tag, "rows renderizadas: ${rows.size}")
                // Foco inicial no primeiro filme (navegação TV)
                focusCatalog()
            } catch (e: Exception) {
                Log.e(tag, "loadCatalog falhou: ${e.javaClass.simpleName}: ${e.message}")
                homeStatus.text = "Erro ao carregar catálogo: ${e.message}"
                homeStatus.visibility = android.view.View.VISIBLE
            }
        }
    }
}