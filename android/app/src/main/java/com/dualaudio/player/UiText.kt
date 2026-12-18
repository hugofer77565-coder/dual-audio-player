package com.dualaudio.player

/**
 * Normalização de textos vindos de addons externos.
 *
 * Os manifests/catálogos do Stremio costumam trazer emoji nos nomes
 * ("🎬 Filmes Populares", "🔥 Lançamentos"). A UI do app é neutra e sem
 * emoji, então limpamos apenas rótulos de dados externos — nunca os textos
 * escritos por nós (as dicas de controle, por exemplo, usam setas de propósito).
 */
object UiText {

    // Símbolos (So) + seletores de variação/ZWJ usados na composição de emoji.
    private val EMOJI = Regex("[\\p{So}\\uFE0F\\u200D\\u20E3]+")
    private val SPACES = Regex("[ \\t]{2,}")
    private val EDGE_SEPARATORS = Regex("^[\\s—–·|\\-]+|[\\s—–·|\\-]+$")

    fun clean(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return EMOJI.replace(raw, "")
            .replace(SPACES, " ")
            .replace(EDGE_SEPARATORS, "")
            .trim()
    }
}
