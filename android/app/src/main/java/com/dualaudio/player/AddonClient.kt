package com.dualaudio.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente de addons Stremio — porta do protótipo Node (src/index.js).
 * Consulta /manifest.json e /stream/{type}/{id}.json de cada addon,
 * classifica os streams e escolhe o melhor par vídeo+áudio.
 */
data class Stream(
    val title: String,
    val url: String?,
    val infoHash: String?,
    val fileIdx: Int?,
    val seeders: Int?,
    val sizeBytes: Long?,
    val behaviorHints: JSONObject?,
    /** Trackers/sources do stream. BestCine põe `sources` no TOPO (não em behaviorHints). */
    val sources: List<String>? = null,
    /** Headers HTTP exigidos pelo servidor (ex: Referer/Origin do BestCine Maya/vimeos). */
    val proxyHeaders: Map<String, String>? = null,
    /** Bandeira de idioma do stream (ex: 🇧🇷 / 🇺🇸 / 🇵🇹) — estilo Stremio/BestCine. */
    val flag: String? = null,
    /** Fonte/servidor da mídia (ex: "Servidor Athena") — BestCine. */
    val server: String? = null,
    /** Resolução do `name` do addon (ex: "1080p", "4K HDR") — BestCine coloca aqui. */
    val res: String? = null,
    /** Título limpo para a UI (remove emojis/multilinha do BestCine). */
    val displayTitle: String = "",
) {
    val isUrl: Boolean get() = url != null
    val isTorrent: Boolean get() = infoHash != null
    val shownTitle: String get() = displayTitle.ifBlank { title }
}

data class StreamClassified(
    val stream: Stream,
    val group: String, // video4k | audioPt | audioOther | unknowable
    val pt: Boolean,
    val is4k: Boolean,
    val score: Int,
)

data class DualPair(
    val video: StreamClassified,
    val audio: StreamClassified,
) {
    val playable: Boolean get() = video.stream.isUrl && audio.stream.isUrl
}

class AddonClient {

    companion object {
        val DEFAULT_ADDONS = listOf(
            "https://torrentio.strem.fun",
            "https://torrentio.strem.fun/realdebrid",
            "https://mediafusion.elfhosted.com",
            "https://comet.elfhosted.com",
            "https://jackettio.elfhosted.com",
        )

        // Limite de streams processados por addon (a TV é lenta; o Torrentio
        // devolve 500 e o Stremio real também limita). 260 cobre os principais
        // releases BR (que têm menos seeders mas são os dublados PT-BR).
        private const val MAX_STREAMS_PER_ADDON = 260
        // Limite por grupo na escolha do par (evita combinações O(n²) gigantes).
        private const val MAX_PER_GROUP = 12

        // Regex de PT-BR (porta do classify.js)
        private val PT_RE = Regex("(pt[\\s._-]?br|portugues|português|brazilian|brasileiro|nacional|dublado|dubbed|legendado\\s*pt|dual[\\s._-]*audio|áudio\\s*dual|a\\s*origem)", RegexOption.IGNORE_CASE)
        // "Legendado" = áudio ORIGINAL com legenda: nunca é a faixa PT-BR, mesmo
        // que o título do filme esteja em português (caso real: "A Origem").
        private val LEGENDADO_RE = Regex("legendado|\\[L\\]|\\bLEG\\b", RegexOption.IGNORE_CASE)
        // Grupos de release BRASILEIROS confiáveis: sempre têm faixa dublada PT-BR
        // como áudio (ex: 210GJI, BLUDV/Carlos José, Belex). "A Origem" é o título
        // nacional de Inception.
        private val BR_GROUP_RE = Regex("(210GJI|BLUDV|Belex|Carlos\\s*José|Vida\\s*em\\s*HD|toffi|mao\\s*do\\s*rabiscador|Olho\\s*de\\s*Video)", RegexOption.IGNORE_CASE)
        private val OTHER_LANG_RE = Regex("hindi|tamil|telugu|castellano|español|spanish|latino|\\blat\\b|cinecalidad|newpct|descargas2020|mexican|rifftrax|riiftrax|french|français|vff|vf2|vostfr|italian|italiano|\\bita\\b|german|deutsch|\\bger\\b|russian|рус|\\bukr\\b|chinese|\\bchin\\b|\\bjap\\b|korean|polish|\\bcz\\b|\\bhun\\b", RegexOption.IGNORE_CASE)
        private val RES_4K_RE = Regex("(?:^|[\\s._-])(?:2160p|4k)(?:[\\s._-]|$)", RegexOption.IGNORE_CASE)
        private val RES_HD_RE = Regex("1080p|720p", RegexOption.IGNORE_CASE)
        private val SEEDERS_RE = Regex("👤\\s*(\\d+)")
        private val SIZE_RE = Regex("💾\\s*([\\d.]+)\\s*(GB|MB|KB)", RegexOption.IGNORE_CASE)
        private val PLACEHOLDER_RE = Regex("configure|access streams|kindly|setup|set up|api key|token|login", RegexOption.IGNORE_CASE)
    }

