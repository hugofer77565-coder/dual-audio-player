package com.dualaudio.player.rivulet

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Motor de streaming embutido: rivulet-engine (substituto do servidor de
 * streaming do Stremio) rodando em processo via librivulet-engine.so.
 *
 * Diferença-chave vs o libtorrent4j que o projeto usava:
 *  - cache 100% em RAM (RIVULET_MEMORY_CACHE_SIZE) — NUNCA grava o vídeo no
 *    disco. Resolve o problema físico da Mi TV Stick (4.8 GB de disco total).
 *  - API enginefs nativa: GET /<infoHash>/<fileIdx> já adiciona o torrent,
 *    espera metadata e serve com Range (igual ao stremio-server).
 *
 * ServerStart() BLOQUEIA a thread: rodamos numa thread dedicada (daemon).
 */
object RivuletEngine {

    private const val TAG = "RivuletEngine"
    private const val PORT = 11470

    @Volatile private var started = false
    private val serverThread: Thread? = null
    private val stopping = AtomicBoolean(false)
    private var logFile: File? = null

    val baseUrl: String get() = "http://127.0.0.1:$PORT"
    val isStarted: Boolean get() = started

    /**
     * Sobe o servidor numa thread daemon (não bloqueia o caller).
     * Chama o JNI ServerStart (bloqueante) na thread.
     * @return true se o servidor ficou no ar (heartbeat OK), false caso contrário.
     */
    @Synchronized
    fun start(context: Context): Boolean {
        if (started) return true
        RivuletNative.loadGlue()

        val filesDir = context.filesDir
        // APP_PATH: pasta estável do app (config/settings do rivulet).
        val appPath = File(filesDir, "rivulet").apply { mkdirs() }
        logFile = File(filesDir, "rivulet-server.log")

        // RAM cache: 384 MiB por stream. Com vídeo+áudio (2 torrents) fica ~768MiB.
        // A Mi Stick tem 2 GB RAM — ok. Nunca toca o disco (4.8 GB total).
        val memoryCacheBytes = (384L * 1024 * 1024).toString()

        val env = buildString {
            append("{\"APP_PATH\":\"").append(escapeJson(appPath.absolutePath)).append("\"")
            append(",\"HTTP_PORT\":\"").append(PORT).append("\"")
            append(",\"HTTPS_PORT\":\"0\"")
            append(",\"BIND_ADDRESS\":\"127.0.0.1\"")
            append(",\"RIVULET_MEMORY_CACHE_SIZE\":\"").append(memoryCacheBytes).append("\"")
            append(",\"RIVULET_DISABLE_WEBTORRENT\":\"1\"") // menos RAM/goroutines
            append(",\"RIVULET_LOG_LEVEL\":\"info\"")
            append(",\"RIVULET_ALLOWED_ORIGINS\":\"*\"")
            append("}")
        }

        val thread = Thread({
            try {
                val ret = RivuletNative.serverStart(logFile?.absolutePath, env)
                Log.i(TAG, "ServerStart retornou: $ret")
            } catch (t: Throwable) {
                Log.e(TAG, "ServerStart crashou", t)
            } finally {
                started = false
            }
        }, "rivulet-server")
        thread.isDaemon = true
        thread.start()

        // Espera o servidor ficar pronto (heartbeat). Até ~20s.
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            if (ping()) {
                started = true
                Log.i(TAG, "rivulet-engine no ar em $baseUrl (RAM cache $memoryCacheBytes bytes)")
                return true
            }
            Thread.sleep(300)
        }
        Log.e(TAG, "rivulet-engine não respondeu heartbeat em 20s — ver logcat/logFile")
        started = false
        return false
    }

    /** Ping no /heartbeat. */
    fun ping(): Boolean = try {
        val conn = java.net.URL("$baseUrl/heartbeat").openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 1500
        conn.readTimeout = 1500
        val ok = conn.responseCode == 200
        if (!ok) Log.w(TAG, "ping: código ${conn.responseCode}")
        conn.disconnect()
        ok
    } catch (e: Exception) {
        Log.w(TAG, "ping falhou: ${e.javaClass.simpleName}: ${e.message}")
        false
    }

    /** Para o servidor (ServerStop é seguro quando não rodando). */
    @Synchronized
    fun stop() {
        if (!started) return
        stopping.set(true)
        try {
            RivuletNative.serverStop()
        } catch (t: Throwable) {
            Log.w(TAG, "serverStop exceção", t)
        }
        started = false
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
