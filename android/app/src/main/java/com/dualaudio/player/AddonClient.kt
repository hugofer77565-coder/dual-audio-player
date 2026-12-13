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
) {
    val isUrl: Boolean get() = url != null
    val isTorrent: Boolean get() = infoHash != null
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
                setRequestProperty("User-Agent", "DualAudioPlayer/0.1")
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
        // "A Origem" (título BR de Inception) + sem outro idioma forte → nacional.
        val hasOther = OTHER_LANG_RE.containsMatchIn(title)
        if (!hasOther && PT_RE.containsMatchIn(title)) return true
        // pt-br / dublado explícito vence (ex: "Dual Audio [Português]").
        return Regex("pt[\\s._-]?br|portugues|português|brazilian|brasileiro|nacional|dublado", RegexOption.IGNORE_CASE).containsMatchIn(title)
    }

    private fun isPlaceholder(s: JSONObject): Boolean = PLACEHOLDER_RE.containsMatchIn(streamTitle(s))

    fun classify(s: JSONObject): StreamClassified {
        val title = streamTitle(s)
        val pt = matchPt(title)
        val is4k = isReal4k(title)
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
                sizeBytes = SIZE_RE.find(s.optString("title"))?.let {
                    val v = it.groupValues[1].toDoubleOrNull() ?: 0.0
                    when (it.groupValues[2].uppercase()) {
                        "GB" -> (v * 1e9).toLong()
                        "MB" -> (v * 1e6).toLong()
                        else -> (v * 1e3).toLong()
                    }
                },
                behaviorHints = bh,
            ),
            group = group,
            pt = pt,
            is4k = is4k,
            score = score,
        )
    }

    /**
     * Busca streams de um addon e retorna os classificados (sem placeholders).
     */
    suspend fun fetchStreams(addon: String, type: String, imdbId: String): List<StreamClassified> {
        val base = addon.trimEnd('/')
        val manifest = fetchJson("$base/manifest.json") ?: return emptyList()
        val types = manifest.optJSONArray("resources")
            ?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val r = arr.optJSONObject(i)
                    if (r?.optString("name") == "stream") r.optJSONArray("types") else null
                }.flatMap { typesArr -> (0 until typesArr.length()).map { typesArr.optString(it) } }
            } ?: emptyList()

        val useType = when {
            types.contains(type) -> type
            types.contains("movie") -> "movie"
            else -> "movie"
        }

        val data = fetchJson("$base/stream/$useType/$imdbId.json") ?: return emptyList()
        val streams = data.optJSONArray("streams") ?: return emptyList()

        // A Mi TV Stick é lenta; o org.json + regex + alocação por stream custa caro
        // para 500+ streams (ex: Torrentio). Limitamos o processamento aos N
        // primeiros (o Torrentio já vem ordenado por seeders/qualidade). Os
        // melhores 4K/PT-BR quase sempre estão no topo.
        val capped = minOf(streams.length(), MAX_STREAMS_PER_ADDON)
        val result = ArrayList<StreamClassified>(capped)
        for (i in 0 until capped) {
            val s = streams.optJSONObject(i) ?: continue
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
     * Critérios em ordem:
     *   1. Qualidade/resolução (4K > 1080p > 720p > resto) — pelo score
     *   2. Seeders (torrent mais vivo = carrega rápido)
     *   3. Menor tamanho (streaming mais rápido)
     */
    fun orderStremio(streams: List<StreamClassified>): List<StreamClassified> {
        return streams.sortedWith(compareByDescending<StreamClassified> {
            // nível de resolução
            val t = it.stream.title
            when {
                Regex("(?:2160p|4k|uhd)", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 3000
                Regex("1080p", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 2000
                Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 1000
                else -> 0
            } + it.score
        }.thenByDescending {
            it.stream.seeders ?: 0
        }.thenBy {
            it.stream.sizeBytes ?: Long.MAX_VALUE
        })
    }

    /** Descrição amigável de um stream (qualidade + codec + seeders + tamanho). */
    fun describe(s: StreamClassified): String {
        val title = s.stream.title
        val badge = when {
            s.is4k -> "4K "
            Regex("1080p", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "1080p "
            Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "720p "
            else -> ""
        }
        val codec = when {
            Regex("av1", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "AV1 "
            Regex("(h265|hevc|x265)", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "HEVC "
            Regex("(h264|x264)", RegexOption.IGNORE_CASE).containsMatchIn(title) -> "H264 "
            else -> ""
        }
        val seeds = s.stream.seeders?.let { "👤$it " } ?: ""
        val size = s.stream.sizeBytes?.let { formatSize(it) } ?: ""
        return "$badge$codec$seeds$size".trim()
    }

    private fun formatSize(bytes: Long): String {
        val gb = bytes / 1e9
        val mb = bytes / 1e6
        return if (gb >= 1) "%.1fGB".format(gb) else "%.0fMB".format(mb)
    }
}
