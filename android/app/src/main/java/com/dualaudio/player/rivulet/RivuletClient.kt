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
 *   http://127.0.0.1:11500/<infoHash>/<fileIdx>?tr=<tracker>
 *
 * O @RivuletEngine.start() cuida de subir o servidor. Este client monta URLs
 * e "prime" o torrent (dispara o primeiro GET) para garantir que metadata
 * chegue antes de entregar o vídeo ao mpv.
 */
object RivuletClient {

    private const val TAG = "RivuletClient"

    /** Limite de redirects seguidos em healthOfUrl (BestCine usa 1-2). */
    private const val MAX_REDIRECTS = 6

    /** Trackers públicos comuns — ajudam o DHT a achar peers (a TV tem DHT lento). */
    val DEFAULT_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://exodus.desync.com:6969/announce",
        "http://tracker.opentrackr.org:1337/announce",
        "udp://tracker.moeking.me:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
        "udp://tracker.internetwarriors.net:1337/announce",
    )

    /** URL local do arquivo do torrent (o GET dispara o streaming). */
    fun streamUrl(infoHash: String, fileIdx: Int?): String {
        val ih = infoHash.lowercase()
        val idx = fileIdx ?: 0
        return "${RivuletEngine.baseUrl}/$ih/$idx"
    }

    /** URL local com trackers explícitos (padrão + behaviorHints.sources). */
    fun streamUrlWithTrackers(infoHash: String, fileIdx: Int?, sources: List<String>?): String {
        val base = streamUrl(infoHash, fileIdx)
        // Sempre anexa os trackers públicos padrão (a TV precisa deles p/ achar
        // peers rápido — o DHT sozinho é lento). Se o addon forneceu sources
        // ("tracker:<url>"), adiciona também (o rivulet faz strip do prefixo).
        val addonTrackers = sources.orEmpty()
            .filter { it.startsWith("tracker:", true) }
            .map { it.removePrefix("tracker:") }
        val all = (DEFAULT_TRACKERS + addonTrackers).distinct()
        val tr = all.joinToString("&tr=") { android.net.Uri.encode(it) }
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
    /**
     * "Prime" um torrent: faz um GET com Range mínima na URL do arquivo.
     * O handler enginefs adiciona o torrent (EnsureEngine), espera a metadata
     * e responde (206 para Range satisfeito; o body fica no socket até 1 byte,
     * então fechamos logo após o header).
     *
     * IMPORTANTE: a resposta HTTP exige metadata COMPLETA (num torrent grande /
     * peer lento isso pode levar muito tempo ou nem acontecer). Por isso o
     * prime aqui é um "disparo" com timeout curto — ele inicia o torrent no
     * engine, e a VERIFICAÇÃO real (metadata/peers) é feita via poll de
     * stats (healthOfTorrent/waitReady).
     *
     * @return true se respondeu 200/206 (metadata já disponível); false se o
     *         GET expirou — o torrent ainda pode estar carregando metadata.
     */
    fun prime(infoHash: String, fileIdx: Int?, sources: List<String>?): Boolean {
        val url = streamUrlWithTrackers(infoHash, fileIdx, sources)
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                // Curto: se a metadata não chega rápido, não bloqueamos o teste
                // — o poll de stats julga (peers/swarmSize/files) logo depois.
                readTimeout = 8_000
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
    fun waitReady(infoHash: String, fileIdx: Int?, sources: List<String>?, timeoutMs: Long = 25_000): Boolean {
        val ih = infoHash.lowercase()
        val deadline = System.currentTimeMillis() + timeoutMs

        // Dispara o torrent (metadata via DHT/trackers; prime tem timeout curto
        // p/ o fallback avançar rápido quando não há peers).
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

    /**
     * Garante que o engine CONSEGUE ENTREGAR os primeiros bytes da URL local.
     *
     * Por que isto existe: no par misto "vídeo URL direto + áudio torrent", o
     * vídeo carrega em ~1s e o `audio-add` era disparado na hora. O demuxer do
     * mpv ficava ~10s esperando o piece e então falhava (error -12); tentar o
     * MESMO URL de novo era recusado instantaneamente pelo mpv, então a TV
     * ficava SEM ÁUDIO PT-BR. Pior: o engine só responde 206 quando o piece já
     * está no cache RAM, e healthOfTorrent aprova só com metadata + peers.
     *
     * Aqui fazemos a "esquenta": GET com Range e leitura real de alguns bytes,
     * em loop até o engine servir. Quando esta função retorna true, o
     * `audio-add` do mpv abre rápido e não estoura o tempo.
     */
    fun warmUpUrl(url: String, timeoutMs: Long = 25_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var attempt = 0
        while (System.currentTimeMillis() < deadline) {
            attempt++
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 10_000
                    setRequestProperty("Range", "bytes=0-65535")
                    setRequestProperty("User-Agent", "DualAudioPlayer/0.3")
                    setRequestProperty("Accept", "*/*")
                }
                try {
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val buf = ByteArray(8 * 1024)
                        val n = conn.inputStream.read(buf)
                        if (n > 0) {
                            Log.i(TAG, "warmUp OK após $attempt tentativa(s) — HTTP $code, $n bytes")
                            return true
                        }
                    } else {
                        Log.w(TAG, "warmUp: HTTP $code na tentativa $attempt")
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                Log.w(TAG, "warmUp tentativa $attempt: ${e.javaClass.simpleName}: ${e.message}")
            }
            Thread.sleep(700)
        }
        Log.w(TAG, "warmUp esgotou ${timeoutMs}ms sem entregar bytes: $url")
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

    // ---- CHECAGEM DE SAÚDE -------------------------------------------------
    // Usada pela StreamsActivity ("🩺 Testar") e pelo DetailActivity (verifica
    // a fonte ANTES de tocar). Funciona tanto para torrent quanto para URL.

    /** Extensões de arquivo que o mpv/libmpv consegue abrir como VÍDEO. */
    private val VIDEO_EXT_RE = Regex(
        "\\.(mp4|mkv|m4v|avi|mov|webm|ts|m2ts|mpg|mpeg|ogv|flv|wmv|3gp)$",
        RegexOption.IGNORE_CASE,
    )

    /** Códigos HTTP que significam "olhe o Location e siga". */
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    /**
     * Resolve o índice do ARQUIVO DE VÍDEO de um torrent a partir do metadata
     * do engine.
     *
     * O BestCine manda `fileIdx: 0` para quase tudo, mas alguns torrents têm
     * um .nfo/sample/capa no índice 0 (ou o vídeo em outro índice). Se o
     * índice pedido não apontar para um vídeo, escolhe o MAIOR arquivo com
     * extensão de vídeo (fallback: o maior arquivo). Sem metadata ainda →
     * mantém o índice pedido.
     */
    fun resolveVideoFileIdx(infoHash: String, requested: Int?): Int {
        val files = stats(infoHash)?.optJSONArray("files") ?: return requested ?: 0
        if (files.length() == 0) return requested ?: 0
        fun lengthOf(i: Int) = files.optJSONObject(i)?.optLong("length", 0L) ?: 0L
        fun nameOf(i: Int) = files.optJSONObject(i)?.optString("name", "") ?: ""
        val req = requested ?: 0
        // Índice pedido existe e é vídeo → confia no addon.
        if (req in 0 until files.length() && VIDEO_EXT_RE.containsMatchIn(nameOf(req))) return req
        // Senão, o maior arquivo de vídeo do torrent.
        val byVideo = (0 until files.length())
            .filter { VIDEO_EXT_RE.containsMatchIn(nameOf(it)) }
            .maxByOrNull { lengthOf(it) }
        if (byVideo != null) {
            if (byVideo != req) Log.i(TAG, "fileIdx $req não é vídeo — usando $byVideo (${nameOf(byVideo)})")
            return byVideo
        }
        // Sem extensão conhecida: o maior arquivo (evita .txt/.nfo minúsculos).
        val largest = (0 until files.length()).maxByOrNull { lengthOf(it) } ?: req
        if (largest != req) Log.i(TAG, "fileIdx $req sem vídeo reconhecível — usando maior arquivo $largest")
        return largest
    }

    /** Resultado da verificação de saúde de uma fonte. */
    data class HealthResult(
        val ok: Boolean,
        val kind: String,        // "torrent" | "url" | "?"
        val status: String,      // resumo exibível ao usuário
        val detail: String = "", // detalhe técnico (peers, velocidade, tipo...)
        val latencyMs: Long = 0L,
        val label: String = "",  // "VÍDEO" / "ÁUDIO" quando aplicável
        val grade: String = "",  // avaliação de qualidade: "EXCELENTE" | "BOM" | "REGULAR" | "RUIM"
        val rating: Int = 0,     // 0..5 (estrelas)
        /** Torrent aprovado mas ainda SEM metadata (não toca neste instante). */
        val pending: Boolean = false,
        /**
         * URL final DEPOIS de seguir os redirects (ex: BestCine `/r/<token>/video.mp4`
         * → 307 → `http://cdn.../movie/play/.../video.mp4`).
         *
         * Tocar a URL final é mais confiável: o mpv/ffmpeg não precisa refazer a
         * cadeia de redirect (inclusive https→http) e o Cloudflare do BestCine
         * não vê o User-Agent interno do player na primeira perna.
         */
        val finalUrl: String = "",
        /**
         * Teste INCONCLUSIVO (só para link direto): a URL não respondeu dentro
         * do timeout, mas isso NÃO prova que está quebrada — os CDNs do BestCine
         * (Cloudflare → ultrap.top → IP do dia) às vezes levam 10-20s no
         * primeiro byte. Nesse caso o par ainda deve ser tentado no player.
         */
        val soft: Boolean = false,
    ) {
        /** "★★★☆☆" — mesma representação de estrelas usada no link direto. */
        val stars: String get() = STARS.getOrElse(rating) { "" }
    }

    /** Escala de estrelas (índice = nota 0..5). */
    private val STARS = listOf("", "★☆☆☆☆", "★★☆☆☆", "★★★☆☆", "★★★★☆", "★★★★★")

    /** Rótulo textual da avaliação a partir das estrelas. */
    private fun gradeLabel(rating: Int): String = when {
        rating >= 4 -> "Excelente"
        rating == 3 -> "Bom"
        rating == 2 -> "Regular"
        else -> "Ruim"
    }

    /** Nota de uma URL direta: só a latência do GET com Range importa (0..5). */
    private fun gradeOfUrl(latencyMs: Long): Pair<String, Int> {
        val rating = when {
            latencyMs <= 1_500 -> 5
            latencyMs <= 3_000 -> 4
            latencyMs <= 6_000 -> 3
            latencyMs <= 10_000 -> 2
            else -> 1
        }
        return gradeLabel(rating) to rating
    }

    /**
     * Avaliação de uma fonte P2P (0..5) na MESMA escala do link direto
     * (EXCELENTE/BOM/REGULAR/RUIM + estrelas), mas julgada pelos sinais que
     * importam num torrent — e não pela latência do HTTP:
     *
     *  - peers CONECTADOS: são eles que entregam bytes (velocidade real);
     *  - tamanho do SWARM: risco de a fonte morrer no meio do filme;
     *  - velocidade medida (downloadSpeed): 0 = ainda não baixou, não penaliza;
     *  - tempo até a metadata: DHT/trackers lentos para achar o swarm.
     *
     * Sem metadata ainda, o swarm é o único sinal confiável — a nota fica
     * limitada a 3 estrelas (a fonte pode tocar, mas não agora).
     */
    private fun gradeOfTorrent(
        peers: Int,
        swarm: Int,
        speedBps: Double,
        latencyMs: Long,
        metadataReady: Boolean,
    ): Pair<String, Int> {
        var rating: Int
        if (!metadataReady) {
            rating = when {
                swarm >= 20 -> 3
                swarm >= 8 -> 2
                swarm >= 1 -> 1
                else -> 0
            }
        } else {
            rating = when {
                peers >= 8 -> 5
                peers >= 4 -> 4
                peers >= 2 -> 3
                peers == 1 -> 2
                else -> 1
            }
            if (swarm in 1..9) rating--
            if (speedBps > 0) {
                when {
                    speedBps >= 1024 * 1024 -> {}
                    speedBps >= 512 * 1024 -> rating--
                    speedBps >= 128 * 1024 -> rating -= 2
                    else -> rating -= 3
                }
            }
            if (latencyMs > 12_000) rating -= 2
            else if (latencyMs > 5_000) rating--
        }
        rating = rating.coerceIn(0, 5)
        return gradeLabel(rating) to rating
    }

    /**
     * Verifica uma URL direta: GET com Range mínima, seguindo redirects.
     * Considera ok quando responde 2xx/206 com Content-Type de mídia.
     *
     * IMPORTANTE (BestCine): os links `/r/<token>/video.mp4` do BestCine ficam
     * atrás do Cloudflare e exigem o header **Accept**. Sem `Accept: * / *`
     * (literalmente), o Cloudflare responde **403** mesmo com User-Agent e
     * Range corretos — era por isso que TODO link direto do BestCine dava
     * "URL falhou" no teste e tela preta no player. Os headers padrão do
     * HttpURLConnection não incluem Accept.
     *
     * Também seguimos os redirects MANUALMENTE (307/308, inclusive
     * https→http, que alguns links do BestCine usam): o
     * `instanceFollowRedirects` do Android não é confiável nesses casos.
     */
    fun healthOfUrl(url: String, headers: Map<String, String>? = null, timeoutMs: Int = 10_000): HealthResult {
        val start = System.currentTimeMillis()
        var current = url
        var redirects = 0
        return try {
            var result: HealthResult? = null
            while (result == null) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = false
                    // Defaults de navegador/player. O Accept é OBRIGATÓRIO
                    // para o Cloudflare do BestCine (sem ele: 403).
                    setRequestProperty("Range", "bytes=0-0")
                    setRequestProperty("User-Agent", "DualAudioPlayer/0.3")
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8")
                    // proxyHeaders do addon (Referer/Origin/etc.) por último,
                    // podendo sobrescrever os defaults.
                    headers?.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                val (code, type, location) = try {
                    val c = conn.responseCode
                    Triple(c, conn.contentType, conn.getHeaderField("Location"))
                } finally {
                    conn.disconnect()
                }
                if (code in REDIRECT_CODES && !location.isNullOrBlank() && redirects < MAX_REDIRECTS) {
                    current = try {
                        URL(URL(current), location).toString()
                    } catch (e: Exception) {
                        location
                    }
                    redirects++
                    continue
                }
                val lat = System.currentTimeMillis() - start
                val mediaOk = type == null || listOf(
                    "video", "audio", "mpegurl", "octet-stream", "matroska",
                    "mp4", "webm", "ogg", "dash", "vnd.apple",
                ).any { type.contains(it, true) }
                val httpOk = code in 200..299
                val ok = httpOk && mediaOk
                val (grade, rating) = gradeOfUrl(lat)
                val status = when {
                    ok -> "URL OK (HTTP $code) — $grade (${lat}ms)"
                    !httpOk -> "HTTP $code — link recusado"
                    else -> "HTTP $code mas não é mídia (${type ?: "?"})"
                }
                val host = try { URL(current).host } catch (e: Exception) { "" }
                result = HealthResult(
                    ok = ok,
                    kind = "url",
                    status = status,
                    detail = buildString {
                        append(type ?: "sem Content-Type")
                        if (host.isNotBlank()) append(" · $host")
                        if (redirects > 0) append(" · $redirects redirect(s)")
                    },
                    latencyMs = lat,
                    grade = if (ok) grade else "",
                    rating = if (ok) rating else 0,
                    finalUrl = if (ok) current else "",
                )
            }
            result
        } catch (e: Exception) {
            val msg = when (e) {
                is java.net.SocketTimeoutException -> "timeout"
                is java.net.UnknownHostException -> "DNS/host inexistente"
                is javax.net.ssl.SSLException -> "SSL: ${e.message}"
                else -> e.javaClass.simpleName
            }
            Log.w(TAG, "healthOfUrl($url): $msg")
            // Timeout é INCONCLUSIVO: os CDNs do BestCine variam muito de
            // latência (o mesmo GET já levou 5s, 15s e 20s+). Nesse caso não
            // vetamos o par — o mpv tenta abrir e o cache cobre o começo.
            // Erros definitivos (DNS/SSL/HTTP 4xx) continuam reprovando.
            val soft = e is java.net.SocketTimeoutException
            HealthResult(
                ok = false,
                kind = "url",
                status = if (soft) "Sem resposta no teste — tentando mesmo assim" else "URL inacessível — $msg",
                detail = e.message ?: "",
                latencyMs = System.currentTimeMillis() - start,
                finalUrl = if (soft) url else "",
                soft = soft,
            )
        }
    }

    /**
     * Verifica um torrent disparando-o no engine e julgando por stats reais.
     *
     * O prime HTTP só responde quando a metadata COMPLETA chega (torrents
     * grandes/poucos peers podem demorar muito). Então o teste NÃO depende do
     * retorno HTTP: dispara o torrent, faz poll de stats por até timeoutMs e
     * julga:
     *   - Fonte VIVA: swarmSize > 0 (peers achados via trackers/DHT) — mesmo
     *     que a metadata ainda esteja baixando, a fonte existe e tem peers.
     *   - Metadata OK: files > 0 (dá para tocar agora).
     *
     * @param requireMetadata quando true (playback), só aprova a fonte se a
     *   metadata já baixou (files > 0). Sem isso, um par vídeo-URL + áudio-P2P
     *   começa a tocar na hora e o `audio-add` falha porque o torrent ainda
     *   não tem metadata — a TV ficava sem o áudio PT-BR.
     */
    fun healthOfTorrent(
        infoHash: String,
        fileIdx: Int?,
        sources: List<String>?,
        timeoutMs: Long = 25_000,
        label: String = "",
        requireMetadata: Boolean = false,
    ): HealthResult {
        val ih = infoHash.lowercase()
        val start = System.currentTimeMillis()

        // Dispara o torrent (timeout curto — só inicia; o julgamento é por stats).
        prime(ih, fileIdx, sources)

        // Poll de stats até ter metadata OU sinais claros de peers (ou o tempo).
        val deadline = System.currentTimeMillis() + timeoutMs
        var peers = 0
        var speed = 0.0
        var files = 0
        var swarm = 0
        // Máximos vistos durante o poll: peers/velocidade oscilam (um poll logo
        // após conectar pode pegar 0). A nota deve refletir o MELHOR sinal.
        var maxPeers = 0
        var maxSwarm = 0
        var maxSpeed = 0.0
        while (System.currentTimeMillis() < deadline) {
            val st = stats(ih)
            if (st != null) {
                files = st.optJSONArray("files")?.length() ?: 0
                peers = st.optInt("peers", 0)
                swarm = st.optInt("swarmSize", 0)
                speed = st.optDouble("downloadSpeed", 0.0)
                if (peers > maxPeers) maxPeers = peers
                if (swarm > maxSwarm) maxSwarm = swarm
                if (speed > maxSpeed) maxSpeed = speed
                // Metadata completa + algum peer → pronto (melhor caso)
                if (files > 0 && peers > 0) break
                // Metadata veio mesmo sem peer visível ainda
                if (files > 0) break
                // Só precisa saber que a fonte está viva (modo teste)
                if (!requireMetadata && swarm > 0) break
            }
            Thread.sleep(1000)
        }
        val lat = System.currentTimeMillis() - start
        val speedTxt = when {
            maxSpeed >= 1024 * 1024 -> "%.1f MB/s".format(maxSpeed / 1024 / 1024)
            maxSpeed > 0 -> "%.0f KB/s".format(maxSpeed / 1024)
            else -> "0 KB/s"
        }

        // Julgamento:
        val metadataOk = files > 0
        val alive = maxSwarm > 0 || maxPeers > 0
        val ok = if (requireMetadata) metadataOk else metadataOk || alive
        // Avaliação na MESMA escala do link direto (EXCELENTE/BOM/... + estrelas).
        // Para torrent o que pesa é peers/swarm/velocidade — não a latência HTTP.
        val (grade, rating) = gradeOfTorrent(maxPeers, maxSwarm, maxSpeed, lat, metadataOk)
        val status = when {
            metadataOk -> "P2P OK — $maxPeers peer(s), $speedTxt — $grade"
            alive -> "P2P viva — $maxSwarm fonte(s) no swarm, metadata baixando — $grade"
            else -> "Sem peers encontrados ($maxSwarm)"
        }
        return HealthResult(
            ok = ok,
            kind = "torrent",
            status = status,
            detail = "${files} arquivo(s), $speedTxt, swarm=$maxSwarm, peers=$maxPeers",
            latencyMs = lat,
            label = label,
            grade = if (ok) grade else "",
            rating = if (ok) rating else 0,
            pending = ok && !metadataOk,
        )
    }
}
