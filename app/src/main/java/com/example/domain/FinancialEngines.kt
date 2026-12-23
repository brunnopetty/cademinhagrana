package com.example.domain

import com.example.database.RecurrenceScheduleCalculator
import com.example.database.RecurringRuleKind
import com.example.database.RecurringRuleOverview
import com.example.database.Budget
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.Expense
import com.example.database.ExpenseReminder
import com.example.database.Income
import com.example.database.canonicalReminderKey
import com.example.database.effectiveCents
import java.util.Calendar
import kotlin.math.roundToInt

enum class InsightSeverity {
    POSITIVE,
    INFO,
    WARNING,
    CRITICAL
}

data class FinancialInsight(
    val id: String,
    val title: String,
    val description: String,
    val severity: InsightSeverity,
    val metricBadge: String? = null
)

data class CategoryBreakdownItem(
    val categoryId: Long,
    val name: String,
    val emoji: String,
    val colorHex: String,
    val amountCents: Long,
    val shareFraction: Float,
    val transactionCount: Int,
    val previousMonthCents: Long,
    val budgetLimitCents: Long?,
    val alertThresholdPercent: Int = 80
) {
    val budgetRatio: Float?
        get() = budgetLimitCents?.takeIf { it > 0L }?.let { amountCents.toFloat() / it.toFloat() }
}

data class MonthlyTrendPoint(
    val yearMonth: String,
    val shortLabel: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val netCents: Long
)

data class FutureMonthProjection(
    val yearMonth: String,
    val monthLabel: String,
    val contractedInstallmentsCents: Long,
    val recurringExpensesCents: Long,
    val scheduledOneOffCents: Long,
    val projectedIncomeCents: Long
) {
    val totalProjectedExpensesCents: Long
        get() = contractedInstallmentsCents + recurringExpensesCents + scheduledOneOffCents

    val projectedFreeBalanceCents: Long
        get() = projectedIncomeCents - totalProjectedExpensesCents
}

data class UpcomingCommitmentItem(
    val idKey: String,
    val title: String,
    val subtitle: String,
    val dueDateMillis: Long,
    val amountCents: Long,
    val isInvoice: Boolean = false,
    val installmentBadge: String? = null
)

data class CreditCardUsageItem(
    val cardId: Long,
    val cardName: String,
    val colorHex: String,
    val closingDay: Int?,
    val dueDay: Int?,
    val currentInvoiceCents: Long,
    val futureInstallmentsCents: Long,
    val creditLimitCents: Long?
) {
    val committedLimitCents: Long
        get() = currentInvoiceCents + futureInstallmentsCents

    val availableLimitCents: Long?
        get() = creditLimitCents?.takeIf { it > 0L }?.let { it - committedLimitCents }

    val usageFraction: Float?
        get() = creditLimitCents?.takeIf { it > 0L }?.let {
            (committedLimitCents.toFloat() / it.toFloat()).coerceAtLeast(0f)
        }
}

data class MonthExecutiveSummary(
    val yearMonth: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val netBalanceCents: Long,
    val pixDebitExpenseCents: Long,
    val creditExpenseCents: Long,
    val previousMonthExpenseCents: Long,
    val globalBudgetLimitCents: Long?,
    val globalBudgetThresholdPercent: Int,
    val nextMonthCommittedCents: Long,
    val nextMonthInstallmentsCents: Long,
    val nextMonthRecurringCents: Long,
    val otherPaymentsByMethodCents: Map<String, Long> = emptyMap()
) {
    val expenseDeltaPercentVsPrevious: Float?
        get() = if (previousMonthExpenseCents > 0L) {
            ((expenseCents - previousMonthExpenseCents).toFloat() / previousMonthExpenseCents.toFloat()) * 100f
        } else null

    val budgetUsageFraction: Float?
        get() = globalBudgetLimitCents?.takeIf { it > 0L }?.let { expenseCents.toFloat() / it.toFloat() }
}

/**
 * Pure, deterministic offline financial intelligence engine.
 * Separates competence result, cash/PIX outflows, card invoices, contracted installments,
 * and recurring commitments with zero mock or fabricated numbers.
 */
