package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.ExpectedRevisionToken
import com.example.database.Expense
import com.example.database.ExpenseSplitParticipant
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.Income
import com.example.database.RecurrenceEditScope
import com.example.database.UpdateResult
import com.example.database.effectiveCents
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.PtBrDateUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.Calendar

/**
 * LOTE 0.4.6 — Suíte de integridade das recorrências (Repositório + ViewModel).
 *
 * Separação explícita de camadas:
 * - repo01..repo06: Testes diretos de repositório / Room v10 (sem UI).
 * - vm07..vm08: Testes de integração ViewModel + Room + StateFlows.
 * (Os testes de UI Jetpack Compose ui09..ui11 estão em Lote046ComposeUiTest.kt.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote046RecurringIntegrityTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var inMemoryDb: AppDatabase
    private lateinit var repo: FinanceRepository
    private var expCatId: Long = 1L
    private var cardNoClosingId: Long = 1L
    private var cardClosingDay5Id: Long = 2L

    @Before
    fun setUp(): Unit = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext

        inMemoryDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinanceRepository(inMemoryDb)

        expCatId = inMemoryDb.categoryDao().insertCategory(
            Category(name = "Moradia", icon = "🏠", color = "#5E35B1", type = "expense")
        )
        cardNoClosingId = inMemoryDb.creditCardDao().insertCreditCard(
            CreditCard(name = "Nubank Sem Fechamento", color = "#8A05BE", closingDay = null, dueDay = 12)
        )
        cardClosingDay5Id = inMemoryDb.creditCardDao().insertCreditCard(
            CreditCard(name = "Inter Dia 5", color = "#FF7A00", closingDay = 5, dueDay = 15)
        )
        Unit
    }

    @After
    fun tearDown(): Unit = runBlocking {
        inMemoryDb.close()
        val singletonDb = AppDatabase.getDatabase(context)
        singletonDb.expenseDao().deleteAllExpenses()
        singletonDb.incomeDao().deleteAllIncomes()
        singletonDb.creditCardDao().deleteAllCreditCards()
        singletonDb.categoryDao().deleteAllCategories()
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        Unit
    }

    private fun dateMillis(year: Int, monthOneBased: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private suspend fun setupFreshSingletonForViewModel(): Triple<AppDatabase, Long, Long> {
        val singletonDb = AppDatabase.getDatabase(context)
        singletonDb.expenseDao().deleteAllExpenses()
        singletonDb.incomeDao().deleteAllIncomes()
        singletonDb.creditCardDao().deleteAllCreditCards()
        singletonDb.categoryDao().deleteAllCategories()
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val catExpId = singletonDb.categoryDao().insertCategory(
            Category(name = "Moradia", icon = "🏠", color = "#5E35B1", type = "expense")
        )
        val catIncId = singletonDb.categoryDao().insertCategory(
            Category(name = "Salário", icon = "💼", color = "#2E7D32", type = "income")
        )
        return Triple(singletonDb, catExpId, catIncId)
    }

    private suspend fun waitUntilCondition(timeoutMs: Long = 5_000L, predicate: suspend () -> Boolean) {
        val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper()
            if (predicate()) return
            delay(25)
        }
        ShadowLooper.idleMainLooper()
        assertTrue("Condição assíncrona não foi satisfeita em ${timeoutMs}ms", predicate())
    }

    // =========================================================================
    // REPOSITÓRIO — CENÁRIOS 1 A 6
    // =========================================================================

    @Test
    fun repo01_realBugScenario_decemberAndJanuary_thisAndFuture_updatesBothKeepsDecemberAndSpawnsFebruary() = runBlocking {
        // 1. Cria recorrente em novembro (2026-11) — R$ 150,00
        val novDate = dateMillis(2026, 11, 10)
        val masterId = repo.insertExpenseDirectCents(
            description = "Internet Fibra",
            invoiceName = null,
            amountCents = 15000L,
            categoryId = expCatId,
            paymentMethod = "pix_debit",
            date = novDate,
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            isFixed = true,
            recurrenceFrequency = "monthly"
        )

        // 2. Materializa dezembro (2026-12) e janeiro (2027-01)
        repo.spawnRecurringsForMonth("2026-12")
        repo.spawnRecurringsForMonth("2027-01")

        val allInitial = inMemoryDb.expenseDao().getAllExpenses().first()
        assertEquals(3, allInitial.size)
        val decExpense = allInitial.single { it.month == "2026-12" }
        val janExpense = allInitial.single { it.month == "2027-01" }
        val decVersioned = repo.getExpenseVersioned(decExpense.id)!!

        // 3. Edita dezembro com THIS_AND_FUTURE para R$ 220,00
        val res = repo.updateExpenseUnified(
            id = decExpense.id,
            expectedToken = decVersioned.token,
            description = "Internet Fibra Plus",
            categoryId = expCatId,
            date = decExpense.date,
            notes = "Reajuste anual",
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 22000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
            isFixed = true
        )
        assertTrue(res is UpdateResult.Success)

        // 4. Gera fevereiro (2027-02)
        repo.spawnRecurringsForMonth("2027-02")

        val afterAll = inMemoryDb.expenseDao().getAllExpenses().first()
        val novList = afterAll.filter { it.month == "2026-11" }
        val decList = afterAll.filter { it.month == "2026-12" }
        val janList = afterAll.filter { it.month == "2027-01" }
        val febList = afterAll.filter { it.month == "2027-02" }

        assertEquals(1, novList.size)
        assertEquals(1, decList.size) // Nunca desaparece de dezembro
        assertEquals(1, janList.size) // Nunca duplica em janeiro
        assertEquals(1, febList.size)

        // Novembro preservado no valor anterior
        assertEquals(15000L, novList.single().effectiveCents)
        assertEquals("Internet Fibra", novList.single().description)
        assertEquals(masterId, novList.single().id)

        // Dezembro, Janeiro e Fevereiro atualizados para o novo valor
        assertEquals(22000L, decList.single().effectiveCents)
        assertEquals("Internet Fibra Plus", decList.single().description)
        assertEquals(janExpense.id, janList.single().id)
        assertEquals(22000L, janList.single().effectiveCents)
        assertEquals("Internet Fibra Plus", janList.single().description)
        assertEquals(22000L, febList.single().effectiveCents)
        assertEquals("Internet Fibra Plus", febList.single().description)
    }

    @Test
    fun repo02_competencePreservation_creditCardNoClosing_closingDay5_andExplicitDateMove() = runBlocking {
        // Caso A: Cartão sem closingDay — compra recorrente em 10/11/2026 cai na fatura 2026-12.
        // Ao materializar 2027-01, child tem month = "2027-01" e date = 10/01/2027.
        // Ao editar 2027-01 sem mudar a data, a competência DEVE continuar "2027-01" (não deslocar para "2027-02").
        val cardNoCloseMasterId = repo.insertExpenseDirectCents(
            description = "Streaming HD",
            invoiceName = "STREAM*HD",
            amountCents = 4990L,
            categoryId = expCatId,
            paymentMethod = "credit_card",
            creditCardId = cardNoClosingId,
            creditCardName = "Nubank Sem Fechamento",
            date = dateMillis(2026, 11, 10),
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            isFixed = false
        )
        val masterNoClose = inMemoryDb.expenseDao().getExpenseById(cardNoCloseMasterId)!!
        assertEquals("2026-12", masterNoClose.month)

        repo.spawnRecurringsForMonth("2027-01")
        val childJan = inMemoryDb.expenseDao().getAllExpenses().first()
            .single { it.originalRecurringExpenseId == cardNoCloseMasterId && it.month == "2027-01" }

        val childVer = repo.getExpenseVersioned(childJan.id)!!
        val editChild = repo.updateExpenseUnified(
            id = childJan.id,
            expectedToken = childVer.token,
            description = "Streaming 4K",
            categoryId = expCatId,
            date = childJan.date,
            notes = null,
            invoiceName = "STREAM*4K",
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 5990L,
            paymentMethod = "credit_card",
            creditCardId = cardNoClosingId,
            recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
            isFixed = false
        )
        assertTrue(editChild is UpdateResult.Success)
        val updatedChild = (editChild as UpdateResult.Success).data
        assertEquals("2027-01", updatedChild.month)
        assertFalse(updatedChild.isFixed) // Respeita isFixed explícito = false

        // Caso B: Cartão com closingDay = 5 — compra em 10/11 cai na fatura 2026-12.
        // Quando spawnRecurringsForMonth("2027-01") materializa 10/01/2027 em month = "2027-01",
        // editar essa ocorrência de janeiro NÃO pode deslocá-la para fevereiro só porque dia 10 >= closingDay 5!
        val cardClose5MasterId = repo.insertExpenseDirectCents(
            description = "Academia Smart",
            invoiceName = null,
            amountCents = 11900L,
            categoryId = expCatId,
            paymentMethod = "credit_card",
            creditCardId = cardClosingDay5Id,
            creditCardName = "Inter Dia 5",
            date = dateMillis(2026, 11, 10),
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            isFixed = true
        )
        repo.spawnRecurringsForMonth("2027-01")
        val childClose5Jan = inMemoryDb.expenseDao().getAllExpenses().first()
            .single { it.originalRecurringExpenseId == cardClose5MasterId && it.month == "2027-01" }
        val childClose5Ver = repo.getExpenseVersioned(childClose5Jan.id)!!
        val resClose5 = repo.updateExpenseUnified(
            id = childClose5Jan.id,
            expectedToken = childClose5Ver.token,
            description = "Academia Smart Black",
            categoryId = expCatId,
            date = childClose5Jan.date,
            notes = null,
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 13900L,
            paymentMethod = "credit_card",
            creditCardId = cardClosingDay5Id,
            recurrenceScope = RecurrenceEditScope.ONLY_THIS,
            isFixed = true
        )
        assertTrue(resClose5 is UpdateResult.Success)
        assertEquals("2027-01", (resClose5 as UpdateResult.Success).data.month)

        // Caso C: Mudança explícita de data em pix_debit (10/12 -> 12/01) desloca competência coerentemente (+1 mês)
        val pixMasterId = repo.insertExpenseDirectCents(
            description = "Seguro Auto",
            invoiceName = null,
            amountCents = 25000L,
            categoryId = expCatId,
            paymentMethod = "pix_debit",
            date = dateMillis(2026, 12, 10),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        val pixVer = repo.getExpenseVersioned(pixMasterId)!!
        val movedRes = repo.updateExpenseUnified(
            id = pixMasterId,
            expectedToken = pixVer.token,
            description = "Seguro Auto",
            categoryId = expCatId,
            date = dateMillis(2027, 1, 12),
            notes = null,
            invoiceName = null,
            isRecurring = false,
            recurrenceFrequency = "monthly",
            amountCents = 25000L,
            paymentMethod = "pix_debit",
            creditCardId = null
        )
        assertTrue(movedRes is UpdateResult.Success)
        assertEquals("2027-01", (movedRes as UpdateResult.Success).data.month)
    }

    @Test
    fun repo03_onlyThisScope_editsOnlySelectedAndDoesNotContaminateExistingOrFutureSpawnedMonths() = runBlocking {
        repo.insertExpenseDirectCents(
            description = "Energia Elétrica",
            invoiceName = null,
            amountCents = 18000L,
            categoryId = expCatId,
            paymentMethod = "pix_debit",
            date = dateMillis(2026, 11, 15),
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            isFixed = true
        )
        repo.spawnRecurringsForMonth("2026-12")
        repo.spawnRecurringsForMonth("2027-01")

        val allBefore = inMemoryDb.expenseDao().getAllExpenses().first()
        val dec = allBefore.single { it.month == "2026-12" }
        val decVer = repo.getExpenseVersioned(dec.id)!!

        // Edita dezembro com ONLY_THIS (exceção pontual: mês de bandeira vermelha em dez = R$ 310,00)
        val res = repo.updateExpenseUnified(
            id = dec.id,
            expectedToken = decVer.token,
            description = "Energia Elétrica (Dezembro Extra)",
            categoryId = expCatId,
            date = dec.date,
            notes = "Ar condicionado",
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 31000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            recurrenceScope = RecurrenceEditScope.ONLY_THIS,
            isFixed = true
        )
        assertTrue(res is UpdateResult.Success)

        // Materializa fevereiro após editar dezembro em ONLY_THIS:
        // deve herdar R$ 180,00 da série (e NÃO R$ 310,00 de dezembro!)
        repo.spawnRecurringsForMonth("2027-02")

        val allAfter = inMemoryDb.expenseDao().getAllExpenses().first()
        val nov = allAfter.single { it.month == "2026-11" }
        val decAfter = allAfter.single { it.month == "2026-12" }
        val janAfter = allAfter.single { it.month == "2027-01" }
        val febAfter = allAfter.single { it.month == "2027-02" }

        assertEquals(18000L, nov.effectiveCents)
        assertEquals(31000L, decAfter.effectiveCents)
        assertEquals("Energia Elétrica (Dezembro Extra)", decAfter.description)
        assertEquals(18000L, janAfter.effectiveCents)
        assertEquals("Energia Elétrica", janAfter.description)
        assertEquals(18000L, febAfter.effectiveCents)
        assertEquals("Energia Elétrica", febAfter.description)
    }

    @Test
    fun repo04_spawnIdempotencyAndConcurrency_parallelCallsProduceZeroDuplicates() = runBlocking {
        repo.insertExpenseDirectCents(
            description = "Condomínio",
            invoiceName = null,
            amountCents = 45000L,
            categoryId = expCatId,
            paymentMethod = "boleto",
            date = dateMillis(2026, 11, 5),
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            isFixed = true
        )
        repo.insertIncomeDirectCents(
            description = "Aluguel Recebido",
            amountCents = 120000L,
            date = dateMillis(2026, 11, 5),
            category = "other",
            frequency = "monthly",
            isRecurring = true,
            notes = null
        )

        // 12 execuções paralelas alternando meses (simula navegação + ViewModel + sync simultâneos)
        coroutineScope {
            (1..12).map { idx ->
                async {
                    val target = if (idx % 2 == 0) "2026-12" else "2027-01"
                    repo.spawnRecurringsForMonth(target)
                }
            }.awaitAll()
        }
        // Mais chamadas sequenciais
        repeat(3) {
            repo.spawnRecurringsForMonth("2026-12")
            repo.spawnRecurringsForMonth("2027-01")
        }

        val expenses = inMemoryDb.expenseDao().getAllExpenses().first()
        val incomes = inMemoryDb.incomeDao().getAllIncomes().first()

        assertEquals(1, expenses.count { it.month == "2026-11" })
        assertEquals(1, expenses.count { it.month == "2026-12" })
        assertEquals(1, expenses.count { it.month == "2027-01" })
        assertEquals(1, incomes.count { it.month == "2026-11" })
        assertEquals(1, incomes.count { it.month == "2026-12" })
        assertEquals(1, incomes.count { it.month == "2027-01" })

        assertTrue(expenses.all { it.effectiveCents == 45000L })
        assertTrue(incomes.all { it.effectiveCents == 120000L })
        // Todos syncUuids únicos
        assertEquals(3, expenses.map { it.syncUuid }.toSet().size)
        assertEquals(3, incomes.map { it.syncUuid }.toSet().size)
    }

    @Test
    fun repo05_splitsAndCasAtomicity_settledFutureBlocksWholeBatch_andValidSplitCreatesDistinctSiblingUuids() = runBlocking {
        val initialParticipants = ExpenseSplitCalculator.buildEqualSplit(
            expenseId = 0L,
            totalCents = 10000L,
            participantNames = listOf("Você", "Poli"),
            payerIndex = 0
        )
        repo.insertExpenseDirectCents(
            description = "Streaming Família",
            invoiceName = null,
            amountCents = 10000L,
            categoryId = expCatId,
            paymentMethod = "pix_debit",
            date = dateMillis(2026, 11, 10),
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null,
            isFixed = true,
            paidByName = "Você",
            splitParticipants = initialParticipants
        )
        repo.spawnRecurringsForMonth("2026-12")
        repo.spawnRecurringsForMonth("2027-01")

        val dec = inMemoryDb.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
        val jan = inMemoryDb.expenseDao().getAllExpenses().first().single { it.month == "2027-01" }

        // Propaga split válido em dez+jan (ambos sem quitação) e garante syncUuids distintos
        val newSplit200 = ExpenseSplitCalculator.buildEqualSplit(
            expenseId = dec.id,
            totalCents = 20000L,
            participantNames = listOf("Você", "Poli"),
            payerIndex = 0
        )
        val decVer1 = repo.getExpenseVersioned(dec.id)!!
        val propagateOk = repo.updateExpenseUnified(
            id = dec.id,
            expectedToken = decVer1.token,
            description = "Streaming Família",
            categoryId = expCatId,
            date = dec.date,
            notes = null,
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 20000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = newSplit200,
            recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
            isFixed = true
        )
        assertTrue(propagateOk is UpdateResult.Success)
        val decSplits = inMemoryDb.expenseSplitDao().getParticipantsForExpenseOnce(dec.id)
        val janSplits = inMemoryDb.expenseSplitDao().getParticipantsForExpenseOnce(jan.id)
        assertEquals(2, decSplits.size)
        assertEquals(2, janSplits.size)
        assertEquals(10000L, decSplits.first { it.participantName == "Poli" }.amountCents)
        assertEquals(10000L, janSplits.first { it.participantName == "Poli" }.amountCents)
        assertTrue(decSplits.map { it.syncUuid }.intersect(janSplits.map { it.syncUuid }.toSet()).isEmpty())

        // Testa rollback atômico por conflito CAS no irmão futuro (jan)
        val decVer2 = repo.getExpenseVersioned(dec.id)!!
        val staleJanToken = ExpectedRevisionToken.Exact("stale-token-jan")
        val conflictRes = repo.updateExpenseUnified(
            id = dec.id,
            expectedToken = decVer2.token,
            description = "Streaming Alterado Conflitante",
            categoryId = expCatId,
            date = dec.date,
            notes = null,
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 25000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = ExpenseSplitCalculator.buildEqualSplit(
                expenseId = dec.id,
                totalCents = 25000L,
                participantNames = listOf("Você", "Poli"),
                payerIndex = 0
            ),
            recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
            expectedSiblingTokens = mapOf(jan.id to staleJanToken)
        )
        assertTrue(conflictRes is UpdateResult.ConcurrencyConflict)
        // Dezembro NÃO pode ter sido parcialmente gravado!
        assertEquals(20000L, inMemoryDb.expenseDao().getExpenseById(dec.id)!!.effectiveCents)
        assertEquals("Streaming Família", inMemoryDb.expenseDao().getExpenseById(dec.id)!!.description)

        // Agora quita a cota de Poli em Janeiro e tenta alterar valor com THIS_AND_FUTURE a partir de Dezembro
        val poliJan = janSplits.first { it.participantName == "Poli" }
        repo.setSplitParticipantSettled(poliJan.id, settled = true)

        val decVer3 = repo.getExpenseVersioned(dec.id)!!
        val settledBlockedRes = repo.updateExpenseUnified(
            id = dec.id,
            expectedToken = decVer3.token,
            description = "Streaming Bloqueado",
            categoryId = expCatId,
            date = dec.date,
            notes = null,
            invoiceName = null,
            isRecurring = true,
            recurrenceFrequency = "monthly",
            amountCents = 30000L,
            paymentMethod = "pix_debit",
            creditCardId = null,
            splitParticipants = ExpenseSplitCalculator.buildEqualSplit(
                expenseId = dec.id,
                totalCents = 30000L,
                participantNames = listOf("Você", "Poli"),
                payerIndex = 0
            ),
            recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE
        )
        assertTrue(settledBlockedRes is UpdateResult.ValidationError)
        // Atomicidade total: nem dezembro nem janeiro sofreram alteração!
        assertEquals(20000L, inMemoryDb.expenseDao().getExpenseById(dec.id)!!.effectiveCents)
        assertEquals(20000L, inMemoryDb.expenseDao().getExpenseById(jan.id)!!.effectiveCents)
        assertEquals("Streaming Família", inMemoryDb.expenseDao().getExpenseById(dec.id)!!.description)
    }

    @Test
    fun repo06_incomeRecurrenceParity_thisAndFuture_and_onlyThis() = runBlocking {
        repo.insertIncomeDirectCents(
            description = "Salário Mensal",
            amountCents = 500000L,
            date = dateMillis(2026, 11, 5),
            category = "salary",
            frequency = "monthly",
            isRecurring = true,
            notes = null
        )
        repo.spawnRecurringsForMonth("2026-12")
        repo.spawnRecurringsForMonth("2027-01")

        val dec = inMemoryDb.incomeDao().getAllIncomes().first().single { it.month == "2026-12" }
        val decVer1 = repo.getIncomeVersioned(dec.id)!!

        // 1. ONLY_THIS em dezembro (13º / bônus em dez) -> só dezembro muda
        val onlyThisRes = repo.updateIncomeUnified(
            id = dec.id,
            expectedToken = decVer1.token,
            description = "Salário + Bônus Dez",
            categoryId = dec.categoryId,
            category = dec.category,
            date = dec.date,
            notes = "Bônus",
            isRecurring = true,
            frequency = "monthly",
            amountCents = 750000L,
            recurrenceScope = RecurrenceEditScope.ONLY_THIS
        )
        assertTrue(onlyThisRes is UpdateResult.Success)
        val afterOnlyThis = inMemoryDb.incomeDao().getAllIncomes().first()
        assertEquals(500000L, afterOnlyThis.single { it.month == "2026-11" }.effectiveCents)
        assertEquals(750000L, afterOnlyThis.single { it.month == "2026-12" }.effectiveCents)
        assertEquals(500000L, afterOnlyThis.single { it.month == "2027-01" }.effectiveCents)

        // 2. THIS_AND_FUTURE em dezembro -> atualiza dezembro + janeiro e propaga para fevereiro
        val decVer2 = repo.getIncomeVersioned(dec.id)!!
        val futureRes = repo.updateIncomeUnified(
            id = dec.id,
            expectedToken = decVer2.token,
            description = "Salário Reajustado",
            categoryId = dec.categoryId,
            category = dec.category,
            date = dec.date,
            notes = null,
            isRecurring = true,
            frequency = "monthly",
            amountCents = 600000L,
            recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE
        )
        assertTrue(futureRes is UpdateResult.Success)
        repo.spawnRecurringsForMonth("2027-02")

        val afterFuture = inMemoryDb.incomeDao().getAllIncomes().first()
        assertEquals(1, afterFuture.count { it.month == "2027-01" })
        assertEquals(1, afterFuture.count { it.month == "2027-02" })
        assertEquals(500000L, afterFuture.single { it.month == "2026-11" }.effectiveCents)
        assertEquals(600000L, afterFuture.single { it.month == "2026-12" }.effectiveCents)
        assertEquals(600000L, afterFuture.single { it.month == "2027-01" }.effectiveCents)
        assertEquals(600000L, afterFuture.single { it.month == "2027-02" }.effectiveCents)
    }

    // =========================================================================
    // VIEWMODEL + STATEFLOW — CENÁRIOS 7 A 8
    // =========================================================================

    private suspend fun <T> runOnMainAndAwait(timeoutMs: Long = 10_000L, block: suspend () -> T): T {
        val deferred = CompletableDeferred<T>()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            try {
                deferred.complete(block())
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
        waitUntilCondition(timeoutMs = timeoutMs) { deferred.isCompleted }
        return deferred.await()
    }

    @Test
    fun vm07_viewModelEndToEnd_decemberToJanuaryNavigation_andThisAndFuture_updatesUnifiedTransactionsAndNeverDuplicates() = runBlocking {
        val (singletonDb, catExpId, _) = setupFreshSingletonForViewModel()
        val vm = FinanceViewModel(app)

        vm.setMonth("2026-11")
        val createRes = runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Plano de Saúde",
                invoiceName = null,
                amountCents = 42000L,
                categoryId = catExpId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 20),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true,
                recurrenceFrequency = "monthly"
            )
        }
        assertTrue(createRes.isSuccess)

        // Navega para dezembro e janeiro (como o usuário faz na UI)
        vm.setMonth("2026-12")
        waitUntilCondition {
            singletonDb.expenseDao().getAllExpenses().first().any { it.month == "2026-12" }
        }
        vm.setMonth("2027-01")
        waitUntilCondition {
            singletonDb.expenseDao().getAllExpenses().first().any { it.month == "2027-01" }
        }
        vm.setMonth("2026-12")

        val decExp = singletonDb.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
        val decToken = runOnMainAndAwait { vm.getExpenseVersioned(decExp.id)!!.token }

        val editRes = runOnMainAndAwait {
            vm.updateExpenseSecure(
                expense = decExp.copy(
                    description = "Plano de Saúde Copart",
                    amountCents = 49500L,
                    amount = 495.0
                ),
                expectedToken = decToken,
                hasReminder = false,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE
            )
        }
        assertTrue(editRes is UpdateResult.Success)

        // Navega entre meses repetidamente para garantir zero duplicação
        vm.setMonth("2027-01")
        vm.setMonth("2026-12")
        vm.setMonth("2027-01")
        waitUntilCondition {
            vm.filteredExpenses.first().size == 1 &&
                vm.filteredExpenses.first().single().effectiveCents == 49500L &&
                vm.executiveSummary.first().let { it.yearMonth == "2027-01" && it.expenseCents == 49500L }
        }

        val all = singletonDb.expenseDao().getAllExpenses().first()
        assertEquals(1, all.count { it.month == "2026-11" })
        assertEquals(1, all.count { it.month == "2026-12" })
        assertEquals(1, all.count { it.month == "2027-01" })
        assertEquals(42000L, all.single { it.month == "2026-11" }.effectiveCents)
        assertEquals(49500L, all.single { it.month == "2026-12" }.effectiveCents)
        assertEquals(49500L, all.single { it.month == "2027-01" }.effectiveCents)
        assertEquals(49500L, vm.executiveSummary.first().expenseCents)
    }

    @Test
    fun vm08_viewModelUpdateExpenseWithReminderAndUpdateIncome_forwardRecurrenceScopeProperly() = runBlocking {
        val (singletonDb, catExpId, catIncId) = setupFreshSingletonForViewModel()
        val vm = FinanceViewModel(app)

        vm.setMonth("2026-11")
        val expCreateRes = runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Mensalidade Escola",
                invoiceName = null,
                amountCents = 80000L,
                categoryId = catExpId,
                paymentMethod = "boleto",
                date = dateMillis(2026, 11, 8),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true
            )
        }
        assertTrue(expCreateRes.isSuccess)
        val incCreateRes = runOnMainAndAwait {
            vm.addIncomeCentsSecure(
                description = "Freelance Fixo",
                amountCents = 200000L,
                date = dateMillis(2026, 11, 8),
                category = "freelance",
                frequency = "monthly",
                isRecurring = true,
                notes = null,
                categoryId = catIncId
            )
        }
        assertTrue(incCreateRes.isSuccess)

        vm.setMonth("2026-12")
        waitUntilCondition { singletonDb.expenseDao().getAllExpenses().first().any { it.month == "2026-12" } }
        vm.setMonth("2027-01")
        waitUntilCondition {
            singletonDb.expenseDao().getAllExpenses().first().any { it.month == "2027-01" } &&
                singletonDb.incomeDao().getAllIncomes().first().any { it.month == "2027-01" }
        }

        val decExp = singletonDb.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
        val expVer = runOnMainAndAwait { vm.getExpenseVersioned(decExp.id)!! }
        val expCallback = CompletableDeferred<UpdateResult<Expense>>()
        vm.updateExpenseWithReminder(
            expense = decExp.copy(amountCents = 92000L, amount = 920.0),
            expectedToken = expVer.token,
            hasReminder = false,
            recurrenceScope = RecurrenceEditScope.ONLY_THIS
        ) { expCallback.complete(it) }

        waitUntilCondition { expCallback.isCompleted }
        val expResult = expCallback.await()
        assertTrue(expResult is UpdateResult.Success)

        val decInc = singletonDb.incomeDao().getAllIncomes().first().single { it.month == "2026-12" }
        val incVer = runOnMainAndAwait { vm.getIncomeVersioned(decInc.id)!! }
        val incCallback = CompletableDeferred<UpdateResult<Income>>()
        vm.updateIncome(
            income = decInc.copy(amountCents = 230000L, amount = 2300.0),
            expectedToken = incVer.token,
            recurrenceScope = RecurrenceEditScope.ONLY_THIS
        ) { incCallback.complete(it) }

        waitUntilCondition { incCallback.isCompleted }
        val incResult = incCallback.await()
        assertTrue(incResult is UpdateResult.Success)

        // ONLY_THIS via callbacks não pode ter contaminado Janeiro!
        val janExp = singletonDb.expenseDao().getAllExpenses().first().single { it.month == "2027-01" }
        val janInc = singletonDb.incomeDao().getAllIncomes().first().single { it.month == "2027-01" }
        assertEquals(80000L, janExp.effectiveCents)
        assertEquals(200000L, janInc.effectiveCents)
    }
}
