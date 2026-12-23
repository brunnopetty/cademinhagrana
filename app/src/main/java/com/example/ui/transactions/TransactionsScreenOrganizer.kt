package com.example.ui.transactions

import com.example.database.Expense
import com.example.database.PaymentMethodConfig
import com.example.database.UnifiedTransactionItem
import com.example.database.effectiveCents
import com.example.database.isFixedOrRecurringCommitment
import com.example.domain.PaymentMethodMatcher
import com.example.domain.PtBrDateUtils

/**
 * Resumo consolidado para uma forma de pagamento filtrada ou resumo geral da tela.
 */
data class PaymentMethodSummary(
    val methodLabel: String,
    val totalExpenseCents: Long,
    val count: Int,
    val isFilteredByMethod: Boolean
)

/**
 * Agrupamento estruturado das movimentações para apresentação tipo fatura:
 * - Grupo A: Movimentações comuns (avulsas, parceladas e receitas) ordenadas por data decrescente.
 * - Grupo B: Despesas fixas e recorrentes (`isFixed || (isRecurring && !isInstallment)`) em seção própria no final, também por data decrescente.
 */
data class OrganizedTransactions(
    val nonFixedGroupedByDay: List<Pair<Long, List<UnifiedTransactionItem>>>,
    val fixedGroupedByDay: List<Pair<Long, List<UnifiedTransactionItem>>>,
    val sortedNonFixed: List<UnifiedTransactionItem>,
    val sortedFixed: List<UnifiedTransactionItem>,
    val totalNonFixedCount: Int,
    val totalFixedCount: Int,
    val totalCount: Int
)

object TransactionsScreenOrganizer {

    /**
     * Comparador determinístico estrito:
     * 1. Data de aquisição decrescente (mais recente primeiro, mais antiga depois).
     *    Compras parceladas usam a data original da compra (expense.originalDate),
     *    evitando que parcelas futuras fiquem perdidas no topo.
     * 2. Desempate secundário estável por ID do registro decrescente.
     * 3. Desempate terciário estável por chave canônica (stableKey).
     */
    val stableTransactionComparator = Comparator<UnifiedTransactionItem> { a, b ->
        val dateCmp = b.acquisitionDateMillis.compareTo(a.acquisitionDateMillis)
        if (dateCmp != 0) return@Comparator dateCmp

        val aId = when (a) {
            is UnifiedTransactionItem.ExpenseEntry -> a.expense.id
            is UnifiedTransactionItem.IncomeEntry -> a.income.id
        }
        val bId = when (b) {
            is UnifiedTransactionItem.ExpenseEntry -> b.expense.id
            is UnifiedTransactionItem.IncomeEntry -> b.income.id
        }
        val idCmp = bId.compareTo(aId)
        if (idCmp != 0) return@Comparator idCmp

        b.stableKey.compareTo(a.stableKey)
    }

    /**
     * Organiza a lista unificada de transações aplicando rigorosamente as regras dos Lotes 0.4.1, 0.4.2 e 0.4.8:
     * - Identifica compromissos fixos/recorrentes pela regra centralizada `expense.isFixedOrRecurringCommitment`
     *   (`isFixed || (isRecurring && !isInstallment)`).
     * - Separa em Grupo A (comuns) e Grupo B (fixas e recorrentes) sem duplicar nenhum registro.
     * - Ordena internamente ambos os grupos por data de aquisição decrescente (`acquisitionDateMillis`).
     * - Agrupa por dia da compra/aquisição mantendo a cronologia decrescente.
     */
    fun organize(items: List<UnifiedTransactionItem>): OrganizedTransactions {
        val fixedList = mutableListOf<UnifiedTransactionItem>()
        val nonFixedList = mutableListOf<UnifiedTransactionItem>()

        for (item in items) {
            if (item is UnifiedTransactionItem.ExpenseEntry && item.expense.isFixedOrRecurringCommitment) {
                fixedList.add(item)
            } else {
                nonFixedList.add(item)
            }
        }

        val sortedNonFixed = nonFixedList.sortedWith(stableTransactionComparator)
        val sortedFixed = fixedList.sortedWith(stableTransactionComparator)

        val nonFixedGrouped = sortedNonFixed
            .groupBy { PtBrDateUtils.startOfDayMillis(it.acquisitionDateMillis) }
            .entries
            .sortedByDescending { it.key }
            .map { it.key to it.value }

        val fixedGrouped = sortedFixed
            .groupBy { PtBrDateUtils.startOfDayMillis(it.acquisitionDateMillis) }
            .entries
            .sortedByDescending { it.key }
            .map { it.key to it.value }

        return OrganizedTransactions(
            nonFixedGroupedByDay = nonFixedGrouped,
            fixedGroupedByDay = fixedGrouped,
            sortedNonFixed = sortedNonFixed,
            sortedFixed = sortedFixed,
            totalNonFixedCount = sortedNonFixed.size,
            totalFixedCount = sortedFixed.size,
            totalCount = items.size
        )
    }

    /**
     * Calcula o resumo monetário para a forma de pagamento selecionada respeitando:
     * - Exclusividade de despesas (receitas nunca entram no total de despesas).
     * - Autoridade monetária estrita em centavos inteiros (`amountCents` / `effectiveCents` em Long).
     * - Eliminação defensiva de contêineres agregados de parcelamento (evita duplicar mestre + parcelas).
     * - Atualização imediata para o total geral quando nenhuma forma de pagamento estiver filtrada.
     */
    fun calculatePaymentMethodSummary(
        expenses: List<Expense>,
        selectedMethods: Set<String>,
        configs: List<PaymentMethodConfig>
    ): PaymentMethodSummary {
        val nonDuplicateExpenses = filterOutDuplicateInstallmentMasters(expenses)

        return if (selectedMethods.isNotEmpty()) {
            val matched = nonDuplicateExpenses.filter { exp ->
                selectedMethods.any { filterCode ->
                    PaymentMethodMatcher.matches(exp.paymentMethod, filterCode)
                }
            }
            val totalCents = matched.sumOf { it.effectiveCents }
            val label = if (selectedMethods.size == 1) {
                PaymentMethodMatcher.resolveLabel(selectedMethods.first(), configs)
            } else {
                selectedMethods.joinToString(", ") { PaymentMethodMatcher.resolveLabel(it, configs) }
            }

            PaymentMethodSummary(
                methodLabel = label,
                totalExpenseCents = totalCents,
                count = matched.size,
                isFilteredByMethod = true
            )
        } else {
            val totalCents = nonDuplicateExpenses.sumOf { it.effectiveCents }
            PaymentMethodSummary(
                methodLabel = "Todas",
                totalExpenseCents = totalCents,
                count = nonDuplicateExpenses.size,
                isFilteredByMethod = false
            )
        }
    }

    /**
     * Previne dupla contagem em estruturas de parcelamento: se existirem despesas filhas
     * com `masterExpenseId == parent.id` e o registro pai for um contêiner agregado sem
     * parcela atual definida (`currentInstallment == null` e `isInstallment == false`),
     * desconsidera o contêiner mestre e soma apenas as parcelas reais de competência.
     */
    fun filterOutDuplicateInstallmentMasters(expenses: List<Expense>): List<Expense> {
        val masterIdsWithInstallments = expenses
            .filter { it.isInstallment && it.currentInstallment != null && it.masterExpenseId != null }
            .mapNotNull { it.masterExpenseId }
            .toSet()

        if (masterIdsWithInstallments.isEmpty()) return expenses

        return expenses.filterNot { exp ->
            exp.id in masterIdsWithInstallments && !exp.isInstallment && exp.currentInstallment == null
        }
    }
}