data class RecurrenceForecastRules(
    val inactiveExpenses: Set<String> = emptySet(),
    val inactiveIncomes: Set<String> = emptySet(),
    val rules: List<RecurringRuleOverview> = emptyList()
)

private data class ForecastOccurrence(
    val id: Long, val parentId: Long?, val uuid: String, val date: Long,
    val month: String, val frequency: String, val cents: Long
)

object FinancialAnalyticsEngine {

    fun buildExecutiveSummary(
        selectedMonth: String,
        allExpenses: List<Expense>,
        allIncomes: List<Income>,
        budgets: List<Budget>,
        rules: RecurrenceForecastRules = RecurrenceForecastRules()
    ): MonthExecutiveSummary {
        val monthExpenses = allExpenses.filter { it.month == selectedMonth }
        val monthIncomes = allIncomes.filter { it.month == selectedMonth }

        val incomeCents = monthIncomes.sumOf { it.effectiveCents }
        val expenseCents = monthExpenses.sumOf { it.effectiveCents }
        val netCents = incomeCents - expenseCents

        val paymentTotals = monthExpenses.groupBy { expense ->
            when {
                PaymentMethodMatcher.matches(expense.paymentMethod, "pix_debit") -> "pix_debit"
                PaymentMethodMatcher.matches(expense.paymentMethod, "credit_card") -> "credit_card"
                else -> PaymentMethodMatcher.normalize(expense.paymentMethod)
            }
        }.mapValues { (_, entries) -> entries.sumOf { it.effectiveCents } }

        val prevMonth = PtBrDateUtils.shiftYearMonth(selectedMonth, -1)
        val prevExpenseCents = allExpenses
            .filter { it.month == prevMonth }
            .sumOf { it.effectiveCents }

        val globalBudget = budgets.find { it.categoryId == null && it.yearMonth == selectedMonth }
            ?: budgets.find { it.categoryId == null && it.yearMonth == "ALL" }

        val nextMonth = PtBrDateUtils.shiftYearMonth(selectedMonth, 1)
        val nextProjection = projectSingleFutureMonth(
            targetMonth = nextMonth,
            allExpenses = allExpenses,
            allIncomes = allIncomes,
            rules = rules
        )

        return MonthExecutiveSummary(
            yearMonth = selectedMonth,
            incomeCents = incomeCents,
            expenseCents = expenseCents,
            netBalanceCents = netCents,
            pixDebitExpenseCents = paymentTotals["pix_debit"] ?: 0L,
            creditExpenseCents = paymentTotals["credit_card"] ?: 0L,
            otherPaymentsByMethodCents = paymentTotals - setOf("pix_debit", "credit_card"),
            previousMonthExpenseCents = prevExpenseCents,
            globalBudgetLimitCents = globalBudget?.limitCents,
            globalBudgetThresholdPercent = globalBudget?.alertThresholdPercent ?: 80,
            nextMonthCommittedCents = nextProjection.totalProjectedExpensesCents,
            nextMonthInstallmentsCents = nextProjection.contractedInstallmentsCents,
            nextMonthRecurringCents = nextProjection.recurringExpensesCents
        )
    }

