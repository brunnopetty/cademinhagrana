package com.example.domain

import com.example.database.Category
import com.example.database.Expense

/**
 * Deterministic PT-BR expense category suggester shared between the main TransactionFormSheet
 * and the Android Home Screen QuickAddActivity widget.
 * Prioritizes the user's own historical categorization before falling back to merchant keywords.
 */
object CategorySuggester {

    fun suggestExpenseCategory(
        description: String,
        categories: List<Category>,
        historicalExpenses: List<Expense> = emptyList()
    ): Category? {
        val clean = description.trim().lowercase(PtBrLocale)
        if (clean.length < 3) return null

        val expCategories = categories.filter { it.type.equals("expense", ignoreCase = true) }
        if (expCategories.isEmpty()) return null

        if (historicalExpenses.isNotEmpty()) {
            val historicalMatch = historicalExpenses.firstOrNull { exp ->
                val histClean = exp.description.trim().lowercase(PtBrLocale)
                histClean == clean || (clean.length >= 4 && histClean.startsWith(clean))
            }
            if (historicalMatch != null) {
                expCategories.find { it.id == historicalMatch.categoryId }?.let { return it }
            }
        }

        val targetName = when {
            FOOD_KEYWORDS.any { clean.contains(it) } -> "Alimentação"
            TRANSPORT_KEYWORDS.any { clean.contains(it) } -> "Transporte"
            HEALTH_KEYWORDS.any { clean.contains(it) } -> "Saúde"
            BILLS_KEYWORDS.any { clean.contains(it) } -> "Contas"
            HOME_KEYWORDS.any { clean.contains(it) } -> "Casa"
            LEISURE_KEYWORDS.any { clean.contains(it) } -> "Lazer"
            PET_KEYWORDS.any { clean.contains(it) } -> "Pet"
            EDUCATION_KEYWORDS.any { clean.contains(it) } -> "Educação"
            SHOPPING_KEYWORDS.any { clean.contains(it) } -> "Compras"
            else -> null
        } ?: return null

        return expCategories.find { it.name.equals(targetName, ignoreCase = true) }
    }

    private val FOOD_KEYWORDS = listOf(
        "ifood", "restaurante", "mercado", "supermercado", "padaria",
        "lanche", "café", "cafe", "pizza", "açougue", "acougue", "hortifruti"
    )
    private val TRANSPORT_KEYWORDS = listOf(
        "uber", "99", "gasolina", "combustível", "combustivel",
        "estacionamento", "pedágio", "pedagio", "ônibus", "onibus", "metrô", "metro"
    )
    private val HEALTH_KEYWORDS = listOf(
        "farmácia", "farmacia", "médico", "medico", "exame",
        "dentista", "hospital", "remédio", "remedio", "consulta"
    )
    private val BILLS_KEYWORDS = listOf(
        "energia", "luz", "água", "agua", "internet", "vivo",
        "claro", "tim", "condomínio", "condominio", "iptu", "boleto"
    )
    private val HOME_KEYWORDS = listOf(
        "aluguel", "reforma", "móveis", "moveis", "limpeza", "manutenção", "manutencao"
    )
    private val LEISURE_KEYWORDS = listOf(
        "cinema", "netflix", "spotify", "show", "viagem", "hotel", "jogo", "bar"
    )
    private val PET_KEYWORDS = listOf(
        "ração", "racao", "pet", "veterinário", "veterinario", "banho e tosa"
    )
    private val EDUCATION_KEYWORDS = listOf(
        "faculdade", "curso", "livro", "escola", "mensalidade"
    )
    private val SHOPPING_KEYWORDS = listOf(
        "amazon", "mercado livre", "shopee", "roupa", "shopping", "presente"
    )
}
