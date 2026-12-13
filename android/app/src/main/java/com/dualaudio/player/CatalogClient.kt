package com.dualaudio.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Um item de catálogo/meta do Stremio (ex: um filme). */
data class MetaItem(
    val id: String,        // ex: "tt1375666" ou "tt1375666:1:1" (série:ep)
    val type: String,      // movie | series
    val name: String,
    val poster: String?,
    val background: String?,
    val year: String?,     // releaseInfo
    val description: String?,
    /** Temporadas da série (preenchido só para type=series na meta). */
    val seasons: List<Int> = emptyList(),
    /** Episódios: lista de (temporada, episódio, nome). */
    val videos: List<SeriesVideo> = emptyList(),
)

/** Um episódio de série (meta.videos do Stremio). */
data class SeriesVideo(
    val season: Int,
    val episode: Int,
    val name: String,
)

/** Cliente de catálogo/meta/busca — protocolo Stremio (Cinemeta e addons). */
class CatalogClient {

    /** Busca um JSON (rodar em IO). Retorna null em erro/timeout (não lança). */
    private suspend fun getJson(url: String, timeoutMs: Int = 15000): JSONObject? =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "DualAudioPlayer/0.2")
                }
                if (conn.responseCode !in 200..299) return@withContext null
                val text = conn.inputStream.bufferedReader().readText()
                if (text.isBlank()) null else JSONObject(text)
            } catch (e: Exception) {
                // timeout/erro de rede/parse — não derruba o catálogo
                android.util.Log.w("CatalogClient", "getJson falhou: ${e.javaClass.simpleName} $url")
                null
            } finally {
                conn?.disconnect()
            }
        }

    private fun parseMetas(json: JSONObject?): List<MetaItem> {
        if (json == null) return emptyList()
        val arr = json.optJSONArray("metas") ?: return emptyList()
        val out = ArrayList<MetaItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(parseMeta(o))
        }
        return out
    }

    private fun parseMeta(o: JSONObject): MetaItem {
        val videos = ArrayList<SeriesVideo>()
        val seasonsSet = sortedSetOf<Int>()
        o.optJSONArray("videos")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val s = v.optInt("season", -1)
                val e = v.optInt("episode", -1)
                if (s >= 0) {
                    seasonsSet.add(s)
                    videos.add(SeriesVideo(s, e, v.optString("name")))
                }
            }
        }
        return MetaItem(
            id = o.optString("id"),
            type = o.optString("type", "movie"),
            name = o.optString("name"),
            poster = o.optString("poster").takeIf { it.isNotBlank() },
            background = o.optString("background").takeIf { it.isNotBlank() },
            year = o.optString("releaseInfo").takeIf { it.isNotBlank() },
            description = o.optString("description").takeIf { it.isNotBlank() },
            seasons = seasonsSet.filter { it > 0 },
            videos = videos,
        )
    }

    /**
     * Catálogo de um addon: tenta cada addon de catálogo instalado até achar
     * metas. Retorna a primeira fonte com resultados.
     */
    suspend fun catalog(context: android.content.Context, type: String, catalogId: String): List<MetaItem> {
        for (addon in catalogAddons(context)) {
            val url = "${addon}/catalog/$type/$catalogId.json"
            val metas = parseMetas(getJson(url, 12000))
            if (metas.isNotEmpty()) return metas
        }
        return emptyList()
    }

    /** Meta de um item (detalhe) — Cinemeta é a fonte de referência. */
    suspend fun meta(context: android.content.Context, type: String, id: String): MetaItem? {
        for (addon in catalogAddons(context)) {
            val url = "${addon}/meta/$type/$id.json"
            val json = getJson(url, 12000)
            val meta = json?.optJSONObject("meta")?.let { parseMeta(it) }
            if (meta != null && meta.id.isNotBlank()) return meta
        }
        return null
    }

    /** Busca por título (formato Stremio: /catalog/.../search=<q>.json). */
    suspend fun search(context: android.content.Context, type: String, query: String): List<MetaItem> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        for (addon in catalogAddons(context)) {
            val url = "${addon}/catalog/$type/top/search=${android.net.Uri.encode(q)}.json"
            val metas = parseMetas(getJson(url, 12000))
            if (metas.isNotEmpty()) return metas
        }
        return emptyList()
    }

    /** Um catálogo de um addon (para o Discover). */
    data class AddonCatalog(
        val addonBase: String,
        val type: String,      // movie | series | tv
        val catalogId: String, // ex: "top", "bestcine_series"
        val name: String,      // nome amigável do catálogo
        val addonLabel: String,
    )

    /** Descobre os catálogos de TODOS os addons instalados (estilo Stremio Discover). */
    suspend fun discoverCatalogs(context: android.content.Context): List<AddonCatalog> {
        val addons = AddonManager.getInstalled(context)
        val out = ArrayList<AddonCatalog>()
        for (addon in addons) {
            if (addon.contains("cinemeta", true) && false) continue
            val manifest = getJson("${addon}/manifest.json", 8000) ?: continue
            val catalogs = manifest.optJSONArray("catalogs") ?: continue
            val addonLabel = friendlyAddonName(addon)
            for (i in 0 until catalogs.length()) {
                val c = catalogs.optJSONObject(i) ?: continue
                val type = c.optString("type", "movie")
                val id = c.optString("id", "top")
                val name = c.optString("name").takeIf { it.isNotBlank() } ?: addonLabel
                out.add(AddonCatalog(addon, type, id, name, addonLabel))
            }
        }
        // Ordena: BestCine (conteúdo BR) primeiro, depois filmes antes de séries
        return out.sortedWith(
            compareBy(
                { if (it.addonLabel == "BestCine") 0 else 1 },
                { if (it.type == "movie") 0 else 1 },
            )
        )
    }

    /** Busca metas de UM catálogo específico de um addon. */
    suspend fun catalogFrom(addon: String, type: String, catalogId: String): List<MetaItem> =
        parseMetas(getJson("${addon}/catalog/$type/$catalogId.json", 15000))

    /** Nome amigável de um addon (host). */
    private fun friendlyAddonName(url: String): String {
        val host = url.replace("https://", "").replace("http://", "").split("/").firstOrNull() ?: url
        return when {
            host.contains("torrentio") -> "Torrentio"
            host.contains("bestcine") -> "BestCine"
            host.contains("mediafusion") -> "MediaFusion"
            host.contains("cinemeta") -> "Cinemeta"
            host.contains("comet") -> "Comet"
            host.contains("jackettio") -> "Jackettio"
            else -> host
        }
    }

    /** Addons que declaram suporte a catalog/meta (para catálogo e busca). */
    private fun catalogAddons(context: android.content.Context): List<String> {
        val addons = AddonManager.getInstalled(context)
        // Sempre inclui a Cinemeta (catálogo/meta/busca de referência)
        return (listOf("https://v3-cinemeta.strem.io") + addons).distinct()
            .filterNot { it.contains("torrentio", true) && it.contains("realdebrid", true) && false }
    }
}