    fun buildCategoryBreakdown(
        selectedMonth: String,
        allExpenses: List<Expense>,
        categories: List<Category>,
        budgets: List<Budget>,
        resolveEmoji: (Category?) -> String
    ): List<CategoryBreakdownItem> {
        val monthExpenses = allExpenses.filter { it.month == selectedMonth }
        val prevMonth = PtBrDateUtils.shiftYearMonth(selectedMonth, -1)
        val prevExpenses = allExpenses.filter { it.month == prevMonth }

        val totalMonthCents = monthExpenses.sumOf { it.effectiveCents }
        val categoriesById = categories.associateBy { it.id }

        val groupedMonth = monthExpenses.groupBy { it.categoryId }
        val groupedPrev = prevExpenses.groupBy { it.categoryId }

        // Include categories that either have spending this month OR have an active category budget
        val budgetedCategoryIds = budgets
            .filter { it.categoryId != null && (it.yearMonth == selectedMonth || it.yearMonth == "ALL") }
            .mapNotNull { it.categoryId }

        val relevantCategoryIds = (groupedMonth.keys + budgetedCategoryIds).distinct()

        return relevantCategoryIds.map { catId ->
            val cat = categoriesById[catId]
            val items = groupedMonth[catId].orEmpty()
            val catCents = items.sumOf { it.effectiveCents }
            val prevCatCents = groupedPrev[catId].orEmpty().sumOf { it.effectiveCents }
            val catBudget = budgets.find { it.categoryId == catId && it.yearMonth == selectedMonth }
                ?: budgets.find { it.categoryId == catId && it.yearMonth == "ALL" }

            CategoryBreakdownItem(
                categoryId = catId,
                name = cat?.name ?: "Outros",
                emoji = resolveEmoji(cat),
                colorHex = cat?.color ?: "#7654D6",
                amountCents = catCents,
                shareFraction = if (totalMonthCents > 0L) catCents.toFloat() / totalMonthCents.toFloat() else 0f,
                transactionCount = items.size,
                previousMonthCents = prevCatCents,
                budgetLimitCents = catBudget?.limitCents,
                alertThresholdPercent = catBudget?.alertThresholdPercent ?: 80
            )
        }.sortedWith(
            compareByDescending<CategoryBreakdownItem> { it.amountCents }
                .thenByDescending { it.budgetLimitCents ?: 0L }
        )
    }

    fun buildMonthlyEvolution(
        anchorMonth: String,
        monthsCount: Int,
        allExpenses: List<Expense>,
        allIncomes: List<Income>
    ): List<MonthlyTrendPoint> {
        val safeCount = monthsCount.coerceIn(3, 12)
        val expensesByMonth = allExpenses.groupBy { it.month }
        val incomesByMonth = allIncomes.groupBy { it.month }

        return ((safeCount - 1) downTo 0).map { offset ->
            val ym = PtBrDateUtils.shiftYearMonth(anchorMonth, -offset)
            val inc = incomesByMonth[ym].orEmpty().sumOf { it.effectiveCents }
            val exp = expensesByMonth[ym].orEmpty().sumOf { it.effectiveCents }
            MonthlyTrendPoint(
                yearMonth = ym,
                shortLabel = PtBrDateUtils.formatMonthYearShort(ym),
                incomeCents = inc,
                expenseCents = exp,
                netCents = inc - exp
            )
        }
    }

    fun buildFutureProjections(
        fromMonth: String,
        horizonMonths: Int = 6,
        allExpenses: List<Expense>,
        allIncomes: List<Income>,
        inactiveRecurringMasterExpenseUuids: Set<String> = emptySet(),
        inactiveRecurringMasterIncomeUuids: Set<String> = emptySet(),
        rules: RecurrenceForecastRules = RecurrenceForecastRules(
            inactiveRecurringMasterExpenseUuids, inactiveRecurringMasterIncomeUuids
        )
    ): List<FutureMonthProjection> = (1..horizonMonths.coerceIn(1, 12)).map { step ->
        projectSingleFutureMonth(PtBrDateUtils.shiftYearMonth(fromMonth, step), allExpenses, allIncomes, rules)
    }

