package com.dualaudio.player

import android.content.Context
import org.json.JSONArray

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
}
