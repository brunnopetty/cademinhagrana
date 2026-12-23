package com.example

import com.example.database.CreditCard
import com.example.database.Expense
import com.example.database.Income
import com.example.domain.FinancialAnalyticsEngine
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.domain.RecurrenceForecastRules
import com.example.domain.simulateInvoices
import org.junit.Assert.assertEquals
import org.junit.Test

class Finance21Test {
    private val november = PtBrDateUtils.parseDdMmYyyy("24-11-2026")!!
    private val weekly = Expense(id = 1, description = "Aula", amount = 50.0, categoryId = 1,
        paymentMethod = "pix_debit", date = november, month = "2026-11", isRecurring = true,
        recurrenceFrequency = "weekly", syncUuid = "aula")

    @Test fun monthlyPaymentTotalsMatchTheirOwnMethods() {
        val methods = listOf("Pix", "Débito", "poli", "mainha", "Crédito", "cash")
        val rows = methods.mapIndexed { i, method ->
            weekly.copy(id = i + 1L, paymentMethod = method, isRecurring = false)
        }
        val result = FinancialAnalyticsEngine.buildExecutiveSummary("2026-11", rows, emptyList(), emptyList())
        assertEquals(10_000L, result.pixDebitExpenseCents)
        assertEquals(5_000L, result.creditExpenseCents)
        assertEquals(mapOf("poli" to 5000L, "mainha" to 5000L, "cash" to 5000L), result.otherPaymentsByMethodCents)
        assertEquals(result.expenseCents, result.creditExpenseCents + result.pixDebitExpenseCents + result.otherPaymentsByMethodCents.values.sum())
    }

    @Test fun fiveTuesdaysAndThreeFortnightsAreCountedByDate() {
        val income = Income(id = 4, description = "Aulas", amount = 30.0, date = PtBrDateUtils.parseDdMmYyyy("17-11-2026")!!,
            month = "2026-11", category = "Trabalho", frequency = "biweekly", isRecurring = true)
        val future = FinancialAnalyticsEngine.buildFutureProjections("2026-11", 1, listOf(weekly), listOf(income)).single()
        val home = FinancialAnalyticsEngine.buildExecutiveSummary("2026-11", listOf(weekly), listOf(income), emptyList())
        assertEquals(25_000L, future.recurringExpensesCents)
        assertEquals(9_000L, future.projectedIncomeCents)
        assertEquals(future.totalProjectedExpensesCents, home.nextMonthCommittedCents)
    }

    @Test fun pausedRuleAndPostedOccurrenceAgreeInBothViews() {
        val rules = RecurrenceForecastRules(inactiveExpenses = setOf("aula"))
        val rows = listOf(weekly, weekly.copy(id = 2, originalRecurringExpenseId = 1,
            date = PtBrDateUtils.parseDdMmYyyy("01-12-2026")!!, month = "2026-12", amountCents = 2750))
        val result = FinancialAnalyticsEngine.buildFutureProjections("2026-11", 2, rows, emptyList(), rules = rules)
        assertEquals(listOf(2750L, 0L), result.map { it.recurringExpensesCents })
        assertEquals(2750L, FinancialAnalyticsEngine.buildExecutiveSummary("2026-11", rows, emptyList(), emptyList(), rules).nextMonthCommittedCents)
    }

    @Test fun purchaseSimulationInstallmentsKeepEveryCent() {
        val parts = MoneyFormatter.splitTotalAcrossInstallments(100_001L, 6)
        assertEquals(listOf(16_667L, 16_667L, 16_667L, 16_667L, 16_667L, 16_666L), parts)
        assertEquals(100_001L, parts.sum())
    }

    @Test fun purchaseSimulationUsesCardClosingDayAndPixCalendarMonth() {
        val beforeClosing = PtBrDateUtils.parseDdMmYyyy("09-12-2026")!!
        val afterClosing = PtBrDateUtils.parseDdMmYyyy("10-12-2026")!!
        assertEquals("2026-12", PtBrDateUtils.allocatedMonth(beforeClosing, "credit_card", 10))
        assertEquals("2027-01", PtBrDateUtils.allocatedMonth(afterClosing, "credit_card", 10))
        assertEquals("2026-12", PtBrDateUtils.allocatedMonth(afterClosing, "pix_debit", 10))
    }

    @Test fun simulationHonorsClosingDayCentsAndCardIdentity() {
        val card = CreditCard(id = 7, name = "Principal", closingDay = 31)
        val first = PtBrDateUtils.allocatedMonth(PtBrDateUtils.parseDdMmYyyy("31-01-2027")!!, "credit_card", card.closingDay)
        val full = MoneyFormatter.splitTotalAcrossInstallments(10_000, 3)
        val posted = weekly.copy(paymentMethod = "credit_card", creditCardId = null, creditCardName = "Principal", month = "2027-02")
        val other = posted.copy(creditCardId = 8)
        val rows = simulateInvoices(first, full, card, listOf(posted, other))
        assertEquals(listOf("2027-02", "2027-03", "2027-04"), rows.map { it.month })
        assertEquals(listOf(8334L, 3333L, 3333L), rows.map { it.projectedCents })
        assertEquals(10_000L, rows.sumOf { it.addedCents })
    }
}