    private fun projectSingleFutureMonth(
        targetMonth: String,
        allExpenses: List<Expense>,
        allIncomes: List<Income>,
        rules: RecurrenceForecastRules
    ): FutureMonthProjection {
        val expenses = allExpenses.filter { it.month == targetMonth }
        val incomes = allIncomes.filter { it.month == targetMonth }
        val expenseSeries = allExpenses.filter { it.isRecurring }.map {
            ForecastOccurrence(it.id, it.originalRecurringExpenseId, it.syncUuid, it.date, it.month, it.recurrenceFrequency, it.effectiveCents)
        }
        val incomeSeries = allIncomes.filter { it.isRecurring }.map {
            ForecastOccurrence(it.id, it.originalRecurringIncomeId, it.syncUuid, it.date, it.month, it.frequency, it.effectiveCents)
        }
        return FutureMonthProjection(
            yearMonth = targetMonth,
            monthLabel = PtBrDateUtils.formatMonthYearLong(targetMonth),
            contractedInstallmentsCents = expenses.filter { it.isInstallment }.sumOf { it.effectiveCents },
            recurringExpensesCents = expenses.filter { it.isRecurring }.sumOf { it.effectiveCents } +
                unpostedRecurringCents(targetMonth, expenseSeries, rules.inactiveExpenses, rules.rules.filter { it.kind == RecurringRuleKind.EXPENSE }),
            scheduledOneOffCents = expenses.filter { !it.isInstallment && !it.isRecurring }.sumOf { it.effectiveCents },
            projectedIncomeCents = incomes.sumOf { it.effectiveCents } +
                unpostedRecurringCents(targetMonth, incomeSeries, rules.inactiveIncomes, rules.rules.filter { it.kind == RecurringRuleKind.INCOME })
        )
    }

    private fun unpostedRecurringCents(
        month: String, rows: List<ForecastOccurrence>, inactive: Set<String>, rules: List<RecurringRuleOverview>
    ): Long {
        val rulesByMaster = rules.associateBy { it.masterSyncUuid }
        val seriesById = rows.groupBy { it.parentId ?: it.id }
        return rows.filter { it.parentId == null && it.month < month && it.uuid !in inactive }.sumOf { master ->
            val series = seriesById.getValue(master.id)
            // A posted month, including any individual edits, is already part of the actual totals.
            if (series.any { it.month == month }) return@sumOf 0L
            val rule = rulesByMaster[master.uuid]
            val exceptions = rule?.occurrences.orEmpty().filter { it.isOnlyThisOverride }.map { it.syncUuid }.toSet()
            val template = series.filter { it.month < month && it.uuid !in exceptions }
                .maxWithOrNull(compareBy<ForecastOccurrence> { it.month }.thenBy { it.date }.thenBy { it.id }) ?: master
            val dates = RecurrenceScheduleCalculator.computeRecurringDatesForMonth(
                template.date, template.month, month, template.frequency
            )
            val resumeFrom = rule?.resumeMinDateMillis
            dates.count { resumeFrom == null || PtBrDateUtils.startOfDayMillis(it) >= resumeFrom } * template.cents
        }
    }

