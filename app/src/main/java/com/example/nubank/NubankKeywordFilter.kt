package com.example.nubank

import android.content.Context
import java.text.Normalizer

/**
 * Regras escolhidas em Ajustes para decidir quais avisos do Nubank entram na fila de revisão.
 *
 * - [captureWords]: basta uma delas aparecer. Vazia = não exige nenhuma palavra.
 * - [ignoreWords]: se qualquer uma aparecer, o aviso fica de fora, mesmo que tenha palavra de captura.
 */
data class NubankKeywordRules(
    val enabled: Boolean = true,
    val captureWords: List<String> = DEFAULT_CAPTURE_WORDS,
    val ignoreWords: List<String> = emptyList()
) {
    companion object {
        val DEFAULT_CAPTURE_WORDS = listOf("compra")
    }
}

object NubankKeywordFilter {

    sealed interface Decision {
        val captures: Boolean

        data class Captured(val word: String?) : Decision { override val captures = true }
        data class Ignored(val word: String) : Decision { override val captures = false }
        data object NoMatch : Decision { override val captures = false }
    }

    const val MAX_WORDS = 20
    const val MAX_WORD_LENGTH = 40

    private const val KEY_ENABLED = "nubank_keyword_filter_enabled"
    private const val KEY_CAPTURE = "nubank_keyword_filter_capture"
    private const val KEY_IGNORE = "nubank_keyword_filter_ignore"

    private val MARKS = Regex("\\p{Mn}+")
    private val SPACES = Regex("\\s+")

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(NubankNotificationListenerService.PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): NubankKeywordRules {
        val p = prefs(context)
        fun words(key: String, default: List<String>) =
            p.getString(key, null)?.split('\n')?.filter { it.isNotBlank() } ?: default
        return NubankKeywordRules(
            enabled = p.getBoolean(KEY_ENABLED, true),
            captureWords = words(KEY_CAPTURE, NubankKeywordRules.DEFAULT_CAPTURE_WORDS),
            ignoreWords = words(KEY_IGNORE, emptyList())
        )
    }

    fun save(context: Context, rules: NubankKeywordRules) {
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, rules.enabled)
            .putString(KEY_CAPTURE, rules.captureWords.joinToString("\n"))
            .putString(KEY_IGNORE, rules.ignoreWords.joinToString("\n"))
            .apply()
    }

    /** Acrescenta a palavra digitada, sem repetir e sem diferenciar acento ou maiúscula. */
    fun addWord(words: List<String>, raw: String): List<String> {
        val word = raw.trim().replace(SPACES, " ").take(MAX_WORD_LENGTH).lowercase()
        val key = normalize(word)
        if (key.length < 2 || words.size >= MAX_WORDS || words.any { normalize(it) == key }) return words
        return words + word
    }

    fun decide(rules: NubankKeywordRules, vararg parts: String?): Decision {
        if (!rules.enabled) return Decision.Captured(null)
        val content = normalize(parts.filterNotNull().joinToString(" "))
        rules.ignoreWords.firstOrNull { content.hasWord(it) }?.let { return Decision.Ignored(it) }
        if (rules.captureWords.isEmpty()) return Decision.Captured(null)
        return rules.captureWords.firstOrNull { content.hasWord(it) }
            ?.let { Decision.Captured(it) } ?: Decision.NoMatch
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "")
            .lowercase().replace(SPACES, " ").trim()

    /** Casa a palavra inteira, no singular ou no plural: "compra" vale para "compras", mas não para "comprar". */
    private fun String.hasWord(raw: String): Boolean {
        val word = normalize(raw)
        if (word.isEmpty()) return false
        var at = indexOf(word)
        while (at >= 0) {
            var end = at + word.length
            if (getOrNull(end) == 's') end++
            val startsClean = at == 0 || !this[at - 1].isLetterOrDigit()
            val endsClean = end >= length || !this[end].isLetterOrDigit()
            if (startsClean && endsClean) return true
            at = indexOf(word, at + 1)
        }
        return false
    }
}
