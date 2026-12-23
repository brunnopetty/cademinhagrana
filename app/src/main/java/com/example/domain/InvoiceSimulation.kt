package com.example.domain

import com.example.database.CreditCard
import com.example.database.Expense
import com.example.database.effectiveCents

data class SimulatedInvoice(val month: String, val existingCents: Long, val addedCents: Long) {
    val projectedCents: Long get() = Math.addExact(existingCents, addedCents)
}

fun simulateInvoices(
    firstMonth: String,
    installments: List<Long>,
    card: CreditCard?,
    expenses: List<Expense>
): List<SimulatedInvoice> {
    val existing = expenses.asSequence()
        .filter { PaymentMethodMatcher.matches(it.paymentMethod, "credit_card") }
        .filter {
            when {
                card == null -> it.creditCardId == null && it.creditCardName.isNullOrBlank()
                it.creditCardId != null -> it.creditCardId == card.id
                else -> it.creditCardName.equals(card.name, ignoreCase = true)
            }
        }
        .groupBy { it.month }
    return installments.mapIndexed { index, cents ->
        val month = PtBrDateUtils.shiftYearMonth(firstMonth, index)
        SimulatedInvoice(month, existing[month].orEmpty().sumOf { it.effectiveCents }, cents)
    }
}
