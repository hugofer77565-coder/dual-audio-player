package com.dualaudio.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gerencia o histórico de "Continuar assistindo" (persistido em SharedPreferences).
 *
 * Guarda os últimos itens tocados (id, título, tipo, pôster, ano) + a posição
 * de reprodução (para retomar de onde parou). Leve o suficiente para a Mi Stick.
 */
object HistoryManager {

    private const val PREFS = "dual_audio_history"
    private const val KEY = "recent"
    private const val MAX_ITEMS = 12

    /** Um item do histórico. */
    data class HistoryItem(
        val id: String,          // ex: "tt1375666" ou "ttXXXX:1:3"
        val type: String,        // movie | series
        val name: String,
        val poster: String?,
        val year: String?,
        val lastPositionSec: Double = 0.0,
        val durationSec: Double? = null,
        val updatedAt: Long = System.currentTimeMillis(),
    )

    @Synchronized
    fun getRecent(context: Context): List<HistoryItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<HistoryItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    HistoryItem(
                        id = o.optString("id"),
                        type = o.optString("type", "movie"),
                        name = o.optString("name"),
                        poster = o.optString("poster").takeIf { it.isNotBlank() },
                        year = o.optString("year").takeIf { it.isNotBlank() },
                        lastPositionSec = o.optDouble("pos", 0.0),
                        durationSec = if (o.has("dur")) o.optDouble("dur", 0.0).takeIf { it > 0 } else null,
                        updatedAt = o.optLong("at", 0L),
                    )
                )
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Registra que o usuário começou/continuou um item. */
    @Synchronized
    fun touch(context: Context, item: HistoryItem) {
        val current = getRecent(context).toMutableList()
        current.removeAll { it.id == item.id }
        current.add(0, item)
        // Limita o tamanho (TV com pouca memória)
        val capped = current.take(MAX_ITEMS)
        val arr = JSONArray()
        for (h in capped) {
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("type", h.type)
                    .put("name", h.name)
                    .put("poster", h.poster ?: "")
                    .put("year", h.year ?: "")
                    .put("pos", h.lastPositionSec)
                    .put("dur", h.durationSec ?: 0.0)
                    .put("at", h.updatedAt)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** Atualiza a posição de um item em reprodução (para retomar). */
    @Synchronized
    fun updatePosition(context: Context, id: String, posSec: Double, durationSec: Double?) {
        val current = getRecent(context)
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return
        val item = current[idx]
        val updated = item.copy(lastPositionSec = posSec, durationSec = durationSec, updatedAt = System.currentTimeMillis())
        val list = current.toMutableList().apply { this[idx] = updated }
        val arr = JSONArray()
        for (h in list) {
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("type", h.type)
                    .put("name", h.name)
                    .put("poster", h.poster ?: "")
                    .put("year", h.year ?: "")
                    .put("pos", h.lastPositionSec)
                    .put("dur", h.durationSec ?: 0.0)
                    .put("at", h.updatedAt)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** Busca a posição salva de um item (0 se não houver). */
    fun savedPosition(context: Context, id: String): Double =
        getRecent(context).firstOrNull { it.id == id }?.lastPositionSec ?: 0.0

    /** Remove um item do histórico. */
    @Synchronized
    fun remove(context: Context, id: String) {
        val current = getRecent(context).filterNot { it.id == id }
        val arr = JSONArray()
        for (h in current) {
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("type", h.type)
                    .put("name", h.name)
                    .put("poster", h.poster ?: "")
                    .put("year", h.year ?: "")
                    .put("pos", h.lastPositionSec)
                    .put("dur", h.durationSec ?: 0.0)
                    .put("at", h.updatedAt)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }
}
