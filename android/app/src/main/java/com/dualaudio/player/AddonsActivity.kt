package com.dualaudio.player

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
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

/** Tela de gerenciamento de addons: instalar por URL, remover, listar. */
class AddonsActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main)

    private lateinit var urlInput: EditText
    private lateinit var addBtn: Button
    private lateinit var status: TextView
    private lateinit var listRc: RecyclerView

    private var addons = listOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_addons)

        urlInput = findViewById(R.id.addon_url_input)
        addBtn = findViewById(R.id.addon_add_btn)
        status = findViewById(R.id.addons_status)
        listRc = findViewById(R.id.addons_rc)
        listRc.layoutManager = LinearLayoutManager(this)

        addBtn.setOnClickListener { addFromInput() }
        findViewById<Button>(R.id.addons_phone_btn).setOnClickListener {
            startActivity(Intent(this, PhoneActivity::class.java))
        }
        findViewById<Button>(R.id.back_btn).setOnClickListener { finish() }

        refresh()
    }

    private fun refresh() {
        addons = AddonManager.getInstalled(this)
        status.text = "${addons.size} addon(s) instalado(s)"
        listRc.adapter = Adapter(addons.toMutableList())
    }

    private fun addFromInput() {
        // Aceita URL normal, com /manifest.json no fim ou link stremio://
        val url = AddonManager.normalize(urlInput.text.toString())
        if (url.isEmpty()) {
            status.text = "Digite uma URL válida."
            return
        }
        addBtn.isEnabled = false
        status.text = "Validando addon..."
        scope.launch {
            // Mesma validação usada pelo 📱 PhoneServer (baixa /manifest.json).
            val manifest = withContext(Dispatchers.IO) { AddonManager.fetchManifest(url) }
            if (manifest != null) {
                AddonManager.add(this@AddonsActivity, url)
                urlInput.text.clear()
                status.text = "${manifest.name} adicionado."
            } else {
                status.text = "Não respondeu /manifest.json — URL inválida?"
            }
            addBtn.isEnabled = true
            refresh()
        }
    }

    inner class Adapter(private val items: MutableList<String>) :
        RecyclerView.Adapter<AddonVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AddonVH {
            val v = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_addon, parent, false)
            return AddonVH(v)
        }

        override fun onBindViewHolder(holder: AddonVH, position: Int) {
            val url = items[position]
            holder.url.text = url
            holder.name.text = friendlyName(url)
            holder.removeBtn.setOnClickListener {
                AddonManager.remove(this@AddonsActivity, url)
                refresh()
            }
        }

        override fun getItemCount() = items.size
    }

    private fun friendlyName(url: String): String {
        val host = url.replace("https://", "").replace("http://", "").split("/").firstOrNull() ?: url
        return when {
            host.contains("torrentio") -> "Torrentio"
            host.contains("cinemeta") -> "Cinemeta (catálogo)"
            host.contains("mediafusion") -> "MediaFusion"
            host.contains("comet") -> "Comet"
            host.contains("jackettio") -> "Jackettio"
            host.contains("opensubtitles") -> "Subtitles"
            else -> host
        }
    }
}

/** ViewHolder do item de addon (fora do adapter — Kotlin proíbe classe dentro de inner). */
class AddonVH(v: android.view.View) : RecyclerView.ViewHolder(v) {
    val name: TextView = v.findViewById(R.id.addon_name)
    val url: TextView = v.findViewById(R.id.addon_url)
    val removeBtn: Button = v.findViewById(R.id.addon_remove_btn)
}