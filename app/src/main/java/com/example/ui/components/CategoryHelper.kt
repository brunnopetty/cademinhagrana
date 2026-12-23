package com.example.ui.components

import androidx.compose.ui.graphics.Color
import com.example.database.Category

val CATEGORY_EMOJI_OPTIONS = listOf(
    "🍔", "🛒", "🚗", "🏠", "📄", "🏥", "🛍️", "🎮",
    "🐶", "✈️", "📚", "🏋️", "☕", "📱", "💡", "🎁",
    "💼", "💻", "📈", "🏦", "🪙", "💸", "🛠️", "🎬",
    "🍕", "🚌", "💊", "👗", "🎓", "💰"
)

val CATEGORY_COLOR_OPTIONS = listOf(
    "#FF70637C", // Royal Purple
    "#FFA87C64", // Deep Orange
    "#FF668698", // Ocean Blue
    "#FF6B8974", // Emerald Green
    "#FF9A6971", // Crimson Red
    "#FFA4778A", // Berry Pink
    "#FF678B8C", // Cyan Teal
    "#FF54756B", // Deep Pine
    "#FFAD8A60", // Warm Amber
    "#FF806B5C", // Cocoa Brown
    "#FF777C9D", // Indigo
    "#FF788894"  // Blue Grey
)

private val LEGACY_ICON_EMOJI_MAP = mapOf(
    "restaurant" to "🍔",
    "directionscar" to "🚗",
    "shoppingbag" to "🛍️",
    "gamepad" to "🎮",
    "receiptlong" to "📄",
    "localhospital" to "🏥",
    "home" to "🏠",
    "pets" to "🐶",
    "attachmoney" to "💼",
    "work" to "💻",
    "trendingup" to "📈",
    "cardgiftcard" to "🎁",
    "monetizationon" to "🪙"
)

fun parseCategoryColor(colorStr: String?, fallback: Color = Color(0xFF70637C)): Color {
    if (colorStr.isNullOrBlank()) return fallback
    return try {
        val normalized = if (colorStr.startsWith("#")) colorStr else "#$colorStr"
        Color(android.graphics.Color.parseColor(normalized))
    } catch (_: Exception) {
        fallback
    }
}

fun resolveCategoryEmoji(category: Category?): String {
    if (category == null) return "💰"
    val rawIcon = category.icon.trim()
    if (rawIcon.isNotEmpty()) {
        val mappedLegacy = LEGACY_ICON_EMOJI_MAP[rawIcon.lowercase()]
        if (mappedLegacy != null) return mappedLegacy
        // If rawIcon contains non-ASCII characters (emojis) or is short symbol, return directly
        if (rawIcon.any { it.code > 127 } || rawIcon.length <= 3) {
            return rawIcon
        }
    }
    return resolveCategoryEmojiByName(category.name)
}

fun resolveCategoryEmojiByName(nameOrKey: String): String {
    val clean = nameOrKey.trim()
    if (clean.isEmpty()) return "💰"
    LEGACY_ICON_EMOJI_MAP[clean.lowercase()]?.let { return it }
    if (clean.any { it.code > 127 } && clean.length <= 4) return clean

    return when (clean.lowercase()) {
        "alimentação", "alimentacao", "comida", "restaurante", "mercado", "supermercado" -> "🍔"
        "transporte", "carro", "uber", "ônibus", "onibus", "combustível", "combustivel" -> "🚗"
        "compras", "shopping", "roupas" -> "🛍️"
        "lazer", "diversão", "diversao", "viagem", "jogos" -> "🎮"
        "contas", "boleto", "água", "agua", "luz", "internet" -> "📄"
        "saúde", "saude", "hospital", "médico", "medico", "farmácia", "farmacia" -> "🏥"
        "salário", "salario", "salary" -> "💼"
        "freelance", "trabalho" -> "💻"
        "investimento", "investimentos", "investment" -> "📈"
        "casa", "aluguel", "moradia", "rental" -> "🏠"
        "pet", "pets", "veterinário", "veterinario" -> "🐶"
        "bônus", "bonus", "presente" -> "🎁"
        "educação", "educacao", "curso", "faculdade" -> "📚"
        "academia", "esporte", "fitness" -> "🏋️"
        "outro", "outros", "other" -> "🪙"
        else -> "💰"
    }
}

data class IncomeCategoryMeta(
    val key: String,
    val displayName: String,
    val emoji: String,
    val color: Color
)

fun resolveIncomeCategoryMeta(
    storedValue: String,
    incomeCategories: List<Category>
): IncomeCategoryMeta {
    val clean = storedValue.trim()
    val canonicalPtName = when (clean.lowercase()) {
        "salary" -> "Salário"
        "freelance" -> "Freelance"
        "investment" -> "Investimento"
        "rental" -> "Aluguel"
        "bonus" -> "Bônus"
        "other" -> "Outros"
        else -> clean.ifBlank { "Outros" }
    }

    val matchedCat = incomeCategories.find {
        it.name.equals(clean, ignoreCase = true) ||
            it.name.equals(canonicalPtName, ignoreCase = true)
    }

    return if (matchedCat != null) {
        IncomeCategoryMeta(
            key = clean,
            displayName = matchedCat.name,
            emoji = resolveCategoryEmoji(matchedCat),
            color = parseCategoryColor(matchedCat.color, Color(0xFF166534))
        )
    } else {
        val fallbackColor = when (clean.lowercase()) {
            "salary" -> Color(0xFF166534)
            "freelance" -> Color(0xFF668698)
            "investment" -> Color(0xFF54756B)
            "rental" -> Color(0xFFB45309)
            "bonus" -> Color(0xFFEA580C)
            else -> Color(0xFF788894)
        }
        IncomeCategoryMeta(
            key = clean,
            displayName = canonicalPtName,
            emoji = resolveCategoryEmojiByName(canonicalPtName),
            color = fallbackColor
        )
    }
}

fun mapCategoryToIncomeStorageKey(category: Category): String {
    return when (category.name.trim().lowercase()) {
        "salário", "salario" -> "salary"
        "freelance" -> "freelance"
        "investimento", "investimentos" -> "investment"
        "aluguel" -> "rental"
        "bônus", "bonus" -> "bonus"
        "outro", "outros" -> "other"
        else -> category.name.trim()
    }
}