    fun buildUpcomingCommitments(
        selectedMonth: String,
        allExpenses: List<Expense>,
        creditCards: List<CreditCard>,
        activeReminders: Map<Long, ExpenseReminder>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<UpcomingCommitmentItem> {
        val items = mutableListOf<UpcomingCommitmentItem>()
        val todayStart = PtBrDateUtils.startOfDayMillis(nowMillis)
        val horizonEnd = todayStart + 25L * 86_400_000L

        val monthParts = selectedMonth.split("-")
        val selYear = monthParts.getOrNull(0)?.toIntOrNull()
        val selMonthZero = monthParts.getOrNull(1)?.toIntOrNull()?.minus(1)

        // 1. Expenses in selected/current month with active payment reminders
        val monthExpenses = allExpenses.filter { it.month == selectedMonth }
        for (exp in monthExpenses) {
            val rem = activeReminders[exp.canonicalReminderKey] ?: activeReminders[exp.id]
            if (rem != null && rem.isEnabled && selYear != null && selMonthZero != null) {
                val cal = Calendar.getInstance().apply {
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.YEAR, selYear)
                    set(Calendar.MONTH, selMonthZero)
                    val maxD = getActualMaximum(Calendar.DAY_OF_MONTH)
                    set(Calendar.DAY_OF_MONTH, minOf(rem.reminderDay.coerceIn(1, 31), maxD))
                    set(Calendar.HOUR_OF_DAY, rem.reminderHour)
                    set(Calendar.MINUTE, rem.reminderMinute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis >= todayStart) {
                    val instBadge = if (exp.isInstallment && exp.currentInstallment != null && exp.totalInstallments != null) {
                        "Parcela ${exp.currentInstallment}/${exp.totalInstallments}"
                    } else null
                    items.add(
                        UpcomingCommitmentItem(
                            idKey = "rem_${exp.id}",
                            title = exp.description,
                            subtitle = "Lembrete dia ${rem.reminderDay.toString().padStart(2, '0')} às ${rem.reminderHour.toString().padStart(2, '0')}:${rem.reminderMinute.toString().padStart(2, '0')}",
                            dueDateMillis = cal.timeInMillis,
                            amountCents = exp.effectiveCents,
                            isInvoice = false,
                            installmentBadge = instBadge
                        )
                    )
                }
            } else if (exp.date in todayStart..horizonEnd && !exp.isInstallment) {
                // Future-dated scheduled bills without an explicit alarm
                items.add(
                    UpcomingCommitmentItem(
                        idKey = "sched_${exp.id}",
                        title = exp.description,
                        subtitle = "Agendado para ${PtBrDateUtils.formatDdMmYyyy(exp.date)}",
                        dueDateMillis = exp.date,
                        amountCents = exp.effectiveCents,
                        isInvoice = false
                    )
                )
            }
        }

        // 2. Credit card invoices with configured dueDay and non-zero competence balance
        if (selYear != null && selMonthZero != null) {
            for (card in creditCards) {
                val dueDay = card.dueDay ?: continue
                val invoiceCents = monthExpenses
                    .filter { it.paymentMethod == "credit_card" && it.creditCardId == card.id }
                    .sumOf { it.effectiveCents }
                if (invoiceCents > 0L) {
                    val cal = Calendar.getInstance().apply {
                        set(Calendar.DAY_OF_MONTH, 1)
                        set(Calendar.YEAR, selYear)
                        set(Calendar.MONTH, selMonthZero)
                        val maxD = getActualMaximum(Calendar.DAY_OF_MONTH)
                        set(Calendar.DAY_OF_MONTH, minOf(dueDay.coerceIn(1, 31), maxD))
                        set(Calendar.HOUR_OF_DAY, 12)
                        set(Calendar.MINUTE, 0)
                    }
                    items.add(
                        UpcomingCommitmentItem(
                            idKey = "inv_${card.id}_$selectedMonth",
                            title = "Fatura ${card.name}",
                            subtitle = "Vencimento dia ${dueDay.toString().padStart(2, '0')} • ${PtBrDateUtils.formatDdMmYyyy(cal.timeInMillis)}",
                            dueDateMillis = cal.timeInMillis,
                            amountCents = invoiceCents,
                            isInvoice = true
                        )
                    )
                }
            }
        }

        return items
            .distinctBy { it.idKey }
            .sortedBy { it.dueDateMillis }
            .take(5)
    }

    fun buildCreditCardUsageOverview(
        selectedMonth: String,
        creditCards: List<CreditCard>,
        allExpenses: List<Expense>
    ): List<CreditCardUsageItem> {
        if (selectedMonth.isBlank() || creditCards.isEmpty()) return emptyList()
        val cardExpenses = allExpenses.filter { it.paymentMethod == "credit_card" }

        return creditCards.mapNotNull { card ->
            val matched = cardExpenses.filter { exp ->
                exp.creditCardId == card.id ||
                    (exp.creditCardId == null && exp.creditCardName.equals(card.name, ignoreCase = true))
            }
            val currentInvoiceCents = matched
                .filter { it.month == selectedMonth }
                .sumOf { it.effectiveCents }
            val futureInstallmentsCents = matched
                .filter { it.month > selectedMonth }
                .sumOf { it.effectiveCents }

            val hasLimit = card.creditLimitCents != null && card.creditLimitCents > 0L
            if (currentInvoiceCents == 0L && futureInstallmentsCents == 0L && !hasLimit) {
                null
            } else {
                CreditCardUsageItem(
                    cardId = card.id,
                    cardName = card.name,
                    colorHex = card.color,
                    closingDay = card.closingDay,
                    dueDay = card.dueDay,
                    currentInvoiceCents = currentInvoiceCents,
                    futureInstallmentsCents = futureInstallmentsCents,
                    creditLimitCents = card.creditLimitCents?.takeIf { it > 0L }
                )
            }
        }.sortedWith(
            compareByDescending<CreditCardUsageItem> { it.committedLimitCents }
                .thenByDescending { it.creditLimitCents ?: 0L }
        )
    }

    fun generateRuleBasedInsights(
        summary: MonthExecutiveSummary,
        breakdown: List<CategoryBreakdownItem>,
        allExpenses: List<Expense>,
        selectedMonth: String,
        valuesHidden: Boolean = false,
        creditCardUsage: List<CreditCardUsageItem> = emptyList()
    ): List<FinancialInsight> {
        val insights = mutableListOf<FinancialInsight>()

        if (summary.expenseCents == 0L && summary.incomeCents == 0L && creditCardUsage.all { it.committedLimitCents == 0L }) {
            return emptyList()
        }

        // 1. Global budget warning / exceed
        val globalUsage = summary.budgetUsageFraction
        val globalLimit = summary.globalBudgetLimitCents
        if (globalUsage != null && globalLimit != null && globalLimit > 0L) {
            val pct = (globalUsage * 100f).roundToInt()
            if (pct > 100) {
                val excess = summary.expenseCents - globalLimit
                insights.add(
                    FinancialInsight(
                        id = "global_budget_exceeded",
                        title = "Orçamento mensal ultrapassado",
                        description = "Os gastos do mês superaram o teto planejado em ${MoneyFormatter.formatCents(excess, valuesHidden)}.",
                        severity = InsightSeverity.CRITICAL,
                        metricBadge = "$pct% do teto"
                    )
                )
            } else if (pct >= summary.globalBudgetThresholdPercent) {
                val remaining = (globalLimit - summary.expenseCents).coerceAtLeast(0L)
                insights.add(
                    FinancialInsight(
                        id = "global_budget_warning",
                        title = "Atenção ao orçamento do mês",
                        description = "Você já utilizou $pct% do orçamento. Restam ${MoneyFormatter.formatCents(remaining, valuesHidden)} livres.",
                        severity = InsightSeverity.WARNING,
                        metricBadge = "$pct%"
                    )
                )
            }
        }

        // 2. Category budget alerts
        breakdown.forEach { cat ->
            val ratio = cat.budgetRatio
            val limit = cat.budgetLimitCents
            if (ratio != null && limit != null && limit > 0L) {
                val pct = (ratio * 100f).roundToInt()
                if (pct > 100) {
                    insights.add(
                        FinancialInsight(
                            id = "cat_budget_over_${cat.categoryId}",
                            title = "${cat.emoji} ${cat.name} acima do limite",
                            description = "Gastou ${MoneyFormatter.formatCents(cat.amountCents, valuesHidden)} de ${MoneyFormatter.formatCents(limit, valuesHidden)} definidos para a categoria.",
                            severity = InsightSeverity.CRITICAL,
                            metricBadge = "$pct%"
                        )
                    )
                } else if (pct >= cat.alertThresholdPercent) {
                    insights.add(
                        FinancialInsight(
                            id = "cat_budget_warn_${cat.categoryId}",
                            title = "${cat.emoji} ${cat.name} próximo ao teto",
                            description = "Atingiu $pct% do orçamento mensal desta categoria.",
                            severity = InsightSeverity.WARNING,
                            metricBadge = "$pct%"
                        )
                    )
                }
            }
        }

        // 3. Category spike vs 3-month rolling average
        val prevMonths = (1..3).map { PtBrDateUtils.shiftYearMonth(selectedMonth, -it) }
        val prevExpenses = allExpenses.filter { it.month in prevMonths }
        if (prevExpenses.isNotEmpty()) {
            for (cat in breakdown.take(3)) {
                val pastTotal = prevExpenses.filter { it.categoryId == cat.categoryId }.sumOf { it.effectiveCents }
                val activeMonthsCount = prevMonths.count { m -> prevExpenses.any { it.month == m } }.coerceAtLeast(1)
                val avgCents = pastTotal / activeMonthsCount
                if (avgCents >= 5_000L && cat.amountCents > avgCents) {
                    val spikePct = (((cat.amountCents - avgCents).toDouble() / avgCents.toDouble()) * 100.0).roundToInt()
                    if (spikePct >= 25 && (cat.amountCents - avgCents) >= 5_000L) {
                        insights.add(
                            FinancialInsight(
                                id = "cat_spike_${cat.categoryId}",
                                title = "Alta em ${cat.name}",
                                description = "${cat.name} está $spikePct% acima da sua média recente (${MoneyFormatter.formatCents(avgCents, valuesHidden)}/mês).",
                                severity = InsightSeverity.WARNING,
                                metricBadge = "+$spikePct%"
                            )
                        )
                        break
                    }
                }
            }
        }

        // 4. Concentration insight on top category
        val topCategory = breakdown.firstOrNull { it.amountCents > 0L }
        if (topCategory != null && topCategory.shareFraction >= 0.42f && breakdown.count { it.amountCents > 0L } >= 2) {
            val pct = (topCategory.shareFraction * 100f).roundToInt()
            insights.add(
                FinancialInsight(
                    id = "top_concentration_${topCategory.categoryId}",
                    title = "${topCategory.emoji} ${topCategory.name} lidera os gastos",
                    description = "Concentra $pct% de todas as despesas deste mês (${MoneyFormatter.formatCents(topCategory.amountCents, valuesHidden)}).",
                    severity = InsightSeverity.INFO,
                    metricBadge = "$pct% do mês"
                )
            )
        }

        // 5. Future installment commitment insight
        if (summary.nextMonthInstallmentsCents > 0L) {
            val nextLabel = PtBrDateUtils.formatMonthYearLong(PtBrDateUtils.shiftYearMonth(selectedMonth, 1))
            insights.add(
                FinancialInsight(
                    id = "next_month_installments",
                    title = "Parcelas contratadas para $nextLabel",
                    description = "Você já possui ${MoneyFormatter.formatCents(summary.nextMonthInstallmentsCents, valuesHidden)} em parcelas ativas agendadas para o próximo mês.",
                    severity = InsightSeverity.INFO,
                    metricBadge = "Futuro"
                )
            )
        }

        // 6. Credit card limit utilization alert (80%+ or exceeded)
        creditCardUsage.forEach { card ->
            val usage = card.usageFraction
            val avail = card.availableLimitCents
            if (usage != null && avail != null && usage >= 0.80f) {
                val pct = (usage * 100f).roundToInt()
                if (pct > 100) {
                    insights.add(
                        FinancialInsight(
                            id = "card_limit_over_${card.cardId}",
                            title = "Limite de ${card.cardName} excedido",
                            description = "Fatura atual e parcelas futuras somam ${MoneyFormatter.formatCents(card.committedLimitCents, valuesHidden)}.",
                            severity = InsightSeverity.CRITICAL,
                            metricBadge = "$pct% do limite"
                        )
                    )
                } else {
                    insights.add(
                        FinancialInsight(
                            id = "card_limit_warn_${card.cardId}",
                            title = "Atenção ao limite do ${card.cardName}",
                            description = "Você comprometeu $pct% do limite total. Disponível: ${MoneyFormatter.formatCents(avail.coerceAtLeast(0L), valuesHidden)}.",
                            severity = InsightSeverity.WARNING,
                            metricBadge = "$pct%"
                        )
                    )
                }
            }
        }

        // 7. Positive savings rate recognition
        if (summary.incomeCents > 0L && summary.netBalanceCents > 0L) {
            val savingsPct = ((summary.netBalanceCents.toDouble() / summary.incomeCents.toDouble()) * 100.0).roundToInt()
            if (savingsPct >= 15) {
                insights.add(
                    FinancialInsight(
                        id = "positive_savings_rate",
                        title = "Margem positiva excelente",
                        description = "Você preservou $savingsPct% das suas receitas deste mês (${MoneyFormatter.formatCents(summary.netBalanceCents, valuesHidden)}).",
                        severity = InsightSeverity.POSITIVE,
                        metricBadge = "+$savingsPct%"
                    )
                )
            }
        }

        return insights.take(5)
    }
}
