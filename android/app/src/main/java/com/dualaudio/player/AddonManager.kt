package com.dualaudio.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gerencia os addons do Stremio instalados no app.
 *
 * Cada addon é uma URL de manifest (ex: "https://torrentio.strem.fun").
 * A persistência é em SharedPreferences (sem servidor — estilo Stremio).
 */
object AddonManager {

    private const val PREFS = "dual_audio_addons"
    private const val KEY = "addons"

    /** Addons padrão (Torrentio p/ streams + Cinemeta p/ catálogo/meta/busca). */
    val DEFAULT_ADDONS = listOf(
        "https://torrentio.strem.fun",
        "https://v3-cinemeta.strem.io",
        "https://mediafusion.elfhosted.com",
        "https://bestcine.dpdns.org/bc_d985bcfbb16569a02f79c876",
    )

    /** URLs de manifest de addons conhecidos (para a tela "instalar"). */
    val KNOWN_ADDONS = listOf(
        "https://torrentio.strem.fun",
        "https://torrentio.strem.fun/realdebrid",
        "https://v3-cinemeta.strem.io",
        "https://mediafusion.elfhosted.com",
        "https://bestcine.dpdns.org/bc_d985bcfbb16569a02f79c876",
        "https://comet.elfhosted.com",
        "https://jackettio.elfhosted.com",
        "https://opensubtitles-v3.strem.io",
    )

    @Synchronized
    fun getInstalled(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return DEFAULT_ADDONS
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            DEFAULT_ADDONS
        }
    }

    @Synchronized
    fun add(context: Context, url: String): List<String> {
        val current = getInstalled(context).toMutableList()
        val clean = url.trim().trimEnd('/')
        if (clean.isNotEmpty() && clean !in current) current.add(clean)
        save(context, current)
        return current
    }

    @Synchronized
    fun remove(context: Context, url: String): List<String> {
        val current = getInstalled(context).toMutableList()
        current.remove(url.trim().trimEnd('/'))
        save(context, current)
        return current
    }

    private fun save(context: Context, addons: List<String>) {
        val arr = JSONArray(addons)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** Nome amigável de um addon (telas do app e página do celular). */
    fun friendlyName(url: String): String {
        val host = url.replace("https://", "").replace("http://", "").split("/").firstOrNull() ?: url
        return when {
            host.contains("torrentio") -> "Torrentio"
            host.contains("bestcine") -> "BestCine"
            host.contains("fenixflix") -> "FenixFlix"
            host.contains("mediafusion") -> "MediaFusion"
            host.contains("comet") -> "Comet"
            host.contains("jackettio") -> "Jackettio"
            host.contains("cinemeta") -> "Cinemeta (catálogo)"
            host.contains("opensubtitles") -> "Subtitles"
            else -> host
        }
    }

    /**
     * Normaliza o que o usuário digitou/colou num URL BASE de manifest.
     * Aceita:
     *   - "https://addon.exemplo.com/manifest.json"
     *   - "stremio://addon.exemplo.com/manifest.json" (link de instalação do Stremio)
     *   - "addon.exemplo.com" (assume https://)
     */
    fun normalize(input: String): String {
        var s = input.trim().trim('"', '\'', ' ')
        if (s.isEmpty()) return ""
        for (scheme in listOf("web+stremio://", "stremio://", "stremio:")) {
            if (s.startsWith(scheme, ignoreCase = true)) {
                s = "https://" + s.substring(scheme.length)
                break
            }
        }
        if (!s.startsWith("http://", ignoreCase = true) &&
            !s.startsWith("https://", ignoreCase = true)
        ) {
            s = "https://$s"
        }
        s = s.trimEnd('/')
        if (s.endsWith("/manifest.json", ignoreCase = true)) {
            s = s.dropLast("/manifest.json".length)
        }
        return s.trimEnd('/')
    }

    /** Dados do manifest.json de um addon. */
    data class ManifestInfo(val name: String, val description: String)

    /**
     * Valida uma URL base baixando o /manifest.json.
     * É rede: chamar em thread de IO (o PhoneServer já roda fora da main).
     * @return manifest válido ou null (URL inválida/offline).
     */
    fun fetchManifest(baseUrl: String, timeoutMs: Int = 8_000): ManifestInfo? = try {
        val conn = (URL("$baseUrl/manifest.json").openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DualAudioPlayer/0.3")
            setRequestProperty("Accept", "application/json, */*")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                null
            } else {
                val j = JSONObject(conn.inputStream.bufferedReader().readText())
                val name = j.optString("name").ifBlank { j.optString("id") }
                if (name.isBlank()) null
                else ManifestInfo(name, j.optString("description").orEmpty())
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        null
    }
}
