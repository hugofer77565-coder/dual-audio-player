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
    // Porta PRÓPRIA do app. NÃO usar a padrão 11470: o app oficial Stremio
    // (com.stremio.one) roda na TV e segura essa porta — o rivulet (drop-in
    // do servidor do Stremio) usaria a mesma e morre com "address already in
    // use", fazendo TODO teste dar "sem peers". 11500 evita o conflito.
    private const val PORT = 11500

    @Volatile private var started = false
    @Volatile private var serverThread: Thread? = null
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

        // RAM cache: ORÇAMENTO GLOBAL de 256 MiB (não por stream!). O engine
        // reserva ~metade do orçamento como janela de leitura à frente de cada
        // stream (~128 MiB aqui), o que já cobre ~25s de 4K. O RSS do processo
        // chega a ~2x o orçamento (~512 MiB) — 384 MiB (versão anterior) podia
        // passar de ~768 MiB de RSS e, somado ao mpv, apertava a RAM da Mi
        // Stick (2 GB) → pressão de memória/LMK e engasgos mesmo com fonte boa.
        // Nunca toca o disco (4.8 GB totais).
        val memoryCacheBytes = (256L * 1024 * 1024).toString()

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
                serverThread = null
            }
        }, "rivulet-server")
        thread.isDaemon = true
        serverThread = thread
        thread.start()

        // Espera o servidor ficar pronto (heartbeat). Até ~20s.
        // IMPORTANTE: valida que é o NOSSO rivulet (/settings serverVersion),
        // não um servidor estranho na mesma porta (ex: Stremio oficial usa 11470).
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            if (isOurServer()) {
                started = true
                Log.i(TAG, "rivulet-engine no ar em $baseUrl (RAM cache $memoryCacheBytes bytes)")
                // CRÍTICO para não travar com fonte boa: o engine vem com tetos
                // de download baixos (hard 3.5 MiB/s, soft 2.5 MiB/s). Ver
                // applyNetworkTuning(). Aplicado aqui, antes de qualquer tocar.
                applyNetworkTuning()
                return true
            }
            Thread.sleep(300)
        }
        Log.e(TAG, "rivulet-engine não respondeu heartbeat em 20s — ver logcat/logFile")
        started = false
        return false
    }

    /**
     * Aplica o tuning de rede do engine via `POST /settings`.
     *
     * O rivulet nasce com:
     *   - `btDownloadSpeedHardLimit = 3.5 MiB/s` (teto GLOBAL de download);
     *   - `btDownloadSpeedSoftLimit = 2.5 MiB/s` + `btMinPeersForStable = 5`,
     *     que **para de procurar peers** quando o torrent já baixa a 2.5 MiB/s
     *     com 5 peers conectados.
     *
     * Isso fica ABAIXO do bitrate de muito 1080p/4K. Pior no dual-áudio: o
     * player baixa DOIS arquivos ao mesmo tempo (o vídeo e o vídeo dublado de
     * onde sai a faixa de áudio), então os dois dividem um teto que já seria
     * baixo para um só → engasgo mesmo com fontes boas. Aqui zeramos os dois
     * limites (`0` = sem teto; a rede passa a ser o único limite).
     *
     * São settings de `/settings` (não variáveis de ambiente), por isso são
     * reaplicadas a cada `start()`.
     */
    private fun applyNetworkTuning() {
        val body = "{\"btDownloadSpeedHardLimit\":0,\"btDownloadSpeedSoftLimit\":0}"
        try {
            val conn = (java.net.URL("$baseUrl/settings").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 3_000
                readTimeout = 3_000
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                Log.i(TAG, "tuning de rede aplicado (HTTP $code): sem teto de download")
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "falha ao aplicar tuning de rede: ${e.javaClass.simpleName}: ${e.message}")
        }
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

    /**
     * Confirma que o servidor na nossa porta é o RIVULET (não outro app, ex:
     * o Stremio oficial usa a MESMA porta 11470 — o rivulet é drop-in do
     * servidor dele). O /settings do enginefs reporta serverVersion
     * ("4.21.0"); um servidor estranho não tem essa chave/API.
     */
    private fun isOurServer(): Boolean = try {
        val conn = java.net.URL("$baseUrl/settings").openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 1500
        conn.readTimeout = 1500
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            return false
        }
        val text = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        text.contains("serverVersion") && text.contains("4.2")
    } catch (e: Exception) {
        Log.w(TAG, "isOurServer falhou: ${e.javaClass.simpleName}")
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
        // Espera a thread do servidor encerrar de fato (a porta 11470 precisa
        // ser liberada antes de um possível restart — senão "address already in use").
        val t = serverThread
        serverThread = null
        if (t != null && t.isAlive) {
            try {
                t.join(3_000)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
