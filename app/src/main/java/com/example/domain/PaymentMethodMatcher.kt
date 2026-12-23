package com.example.domain

import com.example.database.PaymentMethodConfig
import java.util.Locale

/**
 * Utilitário determinístico para correspondência e rotulagem de formas de pagamento.
 * Suporta códigos canônicos ("credit_card", "pix_debit", "poli", "mainha", "cash", "boleto"),
 * variações em português ("Crédito", "Pix", "Débito", "Dinheiro") e configurações customizadas
 * cadastradas pelo usuário.
 */
object PaymentMethodMatcher {

    /**
     * Verifica se a forma de pagamento registrada na despesa [expenseMethod] corresponde
     * ao critério de filtro selecionado [filterCode].
     */
    fun matches(expenseMethod: String, filterCode: String): Boolean {
        if (expenseMethod.equals(filterCode, ignoreCase = true)) return true

        val exp = normalize(expenseMethod)
        val filter = normalize(filterCode)
        if (exp == filter) return true

        // Variações de Cartão de Crédito
        val isExpCredit = exp == "credit_card" || exp == "credito" || exp == "credit"
        val isFilterCredit = filter == "credit_card" || filter == "credito" || filter == "credit"
        if (isExpCredit && isFilterCredit) return true

        // Variações de PIX
        val isExpPix = exp == "pix" || exp == "pix_debit"
        val isFilterPix = filter == "pix"
        if (isExpPix && isFilterPix) return true

        // Variações de Débito
        val isExpDebit = exp == "debit" || exp == "debito" || exp == "pix_debit"
        val isFilterDebit = filter == "debit" || filter == "debito"
        if (isExpDebit && isFilterDebit) return true

        // Filtro "pix_debit" engloba lançamentos marcados como pix, débito ou pix_debit
        if (filter == "pix_debit" && (exp == "pix" || exp == "debit" || exp == "debito" || exp == "pix_debit")) {
            return true
        }

        // Parceiros de rateio e outras formas cadastradas (Poli, Mainha, Dinheiro, Boleto)
        return exp == filter
    }

    /**
     * Resolve o rótulo amigável a ser exibido na interface para uma forma de pagamento.
     * Prioriza a tabela oficial [PaymentMethodConfig] persistida no banco; caso não encontre,
     * utiliza mapeamentos canônicos estáveis.
     */
    fun resolveLabel(code: String, configs: List<PaymentMethodConfig>): String {
        // Busca direta por código
        configs.find { it.code.equals(code, ignoreCase = true) }?.label?.let { return it }

        // Busca por rótulo correspondente
        configs.find { it.label.equals(code, ignoreCase = true) }?.label?.let { return it }

        // Mapeamentos conhecidos
        return when (normalize(code)) {
            "credit_card", "credito" -> "Crédito"
            "pix" -> "Pix"
            "debit", "debito" -> "Débito"
            "pix_debit" -> "PIX / Débito"
            "cash", "dinheiro" -> "Dinheiro"
            "boleto" -> "Boleto"
            "poli" -> "Poli"
            "mainha" -> "Mainha"
            else -> code.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        }
    }

    fun normalize(value: String): String {
        return value.trim().lowercase(Locale.ROOT)
            .replace("é", "e")
            .replace("ê", "e")
            .replace("í", "i")
            .replace("á", "a")
            .replace("ã", "a")
            .replace("â", "a")
            .replace("ó", "o")
            .replace("ô", "o")
            .replace("ú", "u")
            .replace("ç", "c")
            .let { normalized ->
                when (normalized) {
                    "pix / debito", "pix/debito" -> "pix_debit"
                    "cartao de credito" -> "credit_card"
                    else -> normalized
                }
            }
    }
}
