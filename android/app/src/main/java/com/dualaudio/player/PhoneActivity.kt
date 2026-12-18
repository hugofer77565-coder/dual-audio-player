package com.dualaudio.player

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 📱 Enviar do celular — instala addons (fontes) na TV pelo navegador do celular.
 *
 * Mostra o endereço do servidor local (PhoneServer) para o usuário digitar no
 * celular, explica o passo a passo e lista os addons instalados em tempo real
 * (o servidor avisa quando o celular instala/remove algo).
 *
 * O servidor só existe enquanto a tela está visível: start() no onStart,
 * stop() no onStop — a TV não fica com porta aberta na rede à toa.
 */
class PhoneActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var urlText: TextView
    private lateinit var addonsText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_phone)

        status = findViewById(R.id.phone_status)
        urlText = findViewById(R.id.phone_url)
        addonsText = findViewById(R.id.phone_addons)

        val refreshBtn = findViewById<Button>(R.id.phone_refresh)
        val restartBtn = findViewById<Button>(R.id.phone_restart)
        findViewById<Button>(R.id.phone_back).setOnClickListener { finish() }

        refreshBtn.setOnClickListener { refreshAddons() }
        restartBtn.setOnClickListener {
            PhoneServer.stop()
            startServer()
        }

        refreshBtn.requestFocus()
        refreshAddons()
    }

    override fun onStart() {
        super.onStart()
        // Re-registra a cada entrada na tela (o onStop limpa o callback).
        PhoneServer.onAddonsChanged = {
            if (!isFinishing) {
                refreshAddons()
                status.text = "Servidor no ar — lista atualizada pelo celular"
            }
        }
        startServer()
    }

    override fun onStop() {
        PhoneServer.stop()
        PhoneServer.onAddonsChanged = null
        super.onStop()
    }

    private fun startServer() {
        val ok = PhoneServer.start(this)
        if (ok) {
            status.text = "Servidor no ar"
            urlText.text = PhoneServer.pageUrl()
        } else {
            status.text = "Não subiu — porta ${PhoneServer.PORT} em uso?"
            urlText.text = "Tente reiniciar o servidor"
        }
    }

    private fun refreshAddons() {
        val addons = AddonManager.getInstalled(this)
        addonsText.text = buildString {
            append("${addons.size} addon(s) instalado(s)\n")
            // Uma linha por addon: cabe a lista toda na tela da TV. URLs gigantes
            // (config do FenixFlix etc.) são encurtadas no meio — a URL completa
            // pode ser removida/editada pelo celular.
            for ((i, url) in addons.withIndex()) {
                append("\n${i + 1}. ${AddonManager.friendlyName(url)} — ${shorten(url)}")
            }
        }
    }

    /** Encurta URLs longas mantendo o começo e o fim (ex.: ...%7Cfallback=1). */
    private fun shorten(url: String, max: Int = 64): String =
        if (url.length <= max) url else url.take(max - 14) + "…" + url.takeLast(12)
}
