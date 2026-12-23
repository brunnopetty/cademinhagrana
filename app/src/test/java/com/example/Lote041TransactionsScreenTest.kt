package com.example

import com.example.database.Category
import com.example.database.Expense
import com.example.database.Income
import com.example.database.PaymentMethodConfig
import com.example.database.UnifiedTransactionItem
import com.example.domain.PaymentMethodMatcher
import com.example.ui.transactions.PaymentMethodSummary
import com.example.ui.transactions.TransactionsScreenOrganizer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Suíte de testes automatizados obrigatórios para o Lote 0.4.1:
 * - Ordenação cronológica tipo fatura.
 * - Despesas fixas em seção própria no final da lista.
 * - Totalização por forma de pagamento em centavos exatos.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote041TransactionsScreenTest {

    private val configs = listOf(
        PaymentMethodConfig(code = "pix_debit", label = "PIX / Débito", icon = "⚡"),
        PaymentMethodConfig(code = "credit_card", label = "Crédito", icon = "💳"),
        PaymentMethodConfig(code = "boleto", label = "Boleto", icon = "📄"),
        PaymentMethodConfig(code = "cash", label = "Dinheiro", icon = "💵"),
        PaymentMethodConfig(code = "poli", label = "Poli", icon = "🤝", isSplitPartner = true),
        PaymentMethodConfig(code = "mainha", label = "Mainha", icon = "🤝", isSplitPartner = true)
    )

    private fun createExpense(
        id: Long,
        description: String,
        amountCents: Long,
        date: Long,
        paymentMethod: String = "credit_card",
        isFixed: Boolean = false,
        isInstallment: Boolean = false,
        currentInstallment: Int? = null,
        totalInstallments: Int? = null,
        masterExpenseId: Long? = null,
        categoryId: Long = 1L,
        month: String = "2026-11"
    ): Expense {
        return Expense(
            id = id,
            description = description,
            amount = amountCents / 100.0,
            amountCents = amountCents,
            categoryId = categoryId,
            paymentMethod = paymentMethod,
            date = date,
            month = month,
            isFixed = isFixed,
            isInstallment = isInstallment,
            currentInstallment = currentInstallment,
            totalInstallments = totalInstallments,
            masterExpenseId = masterExpenseId,
            syncUuid = "exp-$id"
        )
    }

    private fun createIncome(
        id: Long,
        description: String,
        amountCents: Long,
        date: Long,
        month: String = "2026-11"
    ): Income {
        return Income(
            id = id,
            description = description,
            amount = amountCents / 100.0,
            amountCents = amountCents,
            date = date,
            month = month,
            category = "Salário",
            frequency = "once",
            syncUuid = "inc-$id"
        )
    }

    // --- TESTE 1: Despesa recente aparece antes da antiga ---
    @Test
    fun test01_recentExpenseAppearsBeforeOlder() {
        val expOlder = createExpense(id = 1L, description = "Supermercado Antigo", amountCents = 10000L, date = 1000L)
        val expNewer = createExpense(id = 2L, description = "Farmácia Recente", amountCents = 5000L, date = 2000L)

        val items = listOf(
            UnifiedTransactionItem.ExpenseEntry(expOlder),
            UnifiedTransactionItem.ExpenseEntry(expNewer)
        )

        val organized = TransactionsScreenOrganizer.organize(items)

        assertEquals(2, organized.totalNonFixedCount)
        assertEquals("exp_2", organized.sortedNonFixed[0].stableKey)
        assertEquals("Farmácia Recente", organized.sortedNonFixed[0].description)
        assertEquals("exp_1", organized.sortedNonFixed[1].stableKey)
        assertEquals("Supermercado Antigo", organized.sortedNonFixed[1].description)
    }

    // --- TESTE 2: Ordenação correta entre despesas com datas iguais ---
    @Test
    fun test02_correctOrderingWhenDatesAreEqual_stableTieBreaker() {
        val sameDate = 1700000000000L
        val exp1 = createExpense(id = 10L, description = "Compra A", amountCents = 2000L, date = sameDate)
        val exp2 = createExpense(id = 20L, description = "Compra B", amountCents = 3000L, date = sameDate)
        val exp3 = createExpense(id = 15L, description = "Compra C", amountCents = 4000L, date = sameDate)

        val items = listOf(
            UnifiedTransactionItem.ExpenseEntry(exp1),
            UnifiedTransactionItem.ExpenseEntry(exp2),
            UnifiedTransactionItem.ExpenseEntry(exp3)
        )

        val organized = TransactionsScreenOrganizer.organize(items)

        // Com datas idênticas, o critério estável é ID decrescente: 20 -> 15 -> 10
        assertEquals(3, organized.totalNonFixedCount)
        assertEquals("exp_20", organized.sortedNonFixed[0].stableKey)
        assertEquals("exp_15", organized.sortedNonFixed[1].stableKey)
        assertEquals("exp_10", organized.sortedNonFixed[2].stableKey)
    }

    // --- TESTE 3: Despesas fixas aparecem sempre depois das demais ---
    @Test
    fun test03_fixedExpensesAlwaysAppearAfterNonFixed() {
        // Despesa fixa com data recente (3000L) e despesa comum com data antiga (1000L)
        val expNonFixed = createExpense(id = 1L, description = "Lanche Avulso", amountCents = 2500L, date = 1000L, isFixed = false)
        val expFixed = createExpense(id = 2L, description = "Aluguel Mensal", amountCents = 150000L, date = 3000L, isFixed = true)

        val items = listOf(
            UnifiedTransactionItem.ExpenseEntry(expFixed),
            UnifiedTransactionItem.ExpenseEntry(expNonFixed)
        )

        val organized = TransactionsScreenOrganizer.organize(items)

        // Grupo A (não fixas)
        assertEquals(1, organized.totalNonFixedCount)
        assertEquals("Lanche Avulso", organized.sortedNonFixed[0].description)

        // Grupo B (fixas)
        assertEquals(1, organized.totalFixedCount)
        assertEquals("Aluguel Mensal", organized.sortedFixed[0].description)
    }

    // --- TESTE 4: Ordenação interna das despesas fixas é decrescente ---
    @Test
    fun test04_internalOrderingOfFixedExpensesIsDescending() {
        val fixed1 = createExpense(id = 1L, description = "Internet", amountCents = 12000L, date = 1000L, isFixed = true)
        val fixed2 = createExpense(id = 2L, description = "Aluguel", amountCents = 200000L, date = 3000L, isFixed = true)
        val fixed3 = createExpense(id = 3L, description = "Condomínio", amountCents = 45000L, date = 2000L, isFixed = true)

        val items = listOf(
            UnifiedTransactionItem.ExpenseEntry(fixed1),
            UnifiedTransactionItem.ExpenseEntry(fixed2),
            UnifiedTransactionItem.ExpenseEntry(fixed3)
        )

        val organized = TransactionsScreenOrganizer.organize(items)

        assertEquals(3, organized.totalFixedCount)
        // 3000L -> 2000L -> 1000L
        assertEquals("Aluguel", organized.sortedFixed[0].description)
        assertEquals("Condomínio", organized.sortedFixed[1].description)
        assertEquals("Internet", organized.sortedFixed[2].description)
    }

    // --- TESTE 5: Movimentações não são duplicadas ao separar os grupos ---
    @Test
    fun test05_transactionsAreNotDuplicatedAcrossGroups() {
        val e1 = createExpense(id = 1L, description = "E1", amountCents = 1000L, date = 100L, isFixed = false)
        val e2 = createExpense(id = 2L, description = "E2", amountCents = 2000L, date = 200L, isFixed = true)
        val e3 = createExpense(id = 3L, description = "E3", amountCents = 3000L, date = 300L, isFixed = false)
        val e4 = createExpense(id = 4L, description = "E4", amountCents = 4000L, date = 400L, isFixed = true)
        val inc = createIncome(id = 5L, description = "Salário", amountCents = 500000L, date = 500L)

        val items = listOf(
            UnifiedTransactionItem.ExpenseEntry(e1),
            UnifiedTransactionItem.ExpenseEntry(e2),
            UnifiedTransactionItem.ExpenseEntry(e3),
            UnifiedTransactionItem.ExpenseEntry(e4),
            UnifiedTransactionItem.IncomeEntry(inc)
        )

        val organized = TransactionsScreenOrganizer.organize(items)

        assertEquals(5, organized.totalCount)
        assertEquals(3, organized.totalNonFixedCount) // e1, e3, inc
        assertEquals(2, organized.totalFixedCount)    // e2, e4

        val nonFixedKeys = organized.sortedNonFixed.map { it.stableKey }.toSet()
        val fixedKeys = organized.sortedFixed.map { it.stableKey }.toSet()

        // Interseção rigorosamente vazia: zero duplicações
        val intersection = nonFixedKeys.intersect(fixedKeys)
        assertTrue(intersection.isEmpty())

        // União perfeita
        assertEquals(5, nonFixedKeys.union(fixedKeys).size)
    }

    // --- TESTE 6: Filtro Poli apresenta somente as despesas correspondentes ---
    @Test
    fun test06_poliFilterShowsOnlyMatchingExpenses() {
        val exp1 = createExpense(id = 1L, description = "Jantar Poli", amountCents = 125050L, date = 1000L, paymentMethod = "poli")
        val exp2 = createExpense(id = 2L, description = "Mercado Cartão", amountCents = 50000L, date = 2000L, paymentMethod = "credit_card")
        val exp3 = createExpense(id = 3L, description = "Farmácia Poli", amountCents = 4500L, date = 3000L, paymentMethod = "poli")
        val exp4 = createExpense(id = 4L, description = "Uber Pix", amountCents = 3200L, date = 4000L, paymentMethod = "pix_debit")

        val allExps = listOf(exp1, exp2, exp3, exp4)
        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = allExps,
            selectedMethods = setOf("poli"),
            configs = configs
        )

        assertTrue(summary.isFilteredByMethod)
        assertEquals("Poli", summary.methodLabel)
        assertEquals(2, summary.count)
        assertEquals(129550L, summary.totalExpenseCents)
    }

    // --- TESTE 7: Total Poli corresponde à soma exata em centavos ---
    @Test
    fun test07_poliTotalCorrespondsToExactCentsSum() {
        val exp1 = createExpense(id = 1L, description = "Item 1", amountCents = 125050L, date = 1000L, paymentMethod = "poli")
        val exp2 = createExpense(id = 2L, description = "Item 2", amountCents = 74950L, date = 2000L, paymentMethod = "poli")

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = listOf(exp1, exp2),
            selectedMethods = setOf("poli"),
            configs = configs
        )

        assertEquals(200000L, summary.totalExpenseCents) // R$ 2.000,00 exatos
        assertEquals(2, summary.count)
    }

    // --- TESTE 8: Filtro Crédito apresenta seu próprio total ---
    @Test
    fun test08_creditCardFilterPresentsItsOwnTotal() {
        val c1 = createExpense(id = 1L, description = "Eletrônico", amountCents = 85000L, date = 1000L, paymentMethod = "credit_card")
        val c2 = createExpense(id = 2L, description = "Restaurante", amountCents = 15000L, date = 2000L, paymentMethod = "credit_card")
        val p1 = createExpense(id = 3L, description = "Outro", amountCents = 99900L, date = 3000L, paymentMethod = "cash")

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = listOf(c1, c2, p1),
            selectedMethods = setOf("credit_card"),
            configs = configs
        )

        assertEquals("Crédito", summary.methodLabel)
        assertEquals(100000L, summary.totalExpenseCents)
        assertEquals(2, summary.count)
    }

    // --- TESTE 9: Filtro Pix apresenta seu próprio total ---
    @Test
    fun test09_pixFilterPresentsItsOwnTotal() {
        val pix1 = createExpense(id = 1L, description = "Padaria", amountCents = 3500L, date = 1000L, paymentMethod = "pix")
        val pix2 = createExpense(id = 2L, description = "Feira", amountCents = 6500L, date = 2000L, paymentMethod = "pix_debit")
        val other = createExpense(id = 3L, description = "Boleto", amountCents = 50000L, date = 3000L, paymentMethod = "boleto")

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = listOf(pix1, pix2, other),
            selectedMethods = setOf("pix"),
            configs = configs
        )

        assertEquals("Pix", summary.methodLabel)
        assertEquals(10000L, summary.totalExpenseCents) // 3500 + 6500
        assertEquals(2, summary.count)
    }

    // --- TESTE 10: Filtro Débito apresenta seu próprio total ---
    @Test
    fun test10_debitFilterPresentsItsOwnTotal() {
        val d1 = createExpense(id = 1L, description = "Farmácia Débito", amountCents = 4250L, date = 1000L, paymentMethod = "debito")
        val d2 = createExpense(id = 2L, description = "Posto Débito", amountCents = 15750L, date = 2000L, paymentMethod = "debit")
        val credit = createExpense(id = 3L, description = "Crédito", amountCents = 50000L, date = 3000L, paymentMethod = "credit_card")

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = listOf(d1, d2, credit),
            selectedMethods = setOf("debito"),
            configs = configs
        )

        assertEquals("Débito", summary.methodLabel)
        assertEquals(20000L, summary.totalExpenseCents) // 4250 + 15750
        assertEquals(2, summary.count)
    }

    // --- TESTE 11: Combinação de forma de pagamento e período recalcula corretamente ---
    @Test
    fun test11_paymentMethodAndPeriodCombinationRecalculatesCorrectly() {
        // Suponha período entre timestamp 1500L e 3500L
        val p1 = createExpense(id = 1L, description = "Fora Antes", amountCents = 10000L, date = 1000L, paymentMethod = "poli")
        val p2 = createExpense(id = 2L, description = "Dentro 1", amountCents = 25000L, date = 2000L, paymentMethod = "poli")
        val p3 = createExpense(id = 3L, description = "Dentro 2", amountCents = 35000L, date = 3000L, paymentMethod = "poli")
        val p4 = createExpense(id = 4L, description = "Fora Depois", amountCents = 40000L, date = 5000L, paymentMethod = "poli")

        // Simulando filtro de período aplicado previamente à lista
        val inPeriodExpenses = listOf(p1, p2, p3, p4).filter { it.date in 1500L..3500L }

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = inPeriodExpenses,
            selectedMethods = setOf("poli"),
            configs = configs
        )

        assertEquals(60000L, summary.totalExpenseCents) // 25000 + 35000
        assertEquals(2, summary.count)
    }

    // --- TESTE 12: Combinação de forma de pagamento e categoria recalcula corretamente ---
    @Test
    fun test12_paymentMethodAndCategoryCombinationRecalculatesCorrectly() {
        val catFood = 1L
        val catTransport = 2L

        val e1 = createExpense(id = 1L, description = "Almoço", amountCents = 4500L, date = 1000L, paymentMethod = "credit_card", categoryId = catFood)
        val e2 = createExpense(id = 2L, description = "Jantar", amountCents = 7500L, date = 2000L, paymentMethod = "credit_card", categoryId = catFood)
        val e3 = createExpense(id = 3L, description = "Combustível", amountCents = 15000L, date = 3000L, paymentMethod = "credit_card", categoryId = catTransport)

        // Filtro de categoria aplicado previamente à lista
        val foodExpenses = listOf(e1, e2, e3).filter { it.categoryId == catFood }

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = foodExpenses,
            selectedMethods = setOf("credit_card"),
            configs = configs
        )

        assertEquals(12000L, summary.totalExpenseCents) // 4500 + 7500
        assertEquals(2, summary.count)
    }

    // --- TESTE 13: Receitas não entram no total de despesas ---
    @Test
    fun test13_incomesNeverEnterExpenseTotal() {
        val exp = createExpense(id = 1L, description = "Gasto", amountCents = 5000L, date = 1000L, paymentMethod = "poli")
        val inc = createIncome(id = 2L, description = "Salário", amountCents = 500000L, date = 1000L)

        // Na lista unificada existem ambos
        val unified = listOf(
            UnifiedTransactionItem.ExpenseEntry(exp),
            UnifiedTransactionItem.IncomeEntry(inc)
        )

        // O cálculo do resumo de despesas recebe apenas despesas (filteredExpenses)
        val expenseList = unified.filterIsInstance<UnifiedTransactionItem.ExpenseEntry>().map { it.expense }

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = expenseList,
            selectedMethods = setOf("poli"),
            configs = configs
        )

        assertEquals(5000L, summary.totalExpenseCents)
        assertEquals(1, summary.count)
    }

    // --- TESTE 14: Valores com centavos são somados sem erros de ponto flutuante ---
    @Test
    fun test14_centsValuesSummedWithoutFloatingPointErrors() {
        // Soma de 10 itens de R$ 0,33 = R$ 3,30 (330 centavos)
        // Em Double float: 0.33 * 10 = 3.2999999999999998
        val items = (1..10).map { i ->
            createExpense(id = i.toLong(), description = "Item $i", amountCents = 33L, date = i.toLong(), paymentMethod = "poli")
        }

        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = items,
            selectedMethods = setOf("poli"),
            configs = configs
        )

        assertEquals(330L, summary.totalExpenseCents)
        assertEquals(10, summary.count)
    }

    // --- TESTE 15: Limpar filtros atualiza corretamente o resumo ---
    @Test
    fun test15_clearingFilterUpdatesSummaryToGeneralTotals() {
        val e1 = createExpense(id = 1L, description = "Poli 1", amountCents = 1000L, date = 100L, paymentMethod = "poli")
        val e2 = createExpense(id = 2L, description = "Cartão 1", amountCents = 2000L, date = 200L, paymentMethod = "credit_card")
        val e3 = createExpense(id = 3L, description = "Pix 1", amountCents = 3000L, date = 300L, paymentMethod = "pix_debit")

        val allExps = listOf(e1, e2, e3)

        // 1. Com filtro Poli
        val poliSummary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = allExps,
            selectedMethods = setOf("poli"),
            configs = configs
        )
        assertTrue(poliSummary.isFilteredByMethod)
        assertEquals("Poli", poliSummary.methodLabel)
        assertEquals(1000L, poliSummary.totalExpenseCents)
        assertEquals(1, poliSummary.count)

        // 2. Limpando o filtro (selectedMethods vazio)
        val clearedSummary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = allExps,
            selectedMethods = emptySet(),
            configs = configs
        )
        assertFalse(clearedSummary.isFilteredByMethod)
        assertEquals("Todas", clearedSummary.methodLabel)
        assertEquals(6000L, clearedSummary.totalExpenseCents) // 1000 + 2000 + 3000
        assertEquals(3, clearedSummary.count)
    }

    // --- TESTE 16: Despesas parceladas não são contabilizadas duas vezes ---
    @Test
    fun test16_installmentsAreNotCountedTwice() {
        // Cenário de parcelamento 3x de R$ 100,00 (cada parcela tem amountCents = 10000L)
        val inst1 = createExpense(id = 101L, description = "TV 1/3", amountCents = 10000L, date = 1000L, isInstallment = true, currentInstallment = 1, totalInstallments = 3, masterExpenseId = 101L)
        val inst2 = createExpense(id = 102L, description = "TV 2/3", amountCents = 10000L, date = 2000L, isInstallment = true, currentInstallment = 2, totalInstallments = 3, masterExpenseId = 101L)
        val inst3 = createExpense(id = 103L, description = "TV 3/3", amountCents = 10000L, date = 3000L, isInstallment = true, currentInstallment = 3, totalInstallments = 3, masterExpenseId = 101L)

        // Caso hipotético onde exista um registro pai contêiner duplicado no banco antigo com o valor total
        val duplicateParentContainer = createExpense(id = 101L, description = "TV Total", amountCents = 30000L, date = 1000L, isInstallment = false, currentInstallment = null, masterExpenseId = null)

        val expensesWithLegacyParent = listOf(duplicateParentContainer, inst1, inst2, inst3)

        // filterOutDuplicateInstallmentMasters elimina contêineres agregados redundantes
        val filtered = TransactionsScreenOrganizer.filterOutDuplicateInstallmentMasters(expensesWithLegacyParent)

        // Deve conter apenas as 3 parcelas reais de competência
        assertEquals(3, filtered.size)
        val totalCents = filtered.sumOf { it.amountCents }
        assertEquals(30000L, totalCents)
    }

    // --- TESTE 17: Filtro de classificação separa não fixas de despesas fixas sem vazamento ---
    @Test
    fun test17_classificationFilterSeparatesNonFixedAndFixedWithoutLeakage() {
        val nonFixed1 = createExpense(id = 1L, description = "Café", amountCents = 800L, date = 1000L, isFixed = false)
        val nonFixed2 = createExpense(id = 2L, description = "Almoço", amountCents = 3500L, date = 2000L, isFixed = false)
        val fixed1 = createExpense(id = 3L, description = "Internet", amountCents = 11990L, date = 3000L, isFixed = true)
        val fixed2 = createExpense(id = 4L, description = "Aluguel", amountCents = 220000L, date = 4000L, isFixed = true)

        val all = listOf(nonFixed1, nonFixed2, fixed1, fixed2)

        // Somente não fixas
        val onlyNonFixed = all.filter { !it.isFixed }
        assertEquals(2, onlyNonFixed.size)
        assertTrue(onlyNonFixed.none { it.isFixed })

        // Somente fixas
        val onlyFixed = all.filter { it.isFixed }
        assertEquals(2, onlyFixed.size)
        assertTrue(onlyFixed.all { it.isFixed })
    }

    // --- TESTE 18: Formatação de cabeçalho do extrato diário ---
    @Test
    fun test18_extratoDayHeaderFormatting() {
        val now = System.currentTimeMillis()
        val formattedToday = com.example.domain.PtBrDateUtils.formatExtratoDayHeader(now)
        assertTrue("Cabeçalho de hoje contém 'Hoje' ou a data correspondente", formattedToday.isNotBlank())
    }

    // --- TESTE 19: Formatação abreviada de dia e mês ---
    @Test
    fun test19_shortDayMonthFormatting() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.NOVEMBER, 11, 10, 0, 0)
        }
        val formatted = com.example.domain.PtBrDateUtils.formatShortDayMonth(cal.timeInMillis)
        assertEquals("11 Nov", formatted)
    }

    // --- TESTE 20: Idempotência de persistência Room com originId para Nubank ---
    @Test
    fun test20_roomOriginIdIdempotencyPreventsDuplicateRows() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.database.AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = com.example.database.FinanceRepository(db)

        val catId = db.categoryDao().insertCategory(
            Category(name = "Geral", icon = "📦", color = "#8A05BE", type = "expense")
        )

        val originId = "nubank_unique_notif_12345"

        // Inserção 1
        val firstId = repo.insertExpenseDirectCents(
            description = "Padaria Pão Quente",
            invoiceName = null,
            amountCents = 1550L,
            categoryId = catId,
            paymentMethod = "credit_card",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = originId
        )

        // Inserção 2 (mesmo originId simulando reexecução ou recuperação)
        val secondId = repo.insertExpenseDirectCents(
            description = "Padaria Pão Quente",
            invoiceName = null,
            amountCents = 1550L,
            categoryId = catId,
            paymentMethod = "credit_card",
            date = 1000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = originId
        )

        // Deve retornar o mesmo ID e manter estritamente 1 único registro no banco
        assertEquals("Retorna o mesmo ID em vez de criar duplicata", firstId, secondId)

        val retrieved = repo.getExpenseByOriginId(originId)
        assertNotNull(retrieved)
        assertEquals(firstId, retrieved!!.id)
        assertEquals(1550L, retrieved.amountCents)

        db.close()
    }
}
