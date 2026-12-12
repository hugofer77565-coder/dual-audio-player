package com.dualaudio.player.rivulet

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente da API enginefs do rivulet-engine (mesma do stremio-server).
 *
 * No rivulet, um GET em /<infoHash>/<fileIdx> já:
 *  1. adiciona o torrent (EnsureEngine) sob demanda
 *  2. espera a metadata
 *  3. serve o arquivo com Range requests (206)
 *
 * Então, para o mpv tocar, basta uma URL:
 *   http://127.0.0.1:11470/<infoHash>/<fileIdx>?tr=<tracker>
 *
 * O @RivuletEngine.start() cuida de subir o servidor. Este client monta URLs
 * e "prime" o torrent (dispara o primeiro GET) para garantir que metadata
 * chegue antes de entregar o vídeo ao mpv.
 */
object RivuletClient {

    private const val TAG = "RivuletClient"

    /** URL local do arquivo do torrent (o GET dispara o streaming). */
    fun streamUrl(infoHash: String, fileIdx: Int?): String {
        val ih = infoHash.lowercase()
        val idx = fileIdx ?: 0
        return "${RivuletEngine.baseUrl}/$ih/$idx"
    }

    /** URL local com trackers explícitos (do behaviorHints.sources). */
    fun streamUrlWithTrackers(infoHash: String, fileIdx: Int?, sources: List<String>?): String {
        val base = streamUrl(infoHash, fileIdx)
        if (sources.isNullOrEmpty()) return base
        // stremio-core espera "tracker:<url>" / "dht:<infohash>" — o rivulet
        // faz strip do prefixo "tracker:" e usa como announce URL.
        val tr = sources
            .filter { it.startsWith("tracker:", true) }
            .joinToString("&tr=") { it.removePrefix("tracker:") }
        return if (tr.isEmpty()) base else "$base?tr=$tr"
    }

    /**
     * "Prime" um torrent: faz um GET com Range mínima na URL do arquivo.
     * O handler enginefs adiciona o torrent (EnsureEngine), espera a metadata
     * e responde (206 para Range satisfeito; o body fica no socket até 1 byte,
     * então fechamos logo após o header).
     *
     * Retorna true se o servidor respondeu 200/206 (torrent pronto p/ tocar).
     */
    fun prime(infoHash: String, fileIdx: Int?, sources: List<String>?): Boolean {
        val url = streamUrlWithTrackers(infoHash, fileIdx, sources)
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 60_000
                readTimeout = 60_000
                // Range mínima: pede 1 byte (suficiente para disparar
                // EnsureEngine + metadata + abrir o reader).
                setRequestProperty("Range", "bytes=0-0")
            }
            try {
                val code = conn.responseCode
                conn.disconnect()
                code in 200..299
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "prime($infoHash): ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    /**
     * Espera o torrent ficar pronto (metadata + streaming). Prime o torrent
     * (dispara o GET) e depois consulta stats até ter files, ou até o tempo
     * acabar.
     */
    fun waitReady(infoHash: String, fileIdx: Int?, sources: List<String>?, timeoutMs: Long = 60_000): Boolean {
        val ih = infoHash.lowercase()
        val deadline = System.currentTimeMillis() + timeoutMs

        // Dispara o torrent (pode demorar 10-60s para metadata via DHT).
        if (!prime(ih, fileIdx, sources)) {
            Log.w(TAG, "prime falhou — torrent não respondeu (sem peers?)")
        }

        while (System.currentTimeMillis() < deadline) {
            val st = stats(ih)
            if (st != null) {
                val files = st.optJSONArray("files")
                if (files != null && files.length() > 0) return true
            }
            Thread.sleep(500)
        }
        return false
    }

    /** GET /<infoHash>/stats.json — stats do torrent (null se não existe ainda). */
    fun stats(infoHash: String): JSONObject? = try {
        val url = "${RivuletEngine.baseUrl}/${infoHash.lowercase()}/stats.json"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 3000
            readTimeout = 3000
        }
        try {
            val code = conn.responseCode
            if (code != 200) return null
            val text = conn.inputStream.bufferedReader().readText()
            // O endpoint devolve "null" (JSON literal) quando não há stats —
            // comportamento documentado do server.js (Option<Statistics>).
            if (text.isBlank() || text.trim() == "null" || text.trim() == "{}") return null
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        Log.w(TAG, "stats($infoHash): ${e.javaClass.simpleName}: ${e.message}")
        null
    }
}