    suspend fun fetchJson(url: String, timeoutMs: Int = 15000): JSONObject? =
        withContext(Dispatchers.IO) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "DualAudioPlayer/0.3")
                // Cloudflare (BestCine) recusa requests sem Accept com 403.
                setRequestProperty("Accept", "application/json, */*")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("HTTP $code — $url")
                val text = conn.inputStream.bufferedReader().readText()
                if (text.isBlank()) null else JSONObject(text)
            } finally {
                conn.disconnect()
            }
        }

    fun streamTitle(s: JSONObject): String =
        s.optJSONObject("behaviorHints")?.optString("filename", "")
            ?.takeIf { it.isNotBlank() }
            ?: s.optString("title").takeIf { it.isNotBlank() }
            ?: s.optString("name")
            ?: ""

    private fun isReal4k(title: String): Boolean {
        if (RES_4K_RE.containsMatchIn(title)) return true
        return title.contains("uhd", true) && (title.contains("2160p", true) || title.contains("4k", true))
    }

    private fun matchPt(title: String): Boolean {
        // Grupo BR (210GJI, BLUDV/Carlos José, Belex...) → release nacional com
        // faixa dublada PT-BR garantida (mesmo que o título diga "dual audio").
        if (BR_GROUP_RE.containsMatchIn(title)) return true
        // pt-br / dublado explícito vence (ex: "Dual Audio [Português]").
        if (Regex("pt[\\s._-]?br|portugues|português|brazilian|brasileiro|nacional|dublado", RegexOption.IGNORE_CASE).containsMatchIn(title)) return true
        // "Legendado"/[L] = áudio original com legenda → não é PT-BR. Isto evita
        // que releases internacionais do filme "A Origem" caiam no grupo PT só
        // porque o título está traduzido.
        if (LEGENDADO_RE.containsMatchIn(title)) return false
        // "A Origem" (título BR de Inception) + sem outro idioma forte → nacional.
        val hasOther = OTHER_LANG_RE.containsMatchIn(title)
        return !hasOther && PT_RE.containsMatchIn(title)
    }

    private fun isPlaceholder(s: JSONObject): Boolean = PLACEHOLDER_RE.containsMatchIn(streamTitle(s))

    /**
     * Extrai a bandeira de idioma de um stream. O BestCine marca no título
     * ("🇧🇷 Dublado", "🔀 Dual (🇧🇷 PT-BR)", "🇺🇸 Legendado [L]", "🇵🇹 Portugal PT")
     * e também no behaviorHints.filename. Prioridade:
     *   1. comportamento de áudio PT-BR explícito (🇧🇷 / "Dublado" / "PT-BR")
     *   2. flag explícita no título (🇺🇸 🇵🇹 🇪🇸 ...)
     *   3. bandeira derivada do filename (ex: "DUBLADO", "PT-BR", "MULTi")
     */
    private fun extractFlag(titleLines: List<String>, filename: String): String {
        // Flags nacionais explícitas no título (ordem de prioridade: BR primeiro)
        val flagPriority = listOf(
            "🇧🇷" to "PT-BR",
            "🇺🇸" to "EN",
            "🇵🇹" to "PT",
            "🇪🇸" to "ES",
            "🇬🇧" to "EN",
            "🇫🇷" to "FR",
            "🇩🇪" to "DE",
            "🇮🇹" to "IT",
        )
        for ((f, label) in flagPriority) {
            for (line in titleLines) {
                if (line.contains(f)) return label
            }
        }
        // Palavras-chave de áudio no título (sem flag explícita)
        val joined = titleLines.joinToString(" ")
        if (Regex("dublado|portugues|português|pt[\\s._-]?br|dual[\\s._-]*audio|áudio\\s*dual", RegexOption.IGNORE_CASE)
                .containsMatchIn(joined)) return "PT-BR"
        if (Regex("legendado|legenda", RegexOption.IGNORE_CASE).containsMatchIn(joined)) return "EN [Leg]"
        // filename: procura PT-BR/dublado também
        if (Regex("dublado|portugues|português|pt[\\s._-]?br|nacional", RegexOption.IGNORE_CASE)
                .containsMatchIn(filename)) return "PT-BR"
        return ""
    }

    /** Extrai o nome do servidor/fonte ("Servidor Athena", "Servidor Luna P2P"). */
    private fun extractServer(titleLines: List<String>): String? =
        titleLines.firstOrNull { it.contains("Servidor", true) }?.trim()

    /** Extrai o tamanho em bytes: comportamento > _sizeBytes/_videoSize > 💾 do title. */
    private fun extractSize(s: JSONObject, title: String): Long? {
        val bh = s.optJSONObject("behaviorHints")
        val bhSize = bh?.optLong("videoSize")?.takeIf { it > 0 }
            ?: bh?.optLong("size")?.takeIf { it > 0 }
        if (bhSize != null) return bhSize
        for (key in listOf("_sizeBytes", "_videoSize", "sizeBytes")) {
            val v = s.optLong(key)
            if (v > 0) return v
        }
        return SIZE_RE.find(title)?.let {
            val v = it.groupValues[1].toDoubleOrNull() ?: 0.0
            when (it.groupValues[2].uppercase()) {
                "GB" -> (v * 1e9).toLong()
                "MB" -> (v * 1e6).toLong()
                else -> (v * 1e3).toLong()
            }
        }
    }

    /** Título limpo para a UI (remove emojis/multilinha/servidor do BestCine). */
    private fun cleanTitle(raw: String): String {
        val parts = raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val first = parts.firstOrNull() ?: return raw
        // Remove emojis do início ("🎬 A Origem" → "A Origem")
        return first.replace(Regex("^[\\p{So}\\p{Sk}]+\\s*"), "")
            .ifBlank { first }
    }

    /** Extrai os trackers/sources do stream (topo OU behaviorHints). */
    private fun extractSources(s: JSONObject, bh: JSONObject?): List<String>? {
        val top = s.optJSONArray("sources")
            ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }
        if (top != null && top.isNotEmpty()) return top
        return bh?.optJSONArray("sources")
            ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }
            ?.takeIf { it.isNotEmpty() }
    }

    /** Extrai proxyHeaders.request (headers HTTP exigidos pelo servidor). */
    private fun extractProxyHeaders(bh: JSONObject?): Map<String, String>? {
        val req = bh?.optJSONObject("proxyHeaders")?.optJSONObject("request") ?: return null
        if (req.length() == 0) return null
        val out = LinkedHashMap<String, String>()
        for (k in req.keys()) {
            val v = req.optString(k)
            if (v.isNotBlank()) out[k] = v
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /** Extrai a resolução do `name` do addon. O BestCine usa "BestCine\n1080p",
     * "BestCine\n4K HDR", "BestCine\n720p". Retorna "1080p"/"4K HDR"/"720p" ou null. */
    private fun extractRes(s: JSONObject): String? {
        val name = s.optString("name").takeIf { it.isNotBlank() } ?: return null
        val m = Regex("(?i)(4k[\\s._-]?hdr|2160p|1080p|720p|480p|4k|uhd)").find(name)
        val raw = m?.value?.trim() ?: return null
        return when {
            raw.contains("4k", true) -> "4K HDR"
            raw.contains("2160p", true) -> "4K"
            raw.contains("1080p", true) -> "1080p"
            raw.contains("720p", true) -> "720p"
            raw.contains("480p", true) -> "480p"
            else -> raw.uppercase()
        }
    }

    fun classify(s: JSONObject): StreamClassified {
        val title = streamTitle(s)
        // IMPORTANTE: para o BestCine, o `title` original do JSON contém a bandeira
        // e o servidor ("🎬 A Origem | 🌀 Filme | ⚡ Servidor Kratos P2P | 🇺🇸 Legendado [L]").
        // O `streamTitle()` prioriza behaviorHints.filename (release name), então
        // extraímos flag/server do `title` cru do addon.
        val rawTitle = s.optString("title").takeIf { it.isNotBlank() } ?: title
        val titleLines = rawTitle.split("\n").map { it.trim() }
        val filename = s.optJSONObject("behaviorHints")?.optString("filename") ?: ""
        // displayTitle: para o BestCine, o `title` cru tem cara de addon
        // ("🎬 A Origem | ⚡ Servidor X | 🇧🇷 Dublado") — é isso que o usuário
        // reconhece como "do BestCine". O filename (release name internacional)
        // vai para a meta como detalhe de qualidade/codec.
        val clean = cleanTitle(rawTitle)
        val flag = extractFlag(titleLines, filename)
        val server = extractServer(titleLines)
        val res = extractRes(s)
        // Bandeira de áudio do addon tem prioridade sobre a heurística de PT-BR
        val flagPt = flag.contains("PT-BR") || flag.contains("🇧🇷")
        val pt = if (flagPt) true else matchPt(title)
        val is4k = isReal4k(title) || (res?.contains("4K", true) == true)
        val isHd = RES_HD_RE.containsMatchIn(title)

        val group = when {
            is4k -> "video4k"
            pt -> "audioPt"
            isHd -> "audioOther"
            else -> "unknowable"
        }

        var score = 0
        if (is4k) score += 40
        if (RES_HD_RE.containsMatchIn(title)) score += 30
        if (title.contains("bluray", true) || title.contains("remux", true)) score += 10
        if (title.contains("hdr", true) || title.contains("dolby", true)) score += 3

        // Codec: a Mi TV Stick 4K (Amlogic) decodifica H.264 e HEVC por hardware,
        // mas o AV1 falha ("ACodec: Failed to allocate buffers"). Penalizamos
        // AV1 forte e bonificamos H.265/HEVC (bom 4K) e H.264 (mais compatível).
        if (title.contains("av1", true)) score -= 35
        if (title.contains("h265", true) || title.contains("hevc", true) || title.contains("x265", true)) score += 10
        if (title.contains("h264", true) || title.contains("x264", true) || title.contains("h.264", true)) score += 6

        val bh = s.optJSONObject("behaviorHints")
        return StreamClassified(
            stream = Stream(
                title = title,
                url = s.optString("url").takeIf { it.isNotBlank() },
                infoHash = s.optString("infoHash").takeIf { it.isNotBlank() },
                fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx") else null,
                seeders = SEEDERS_RE.find(s.optString("title"))?.groupValues?.get(1)?.toIntOrNull(),
                sizeBytes = extractSize(s, s.optString("title")),
                behaviorHints = bh,
                sources = extractSources(s, bh),
                proxyHeaders = extractProxyHeaders(bh),
                flag = flag,
                server = server,
                res = res,
                displayTitle = clean,
            ),
            group = group,
            pt = pt,
            is4k = is4k,
            score = score,
        )
    }

    /**
     * Busca streams de um addon e retorna os classificados (sem placeholders).
     *
     * O BestCine declara `manifest.resources` como array de STRINGS
     * (["catalog","meta","stream"]), não como objetos com `types`. Antes o
     * parsing só lia objetos → `types` vazio → o tipo caía sempre em "movie" →
     * séries eram buscadas em /stream/movie/ttXXXX:S:E.json → 0 streams.
     * Agora `declaredStreamTypes()` entende os dois formatos e o fallback
     * tenta series/movie.
     */
    suspend fun fetchStreams(addon: String, type: String, imdbId: String): List<StreamClassified> {
        val base = addon.trimEnd('/')
        val manifest = fetchJson("$base/manifest.json") ?: return emptyList()
        // O protocolo Stremio permite `resources` como array de STRINGS
        // (["catalog","meta","stream"]) OU de OBJETOS ([{"name":"stream","types":[...]}]).
        // O BestCine usa strings — antes o código só lia objetos, então `types`
        // ficava vazio e séries eram buscadas em /stream/movie/ttXXXX:S:E.json → 0 streams.
        val types = declaredStreamTypes(manifest)

        // Tipo a usar na URL do /stream. Se o manifest não declara tipos
        // (BestCine usa resources como strings), confia no `type` da UI.
        val useType = when {
            types.contains(type) -> type
            types.contains("movie") -> "movie"
            types.isNotEmpty() -> types.first()
            type == "series" || type == "tv" -> type
            else -> "movie"
        }

        // Busca primária + fallback: se o tipo primário falhar (null ou 0
        // streams), tenta o outro (movie/series).
        val candidates = if (useType == "movie") listOf("movie", "series") else listOf(useType, "movie")
        var streams: List<StreamClassified>? = null
        for (c in candidates) {
            val data = fetchJson("$base/stream/$c/$imdbId.json")
            val arr = data?.optJSONArray("streams") ?: continue
            if (arr.length() == 0) continue
            streams = classifyAll(arr)
            if (!streams.isNullOrEmpty()) break
        }
        val finalStreams = streams ?: emptyList()
        if (finalStreams.isEmpty()) return emptyList()

        // Limitamos o processamento aos N primeiros (a Mi TV é lenta com 500+
        // streams do Torrentio). Os melhores 4K/PT-BR quase sempre estão no topo.
        return finalStreams.take(MAX_STREAMS_PER_ADDON)
    }

    /**
     * Tipos que o addon declara para o recurso `stream`. Suporta os DOIS
     * formatos do protocolo:
     *  - resources: ["stream", "catalog"]                     → array de strings
     *  - resources: [{"name":"stream","types":["movie",...]}] → array de objetos
     */
    private fun declaredStreamTypes(manifest: JSONObject): List<String> {
        val arr = manifest.optJSONArray("resources") ?: return emptyList()
        // Tenta objetos primeiro (addon-sdk clássico)
        val fromObjects = (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i)
            if (r?.optString("name") == "stream") r.optJSONArray("types") else null
        }.flatMap { typesArr -> (0 until typesArr.length()).map { typesArr.optString(it) } }
        if (fromObjects.isNotEmpty()) return fromObjects
        // Formatos de strings: se "stream" está listado, o addon atende qualquer
        // tipo suportado — usamos os `types` raiz do manifest como fallback.
        val hasStream = (0 until arr.length()).any { idx -> arr.optString(idx) == "stream" }
        if (hasStream) {
            return manifest.optJSONArray("types")
                ?.let { t -> (0 until t.length()).map { t.optString(it) } }
                ?: emptyList()
        }
        return emptyList()
    }

    /** Classifica um array JSON de streams (ignora placeholders de configuração). */
    private fun classifyAll(arr: org.json.JSONArray): List<StreamClassified> {
        val capped = minOf(arr.length(), MAX_STREAMS_PER_ADDON)
        val result = ArrayList<StreamClassified>(capped)
        for (i in 0 until capped) {
            val s = arr.optJSONObject(i) ?: continue
            if (isPlaceholder(s)) continue
            result.add(classify(s))
        }
        return result
    }

    /**
     * Escolhe o melhor par (porta do pair.js): prioriza url > health (seeders+size).
     */
    fun bestPair(groups: Map<String, List<StreamClassified>>): DualPair? =
        bestPairs(groups, 1).firstOrNull()

    /**
     * Retorna os N melhores pares, ordenados do melhor para o pior.
     * Usado pelo fallback automático: se o primeiro par não conectar aos peers
     * (torrent morto), tenta o próximo.
     */
    fun bestPairs(groups: Map<String, List<StreamClassified>>, limit: Int): List<DualPair> {
        fun health(it: StreamClassified): Double {
            var s = it.score.toDouble()
            val seeds = it.stream.seeders ?: 0
            s += minOf(50.0, seeds / 4.0)
            it.stream.sizeBytes?.let { size ->
                val gb = size / 1e9
                s += when {
                    gb > 3.5 -> -100  // não cabe na TV junto com o áudio
                    gb > 2.5 -> -50
                    gb > 1.5 -> -15
                    gb > 0.8 -> 0
                    else -> 8
                }
            }
            return s
        }
        fun audioHealth(it: StreamClassified): Double {
            var s = health(it)
            it.stream.sizeBytes?.let { size ->
                val gb = size / 1e9
                s += when {
                    gb > 2.0 -> -60   // áudio >2GB não precisa (é só faixa de áudio)
                    gb > 1.0 -> -10
                    else -> 0
                }
            } ?: run { s -= 5 }
            return s
        }
        val hasUrl = { it: StreamClassified -> it.stream.isUrl }

        // Pré-seleciona top-N de cada grupo (por score) para limitar o O(n²)
        // e acelerar na TV. Os melhores (4K, PT-BR, mais seeders) ficam no topo.
        fun topN(key: String): List<StreamClassified> =
            groups[key].orEmpty()
                .sortedByDescending { it.score + (it.stream.seeders ?: 0) / 4.0 }
                .take(MAX_PER_GROUP)

        data class C(val level: Int, val v: StreamClassified, val a: StreamClassified)
        val combos = mutableListOf<C>()
        fun push(vArr: List<StreamClassified>, aArr: List<StreamClassified>, level: Int) {
            for (v in vArr) for (a in aArr) if (v !== a) combos.add(C(level, v, a))
        }
        // Ordem de preferência de papel — o objetivo central é 4K + PT-BR:
        //   nível 0: vídeo 4K + áudio PT-BR  (o ideal — vence qualquer outro)
        //   nível 1: vídeo 4K + áudio outro  (4K sem PT-BR)
        //   nível 2: vídeo HD + áudio PT-BR
        //   nível 3+: sem 4K ou sem PT-BR (pior)
        push(topN("video4k"), topN("audioPt"), 0)
        push(topN("video4k"), topN("audioOther"), 1)
        push(topN("video4k"), topN("unknowable"), 2)
        push(topN("audioOther"), topN("audioPt"), 3)
        push(topN("unknowable"), topN("audioPt"), 3)
        push(topN("audioOther"), topN("audioOther"), 4)
        push(topN("unknowable"), topN("audioOther"), 4)
        push(topN("unknowable"), topN("unknowable"), 5)

        // Pontuação numérica explícita (maior = melhor) — evita bugs de comparador:
        //  100000: par 100% url (Debrid) muito à frente
        //   10000: bônus por url no par (tocável direto)
        //    3000: nível de papel (0 = 4K+PT-BR > 1 = 4K > 2 = HD+PT > ...)
        //   health: seeders + tamanho (fonte viva e rápida)
        return combos
            .map { c ->
                val urlBoth = if (hasUrl(c.v) && hasUrl(c.a)) 1 else 0
                val urlCount = (if (hasUrl(c.v)) 1 else 0) + (if (hasUrl(c.a)) 1 else 0)
                val score = urlBoth * 100000 + urlCount * 10000 + (5 - c.level) * 3000 + health(c.v) + audioHealth(c.a)
                c to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { DualPair(it.first.v, it.first.a) }
    }

    /**
     * Ordena streams no estilo do Stremio: as MELHORES primeiro.
     *
     * Para "voltar a aparecer" os mp4 diretos do BestCine (Servidor
     * Selene/Helios/Apollo/Zara/Lya — /r/.../video.mp4), que tocam na hora sem
     * depender de DHT/torrent (gargalo da TV), a entrega por URL ganha um
     * nível de resolução "equivalente" um degrau acima do P2P da mesma faixa:
     *
     *   URL 4K > P2P 4K > URL 1080p > P2P 1080p > URL 720p > P2P 720p > resto
     *
     * Assim os mp4 aparecem logo abaixo dos 4K (e os 1080p mp4 vêm antes dos
     * 1080p P2P), sem jogar um 720p/480p por cima de um 4K.
     */
    fun orderStremio(streams: List<StreamClassified>): List<StreamClassified> {
        return streams.sortedWith(
            compareByDescending<StreamClassified> {
                val t = it.stream.title
                val r = it.stream.res
                val isUrl = it.stream.isUrl
                val resLevel = when {
                    r?.contains("4K", true) == true -> 3000
                    Regex("(?:2160p|4k|uhd)", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 3000
                    r?.contains("1080p", true) == true -> 2000
                    Regex("1080p", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 2000
                    r?.contains("720p", true) == true -> 1000
                    Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 1000
                    else -> 0
                }
                // URL direta (⚡) = degrau acima do P2P da mesma resolução
                val deliveryBoost = if (isUrl) 500 else 0
                deliveryBoost + resLevel + it.score
            }
                .thenByDescending {
                    it.stream.seeders ?: 0
                }
                .thenBy {
                    it.stream.sizeBytes ?: Long.MAX_VALUE
                }
        )
    }

    /** Descrição amigável de um stream (resolução · codec · seeds · tamanho · entrega). */
    fun describe(s: StreamClassified): String {
        val title = s.stream.title
        val res = s.stream.res
        val parts = mutableListOf<String>()
        s.stream.flag?.let { UiText.clean(it) }?.takeIf { it.isNotBlank() }?.let { parts += it }
        s.stream.server?.let { UiText.clean(it) }?.takeIf { it.isNotBlank() }?.let { parts += it }
        val badge = when {
            !res.isNullOrBlank() -> UiText.clean(res)
            s.is4k -> "4K"
            Regex("1080p", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "1080p"
            Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "720p"
            else -> ""
        }
        if (badge.isNotBlank()) parts += badge.trim()
        val codec = when {
            Regex("av1", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "AV1"
            Regex("(h265|hevc|x265)", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "HEVC"
            Regex("(h264|x264)", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "H264"
            else -> ""
        }
        if (codec.isNotBlank()) parts += codec
        s.stream.seeders?.let { parts += "$it seeds" }
        s.stream.sizeBytes?.let { parts += formatSize(it) }
        // Entrega tocável: URL direta (BestCine /r/.../video.mp4, Debrid).
        if (s.stream.isUrl) parts += "Direto"
        return parts.joinToString("  ·  ")
    }

    private fun formatSize(bytes: Long): String {
        val gb = bytes / 1e9
        val mb = bytes / 1e6
        return if (gb >= 1) "%.1f GB".format(gb) else "%.0f MB".format(mb)
    }
}
