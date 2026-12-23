package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.DatabaseBackupManager
import com.example.database.Expense
import com.example.database.ExpenseSplitParticipant
import com.example.database.ExpectedRevisionToken
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.FixedClassificationFilter
import com.example.database.Income
import com.example.database.LinkedAliasesPayload
import com.example.database.RecurrenceEditScope
import com.example.database.RecurrenceRuleStatus
import com.example.database.RecurringRuleKind
import com.example.database.SyncEntityType
import com.example.database.UnifiedTransactionItem
import com.example.database.UpdateResult
import com.example.database.effectiveCents
import com.example.domain.FinancialAnalyticsEngine
import com.example.ui.settings.RecurringManagementSectionCard
import com.example.ui.settings.RecurringRuleDetailsDialog
import com.example.ui.settings.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.transactions.TransactionsScreen
import com.example.ui.transactions.TransactionsScreenOrganizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.Calendar
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote048RecurringManagementAndOrganizationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context
    private val createdDbFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
    }

    @After
    fun tearDown(): Unit = runBlocking {
        createdDbFiles.forEach { file ->
            file.delete()
            File("${file.absolutePath}-wal").delete()
            File("${file.absolutePath}-shm").delete()
        }
        createdDbFiles.clear()

        val singletonDb = AppDatabase.getDatabase(context)
        singletonDb.expenseDao().deleteAllExpenses()
        singletonDb.incomeDao().deleteAllIncomes()
        singletonDb.creditCardDao().deleteAllCreditCards()
        singletonDb.categoryDao().deleteAllCategories()
        singletonDb.syncMetadataDao().deleteAllRevisions()
        singletonDb.syncMetadataDao().deleteAllTombstones()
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

    private fun openPhysicalDb(name: String, resetFile: Boolean = false): AppDatabase {
        val dbFile = context.getDatabasePath(name)
        dbFile.parentFile?.mkdirs()
        if (resetFile) {
            dbFile.delete()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
        }
        if (dbFile !in createdDbFiles) createdDbFiles.add(dbFile)
        return Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10
            )
            .allowMainThreadQueries()
            .build()
    }

    private suspend fun setupFreshSingletonForViewModel(month: String = "2026-11"): Triple<AppDatabase, Long, Long> {
        val singletonDb = AppDatabase.getDatabase(context)
        singletonDb.expenseDao().deleteAllExpenses()
        singletonDb.incomeDao().deleteAllIncomes()
        singletonDb.creditCardDao().deleteAllCreditCards()
        singletonDb.categoryDao().deleteAllCategories()
        singletonDb.syncMetadataDao().deleteAllRevisions()
        singletonDb.syncMetadataDao().deleteAllTombstones()
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putString("current_month", month)
            .commit()

        val catExpId = singletonDb.categoryDao().insertCategory(
            Category(name = "Moradia", icon = "🏠", color = "#5E35B1", type = "expense")
        )
        val catIncId = singletonDb.categoryDao().insertCategory(
            Category(name = "Salário", icon = "💼", color = "#2E7D32", type = "income")
        )
        return Triple(singletonDb, catExpId, catIncId)
    }

    private suspend fun <T> awaitFlow(
        flow: kotlinx.coroutines.flow.StateFlow<T>,
        timeoutMs: Long = 5_000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            flow.collect {}
        }
        try {
            val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadlineNanos) {
                ShadowLooper.idleMainLooper()
                val current = flow.value
                if (predicate(current)) return current
                delay(25)
            }
            ShadowLooper.idleMainLooper()
            val finalValue = flow.value
            assertTrue("Condição assíncrona não foi satisfeita em ${timeoutMs}ms (valor=$finalValue)", predicate(finalValue))
            return finalValue
        } finally {
            collectorJob.cancel()
        }
    }

    private suspend fun <T> runOnMainAndAwait(block: suspend () -> T): T {
        val deferred = CompletableDeferred<T>()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                deferred.complete(block())
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
        val deadline = System.nanoTime() + 10_000L * 1_000_000L
        while (!deferred.isCompleted && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            delay(15)
        }
        ShadowLooper.idleMainLooper()
        return deferred.await()
    }

    // =========================================================================
    // PARTE A — ORGANIZAÇÃO DAS MOVIMENTAÇÕES (Testes 1 a 5)
    // =========================================================================

    @Test
    fun teste01_novaDespesaRecorrenteSemIsFixed_vaiParaSecaoFixasERecorrentesNoFinal() = runBlocking {
        val db = openPhysicalDb("lote048_t01.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Assinaturas", icon = "📺", color = "#1E88E5", type = "expense"))

            val recId = repo.insertExpenseDirectCents(
                description = "Streaming 4K",
                invoiceName = null,
                amountCents = 5590L,
                categoryId = catId,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 11, 28), // data mais recente que a compra comum!
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = false // simula criação via TransactionFormSheet sem marcar chip "Fixa"
            )
            val commonId = repo.insertExpenseDirectCents(
                description = "Supermercado",
                invoiceName = null,
                amountCents = 14250L,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 10),
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                isFixed = false
            )

            val all = repo.allExpenses.first()
            val organized = TransactionsScreenOrganizer.organize(all.map { UnifiedTransactionItem.ExpenseEntry(it) })

            assertEquals(1, organized.totalNonFixedCount)
            assertEquals(1, organized.totalFixedCount)
            assertEquals(commonId, (organized.sortedNonFixed.single() as UnifiedTransactionItem.ExpenseEntry).expense.id)
            assertEquals(recId, (organized.sortedFixed.single() as UnifiedTransactionItem.ExpenseEntry).expense.id)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste02_despesaComumEditadaParaRecorrente_moveAutomaticamenteParaGrupoB() = runBlocking {
        val db = openPhysicalDb("lote048_t02.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Serviços", icon = "🔧", color = "#00897B", type = "expense"))

            val expId = repo.insertExpenseDirectCents(
                description = "Academia Bairro",
                invoiceName = null,
                amountCents = 11900L,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 12),
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                isFixed = false
            )

            var current = repo.getExpenseVersioned(expId)!!
            var organized = TransactionsScreenOrganizer.organize(listOf(UnifiedTransactionItem.ExpenseEntry(current.data)))
            assertEquals(1, organized.totalNonFixedCount)
            assertEquals(0, organized.totalFixedCount)

            val editRes = repo.updateExpenseUnified(
                id = expId,
                expectedToken = current.token,
                description = current.data.description,
                categoryId = catId,
                date = current.data.date,
                notes = null,
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 11900L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                isFixed = false
            )
            assertTrue(editRes is UpdateResult.Success)

            current = repo.getExpenseVersioned(expId)!!
            organized = TransactionsScreenOrganizer.organize(listOf(UnifiedTransactionItem.ExpenseEntry(current.data)))
            assertEquals(0, organized.totalNonFixedCount)
            assertEquals(1, organized.totalFixedCount)

            // Reverter para comum volta ao Grupo A
            val revertRes = repo.updateExpenseUnified(
                id = expId,
                expectedToken = current.token,
                description = current.data.description,
                categoryId = catId,
                date = current.data.date,
                notes = null,
                invoiceName = null,
                isRecurring = false,
                recurrenceFrequency = "monthly",
                amountCents = 11900L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                isFixed = false
            )
            assertTrue(revertRes is UpdateResult.Success)
            current = repo.getExpenseVersioned(expId)!!
            organized = TransactionsScreenOrganizer.organize(listOf(UnifiedTransactionItem.ExpenseEntry(current.data)))
            assertEquals(1, organized.totalNonFixedCount)
            assertEquals(0, organized.totalFixedCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste03_registroLegadoIsRecurringTrueIsFixedFalse_organizadoEmGrupoB_semMutarBanco() = runBlocking {
        val db = openPhysicalDb("lote048_t03.db", resetFile = true)
        try {
            val catId = db.categoryDao().insertCategory(Category(name = "Casa", icon = "🏠", color = "#6D4C41", type = "expense"))
            val legacyRecurringId = db.expenseDao().insertExpense(
                Expense(
                    description = "Internet Legada",
                    amount = 99.90,
                    amountCents = 9990L,
                    categoryId = catId,
                    paymentMethod = "boleto",
                    date = dateMillis(2026, 11, 5),
                    month = "2026-11",
                    isRecurring = true,
                    isFixed = false,
                    isInstallment = false
                )
            )
            val installmentRecurringId = db.expenseDao().insertExpense(
                Expense(
                    description = "Notebook 1/6",
                    amount = 500.0,
                    amountCents = 50000L,
                    categoryId = catId,
                    paymentMethod = "credit_card",
                    date = dateMillis(2026, 11, 4),
                    month = "2026-11",
                    isRecurring = true,
                    isFixed = false,
                    isInstallment = true,
                    currentInstallment = 1,
                    totalInstallments = 6
                )
            )

            val list = db.expenseDao().getAllExpenses().first()
            val organized = TransactionsScreenOrganizer.organize(list.map { UnifiedTransactionItem.ExpenseEntry(it) })

            assertEquals(listOf(legacyRecurringId), organized.sortedFixed.map { (it as UnifiedTransactionItem.ExpenseEntry).expense.id })
            assertEquals(listOf(installmentRecurringId), organized.sortedNonFixed.map { (it as UnifiedTransactionItem.ExpenseEntry).expense.id })
            // Valor persistido no banco permanece inalterado (sem mutação em massa de isFixed)
            assertFalse(db.expenseDao().getExpenseById(legacyRecurringId)!!.isFixed)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste04_ordenacaoDecrescentePorData_preservadaEmAmbosOsGrupos() = runBlocking {
        val db = openPhysicalDb("lote048_t04.db", resetFile = true)
        try {
            val catId = db.categoryDao().insertCategory(Category(name = "Geral", icon = "💰", color = "#3949AB", type = "expense"))
            val commonOld = Expense(id = 1, description = "Comum Dia 02", amount = 10.0, amountCents = 1000L, categoryId = catId, paymentMethod = "pix_debit", date = dateMillis(2026, 11, 2), month = "2026-11")
            val commonNew = Expense(id = 2, description = "Comum Dia 20", amount = 20.0, amountCents = 2000L, categoryId = catId, paymentMethod = "pix_debit", date = dateMillis(2026, 11, 20), month = "2026-11")
            val fixedOld = Expense(id = 3, description = "Fixa Dia 05", amount = 100.0, amountCents = 10000L, categoryId = catId, paymentMethod = "boleto", date = dateMillis(2026, 11, 5), month = "2026-11", isFixed = true)
            val recMid = Expense(id = 4, description = "Recorrente Dia 15", amount = 50.0, amountCents = 5000L, categoryId = catId, paymentMethod = "credit_card", date = dateMillis(2026, 11, 15), month = "2026-11", isRecurring = true, isFixed = false)
            val fixedNewest = Expense(id = 5, description = "Recorrente Dia 25", amount = 75.0, amountCents = 7500L, categoryId = catId, paymentMethod = "pix_debit", date = dateMillis(2026, 11, 25), month = "2026-11", isRecurring = true, isFixed = true)

            val organized = TransactionsScreenOrganizer.organize(
                listOf(commonOld, fixedOld, commonNew, recMid, fixedNewest).map { UnifiedTransactionItem.ExpenseEntry(it) }
            )

            assertEquals(listOf(2L, 1L), organized.sortedNonFixed.map { (it as UnifiedTransactionItem.ExpenseEntry).expense.id })
            assertEquals(listOf(5L, 4L, 3L), organized.sortedFixed.map { (it as UnifiedTransactionItem.ExpenseEntry).expense.id })
        } finally {
            db.close()
        }
    }

    @Test
    fun teste05_totaisFiltrosECompetencia_inalteradosComOrganizacao() = runBlocking {
        val (db, catExpId, _) = setupFreshSingletonForViewModel("2026-11")
        val vm = FinanceViewModel(app)
        try {
            runOnMainAndAwait {
                vm.addExpenseCentsSecure(
                    description = "Plano Saúde",
                    invoiceName = null,
                    amountCents = 42000L,
                    categoryId = catExpId,
                    paymentMethod = "boleto",
                    date = dateMillis(2026, 11, 15),
                    isRecurring = true,
                    isInstallment = false,
                    totalInstallments = null,
                    isFixed = false
                )
                vm.addExpenseCentsSecure(
                    description = "Farmácia",
                    invoiceName = null,
                    amountCents = 8000L,
                    categoryId = catExpId,
                    paymentMethod = "pix_debit",
                    date = dateMillis(2026, 11, 16),
                    isRecurring = false,
                    isInstallment = false,
                    totalInstallments = null,
                    isFixed = false
                )
            }
            val allList = awaitFlow(vm.filteredExpenses) { it.size == 2 }

            // Sem filtro de classificação: totais somam 500,00 e competência 2026-11 intacta
            assertEquals(50000L, allList.sumOf { it.effectiveCents })
            assertTrue(allList.all { it.month == "2026-11" })

            // ONLY_FIXED inclui a despesa recorrente mesmo com isFixed=false
            runOnMainAndAwait { vm.setFixedClassificationFilter(FixedClassificationFilter.ONLY_FIXED) }
            val onlyFixedList = awaitFlow(vm.filteredExpenses) { it.size == 1 && it.single().description == "Plano Saúde" }
            assertEquals("Plano Saúde", onlyFixedList.single().description)
            assertFalse(db.expenseDao().getAllExpenses().first().first { it.description == "Plano Saúde" }.isFixed)

            // ONLY_NON_FIXED mostra apenas a despesa comum
            runOnMainAndAwait { vm.setFixedClassificationFilter(FixedClassificationFilter.ONLY_NON_FIXED) }
            val onlyCommonList = awaitFlow(vm.filteredExpenses) { it.size == 1 && it.single().description == "Farmácia" }
            assertEquals("Farmácia", onlyCommonList.single().description)
        } finally {
            db.expenseDao().deleteAllExpenses()
        }
    }

    // =========================================================================
    // PARTE B — GESTÃO COMPLETA DE RECORRÊNCIAS (Testes 6 a 14)
    // =========================================================================

    @Test
    fun teste06_ajustesExibeSecoesAtivasEPausadasParaDespesasEReceitas() = runBlocking {
        val (_, catExpId, catIncId) = setupFreshSingletonForViewModel("2026-11")
        val vm = FinanceViewModel(app)

        val expActiveId = runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Aluguel Apartamento",
                invoiceName = null,
                amountCents = 220000L,
                categoryId = catExpId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 5),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            ).getOrThrow()
        }
        val expPausedId = runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Curso Idiomas",
                invoiceName = null,
                amountCents = 35000L,
                categoryId = catExpId,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 11, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            ).getOrThrow()
        }
        val incActiveId = runOnMainAndAwait {
            vm.addIncomeCentsSecure(
                description = "Salário Mensal",
                amountCents = 650000L,
                date = dateMillis(2026, 11, 5),
                category = "salary",
                frequency = "monthly",
                isRecurring = true,
                notes = null,
                categoryId = catIncId
            ).getOrThrow()
        }

        val initialActives = awaitFlow(vm.activeRecurringRules) { it.size == 3 }
        val toPause = initialActives.first { it.kind == RecurringRuleKind.EXPENSE && it.masterId == expPausedId }
        val pauseRes = runOnMainAndAwait { vm.pauseRecurringRuleSecure(toPause) }
        assertTrue(pauseRes is UpdateResult.Success)

        val remainingActives = awaitFlow(vm.activeRecurringRules) { it.size == 2 }
        val pausedAfter = awaitFlow(vm.pausedRecurringRules) { it.size == 1 }
        assertTrue(remainingActives.any { it.masterId == expActiveId && it.kind == RecurringRuleKind.EXPENSE })
        assertTrue(remainingActives.any { it.masterId == incActiveId && it.kind == RecurringRuleKind.INCOME })
        assertEquals(expPausedId, pausedAfter.single().masterId)
    }

    @Test
    fun teste07_editarRegraRecorrente_thisAndFutureVsOnlyThis_comCasEPreservacaoDeIrmaos() = runBlocking {
        val db = openPhysicalDb("lote048_t07.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Educação", icon = "📚", color = "#7B1FA2", type = "expense"))
            val masterId = repo.insertExpenseDirectCents(
                description = "Faculdade",
                invoiceName = null,
                amountCents = 90000L,
                categoryId = catId,
                paymentMethod = "boleto",
                date = dateMillis(2026, 10, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )
            repo.spawnRecurringsForMonth("2026-11")
            repo.spawnRecurringsForMonth("2026-12")

            val novItem = db.expenseDao().getAllExpenses().first().first { it.month == "2026-11" }
            val novSnap = repo.getExpenseEditSnapshot(novItem.id)!!

            // Edição THIS_AND_FUTURE em nov atualiza nov e dez, mas preserva out
            val resFuture = repo.updateExpenseUnified(
                id = novItem.id,
                expectedToken = novSnap.first.token,
                description = "Faculdade Reajustada",
                categoryId = catId,
                date = novItem.date,
                notes = null,
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 98000L,
                paymentMethod = "boleto",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                expectedSiblingTokens = novSnap.second
            )
            assertTrue(resFuture is UpdateResult.Success)
            assertEquals(90000L, db.expenseDao().getExpenseById(masterId)!!.effectiveCents)
            val decAfterFuture = db.expenseDao().getAllExpenses().first().first { it.month == "2026-12" }
            assertEquals(98000L, decAfterFuture.effectiveCents)
            assertEquals("Faculdade Reajustada", decAfterFuture.description)

            // Edição ONLY_THIS em dez não altera template de jan
            val decSnap = repo.getExpenseEditSnapshot(decAfterFuture.id)!!
            val resOnly = repo.updateExpenseUnified(
                id = decAfterFuture.id,
                expectedToken = decSnap.first.token,
                description = "Faculdade Desconto Dezembro",
                categoryId = catId,
                date = decAfterFuture.date,
                notes = null,
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 50000L,
                paymentMethod = "boleto",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                expectedSiblingTokens = decSnap.second
            )
            assertTrue(resOnly is UpdateResult.Success)

            repo.spawnRecurringsForMonth("2027-01")
            val janItem = db.expenseDao().getAllExpenses().first().first { it.month == "2027-01" }
            assertEquals(98000L, janItem.effectiveCents)
            assertEquals("Faculdade Reajustada", janItem.description)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste08_pausarRegra_interrompeNovasGeracoesEPreservaHistorico() = runBlocking {
        val db = openPhysicalDb("lote048_t08.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Streaming", icon = "🎬", color = "#E53935", type = "expense"))
            val masterExpId = repo.insertExpenseDirectCents(
                description = "Cinema Club",
                invoiceName = null,
                amountCents = 4990L,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )
            val masterIncId = repo.insertIncomeDirectCents(
                description = "Mesada Fixa",
                amountCents = 150000L,
                date = dateMillis(2026, 11, 10),
                category = "other",
                frequency = "monthly",
                isRecurring = true,
                notes = null
            )
            repo.spawnRecurringsForMonth("2026-12")

            val expOverview = repo.getAllRecurringExpenseRules().single { it.masterId == masterExpId }
            val incOverview = repo.getAllRecurringIncomeRules().single { it.masterId == masterIncId }

            assertTrue(repo.pauseRecurringExpenseRule(masterExpId, expOverview.expectedMasterToken) is UpdateResult.Success)
            assertTrue(repo.pauseRecurringIncomeRule(masterIncId, incOverview.expectedMasterToken) is UpdateResult.Success)

            // Avançar para meses seguintes NÃO gera novas ocorrências
            repo.spawnRecurringsForMonth("2027-01")
            repo.spawnRecurringsForMonth("2027-02")

            val allExpenses = db.expenseDao().getAllExpenses().first()
            val allIncomes = db.incomeDao().getAllIncomes().first()
            assertEquals(listOf("2026-11", "2026-12"), allExpenses.map { it.month }.sorted())
            assertEquals(listOf("2026-11", "2026-12"), allIncomes.map { it.month }.sorted())

            // Projeções futuras param de projetar meses não materializados das regras pausadas
            val (inactiveExp, inactiveInc) = repo.getInactiveRecurringMasterUuids()
            val projections = FinancialAnalyticsEngine.buildFutureProjections(
                fromMonth = "2026-12",
                horizonMonths = 3,
                allExpenses = allExpenses,
                allIncomes = allIncomes,
                inactiveRecurringMasterExpenseUuids = inactiveExp,
                inactiveRecurringMasterIncomeUuids = inactiveInc
            )
            assertTrue(projections.all { it.recurringExpensesCents == 0L })
            assertTrue(projections.all { it.projectedIncomeCents == 0L })
        } finally {
            db.close()
        }
    }

    @Test
    fun teste09_reativarRegra_retomaSemRetroativosESemDuplicidade() = runBlocking {
        val db = openPhysicalDb("lote048_t09.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Saúde", icon = "💊", color = "#43A047", type = "expense"))
            val masterExpId = repo.insertExpenseDirectCents(
                description = "Pilates",
                invoiceName = null,
                amountCents = 28000L,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )
            repo.spawnRecurringsForMonth("2026-12")

            // Pausa em dezembro
            val expOverview = repo.getAllRecurringExpenseRules().single { it.masterId == masterExpId }
            val pausedRes = repo.pauseRecurringExpenseRule(masterExpId, expOverview.expectedMasterToken)
            assertTrue(pausedRes is UpdateResult.Success)
            val pausedToken = (pausedRes as UpdateResult.Success).data.expectedMasterToken

            // Janeiro e Fevereiro passam pausados
            repo.spawnRecurringsForMonth("2027-01")
            repo.spawnRecurringsForMonth("2027-02")
            assertEquals(2, db.expenseDao().getAllExpenses().first().size)

            // Usuário reativa em 15/03/2027 (note que dia 10/03 já passou, então próximo ciclo elegível é 10/04/2027!)
            val resumeNow = dateMillis(2027, 3, 15)
            val resumeRes = repo.resumeRecurringExpenseRule(masterExpId, pausedToken, referenceNowMillis = resumeNow)
            assertTrue(resumeRes is UpdateResult.Success)
            val resumedOverview = (resumeRes as UpdateResult.Success).data
            assertEquals(RecurrenceRuleStatus.ACTIVE, resumedOverview.status)
            assertEquals("2027-04", resumedOverview.nextExpectedMonth)

            // Tentativa de gerar jan, fev, mar não cria retroativos; abril cria exatamente 1 vez
            repo.spawnRecurringsForMonth("2027-01")
            repo.spawnRecurringsForMonth("2027-02")
            repo.spawnRecurringsForMonth("2027-03")
            repo.spawnRecurringsForMonth("2027-04")
            repo.spawnRecurringsForMonth("2027-04") // repetição idempotente sem duplicidade

            val months = db.expenseDao().getAllExpenses().first().map { it.month }.sorted()
            assertEquals(listOf("2026-11", "2026-12", "2027-04"), months)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste10_excluirRegra_desativaSemCascataEPreservaHistorico() = runBlocking {
        val db = openPhysicalDb("lote048_t10.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Clube", icon = "🏊", color = "#039BE5", type = "expense"))
            val masterExpId = repo.insertExpenseDirectCents(
                description = "Clube Social",
                invoiceName = null,
                amountCents = 19500L,
                categoryId = catId,
                paymentMethod = "boleto",
                date = dateMillis(2026, 11, 8),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )
            val masterIncId = repo.insertIncomeDirectCents(
                description = "Consultoria Fixa",
                amountCents = 240000L,
                date = dateMillis(2026, 11, 8),
                category = "freelance",
                frequency = "monthly",
                isRecurring = true,
                notes = null
            )
            repo.spawnRecurringsForMonth("2026-12")

            val expRule = repo.getAllRecurringExpenseRules().single()
            val incRule = repo.getAllRecurringIncomeRules().single()

            assertTrue(repo.deleteRecurringExpenseRule(masterExpId, expRule.expectedMasterToken) is UpdateResult.Success)
            assertTrue(repo.deleteRecurringIncomeRule(masterIncId, incRule.expectedMasterToken) is UpdateResult.Success)

            // Regras desaparecem da lista de gestão e das listas ativas
            assertTrue(repo.getAllRecurringExpenseRules().isEmpty())
            assertTrue(repo.getAllRecurringIncomeRules().isEmpty())
            assertTrue(repo.getAllMasterRecurringExpenses().isEmpty())
            assertTrue(repo.getAllMasterRecurringIncomes().isEmpty())

            // Meses futuros NÃO são gerados
            repo.spawnRecurringsForMonth("2027-01")

            // Histórico já materializado (nov + dez) permanece 100% preservado!
            assertEquals(listOf("2026-11", "2026-12"), db.expenseDao().getAllExpenses().first().map { it.month }.sorted())
            assertEquals(listOf("2026-11", "2026-12"), db.incomeDao().getAllIncomes().first().map { it.month }.sorted())
        } finally {
            db.close()
        }
    }

    @Test
    fun teste11_detalhesDaRegra_exibeDadosReaisEHistoricoMaterializado(): Unit = runBlocking {
        val db = openPhysicalDb("lote048_t11.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Moradia", icon = "🏠", color = "#5E35B1", type = "expense"))
            val masterId = repo.insertExpenseDirectCents(
                description = "Condomínio Edifício",
                invoiceName = null,
                amountCents = 64000L,
                categoryId = catId,
                paymentMethod = "boleto",
                date = dateMillis(2026, 11, 5),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )
            repo.spawnRecurringsForMonth("2026-12")

            val decItem = db.expenseDao().getAllExpenses().first().first { it.month == "2026-12" }
            val decSnap = repo.getExpenseEditSnapshot(decItem.id)!!
            repo.updateExpenseUnified(
                id = decItem.id,
                expectedToken = decSnap.first.token,
                description = "Condomínio c/ Fundo Reserva",
                categoryId = catId,
                date = decItem.date,
                notes = null,
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 71000L,
                paymentMethod = "boleto",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                expectedSiblingTokens = decSnap.second
            )

            val overview = repo.getAllRecurringExpenseRules(referenceNowMillis = dateMillis(2026, 11, 20)).single { it.masterId == masterId }
            assertEquals(64000L, overview.amountCents) // template não foi contaminado pela exceção ONLY_THIS
            assertEquals(2, overview.occurrences.size)
            assertTrue(overview.occurrences.any { it.isMaster && it.month == "2026-11" })
            assertTrue(overview.occurrences.any { it.isOnlyThisOverride && it.month == "2026-12" && it.amountCents == 71000L })

            composeRule.setContent {
                MyApplicationTheme(darkTheme = false) {
                    RecurringRuleDetailsDialog(
                        rule = overview,
                        onEditRule = {},
                        onTogglePause = {},
                        onDeleteRule = {},
                        onSelectOccurrence = {},
                        onDismiss = {}
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("recurring_rule_details_dialog").assertIsDisplayed()
            composeRule.onNodeWithText("Condomínio Edifício").assertIsDisplayed()
            composeRule.onNodeWithText("Mensal").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Histórico materializado (2)").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Edição pontual (só este mês)").performScrollTo().assertIsDisplayed()
        } finally {
            db.close()
        }
    }

    @Test
    fun teste12_fluxoComposePausarReativarExcluirComConfirmacoes() = runBlocking {
        val (db, catExpId, _) = setupFreshSingletonForViewModel("2026-11")
        val vm = FinanceViewModel(app)

        val masterId = runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Seguro Auto",
                invoiceName = null,
                amountCents = 31000L,
                categoryId = catExpId,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 11, 15),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            ).getOrThrow()
        }
        awaitFlow(vm.activeRecurringRules) { rules -> rules.any { it.masterId == masterId } }

        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SettingsScreen(
                    viewModel = vm,
                    onOpenCategoryManager = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("configurations_lazy_column")
            .performScrollToNode(hasTestTag("settings_recurring_section_card"))
        composeRule.waitForIdle()

        // 1. Pausar via UI
        composeRule.onNodeWithTag("recurring_toggle_pause_btn_expense_$masterId").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recurring_confirm_pause_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recurring_confirm_pause_action").performClick()

        awaitFlow(vm.pausedRecurringRules) { rules -> rules.any { it.masterId == masterId } }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recurring_section_paused").performScrollTo().assertIsDisplayed()

        // 2. Reativar via UI
        composeRule.onNodeWithTag("recurring_toggle_pause_btn_expense_$masterId").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recurring_confirm_resume_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recurring_confirm_resume_action").performClick()

        awaitFlow(vm.activeRecurringRules) { rules -> rules.any { it.masterId == masterId } }
        composeRule.waitForIdle()

        // 3. Excluir regra via UI mantendo histórico
        composeRule.onNodeWithTag("recurring_delete_rule_btn_expense_$masterId").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recurring_confirm_delete_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recurring_confirm_delete_action").performClick()

        awaitFlow(vm.recurringRules) { rules -> rules.none { it.masterId == masterId } }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recurring_empty_state").performScrollTo().assertIsDisplayed()
        assertEquals(1, db.expenseDao().getAllExpenses().first().size)
    }

    @Test
    fun teste13_fluxoComposeEditarRegraViaSettingsDisparaEdicaoDaRegra() = runBlocking {
        val (_, catExpId, _) = setupFreshSingletonForViewModel("2026-11")
        val vm = FinanceViewModel(app)

        val masterId = runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Academia Smart",
                invoiceName = null,
                amountCents = 12990L,
                categoryId = catExpId,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 11, 5),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            ).getOrThrow()
        }
        awaitFlow(vm.activeRecurringRules) { rules -> rules.any { it.masterId == masterId } }

        var capturedExpenseForEdit: Expense? = null
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SettingsScreen(
                    viewModel = vm,
                    onOpenCategoryManager = {},
                    onEditExpense = { capturedExpenseForEdit = it }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("configurations_lazy_column")
            .performScrollToNode(hasTestTag("settings_recurring_section_card"))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recurring_edit_btn_expense_$masterId").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNotNull(capturedExpenseForEdit)
        assertEquals(masterId, capturedExpenseForEdit!!.id)
        assertEquals("Academia Smart", capturedExpenseForEdit!!.description)
    }

    @Test
    fun teste14_movimentacoesUiCompose_renderizaSecaoFixasERecorrentesNoFinal(): Unit = runBlocking {
        val (_, catExpId, _) = setupFreshSingletonForViewModel("2026-11")
        val vm = FinanceViewModel(app)

        runOnMainAndAwait {
            vm.addExpenseCentsSecure(
                description = "Internet Fibra",
                invoiceName = null,
                amountCents = 11990L,
                categoryId = catExpId,
                paymentMethod = "boleto",
                date = dateMillis(2026, 11, 25),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = false
            )
            vm.addExpenseCentsSecure(
                description = "Padaria Manhã",
                invoiceName = null,
                amountCents = 1850L,
                categoryId = catExpId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 10),
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                isFixed = false
            )
        }
        awaitFlow(vm.filteredExpenses) { it.size == 2 }

        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                TransactionsScreen(
                    viewModel = vm,
                    onOpenQuickAdd = {},
                    onEditExpense = {},
                    onEditIncome = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("transactions_lazy_column")
            .performScrollToNode(hasText("Padaria Manhã"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Padaria Manhã").assertIsDisplayed()

        composeRule.onNodeWithTag("transactions_lazy_column")
            .performScrollToNode(hasTestTag("fixed_expenses_section_header"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("FIXAS E RECORRENTES").assertIsDisplayed()

        composeRule.onNodeWithTag("transactions_lazy_column")
            .performScrollToNode(hasText("Internet Fibra"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Internet Fibra").assertIsDisplayed()
    }

    // =========================================================================
    // PARTE C — PERSISTÊNCIA, CAS, BACKUP/MERGE E INTEGRIDADE (Testes 15 a 19)
    // =========================================================================

    @Test
    fun teste15_persistenciaAposFecharEReabrirBanco_estadoPausadaReativadaExcluida() = runBlocking {
        val dbName = "lote048_t15_persist.db"
        var db = openPhysicalDb(dbName, resetFile = true)
        val masterPausedId: Long
        val masterResumedId: Long
        val masterDeletedId: Long
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Persist", icon = "💾", color = "#1565C0", type = "expense"))
            masterPausedId = repo.insertExpenseDirectCents("Regra Pausada", null, 5000L, catId, "pix_debit", dateMillis(2026, 11, 5), isRecurring = true, isInstallment = false, totalInstallments = null)
            masterResumedId = repo.insertExpenseDirectCents("Regra Reativada", null, 7000L, catId, "pix_debit", dateMillis(2026, 11, 6), isRecurring = true, isInstallment = false, totalInstallments = null)
            masterDeletedId = repo.insertExpenseDirectCents("Regra Excluída", null, 9000L, catId, "pix_debit", dateMillis(2026, 11, 7), isRecurring = true, isInstallment = false, totalInstallments = null)

            val rPaused = repo.getAllRecurringExpenseRules().first { it.masterId == masterPausedId }
            val rResumed = repo.getAllRecurringExpenseRules().first { it.masterId == masterResumedId }
            val rDeleted = repo.getAllRecurringExpenseRules().first { it.masterId == masterDeletedId }

            repo.pauseRecurringExpenseRule(masterPausedId, rPaused.expectedMasterToken)
            val p2 = repo.pauseRecurringExpenseRule(masterResumedId, rResumed.expectedMasterToken) as UpdateResult.Success
            repo.resumeRecurringExpenseRule(masterResumedId, p2.data.expectedMasterToken, referenceNowMillis = dateMillis(2027, 2, 10))
            repo.deleteRecurringExpenseRule(masterDeletedId, rDeleted.expectedMasterToken)
        } finally {
            db.close()
        }

        // Reabre banco físico do zero simulando reinício completo do processo Android (sem SharedPreferences)
        db = openPhysicalDb(dbName, resetFile = false)
        try {
            val repo = FinanceRepository(db)
            val rules = repo.getAllRecurringExpenseRules(referenceNowMillis = dateMillis(2027, 2, 10))
            assertEquals(2, rules.size)
            assertEquals(RecurrenceRuleStatus.PAUSED, rules.first { it.masterId == masterPausedId }.status)
            val resumed = rules.first { it.masterId == masterResumedId }
            assertEquals(RecurrenceRuleStatus.ACTIVE, resumed.status)
            assertEquals(dateMillis(2027, 2, 10).let { com.example.domain.PtBrDateUtils.startOfDayMillis(it) }, resumed.resumeMinDateMillis)

            // Tentativa de gerar jan e mar após reabertura respeita pausa, resumeFloor e exclusão
            repo.spawnRecurringsForMonth("2027-01")
            repo.spawnRecurringsForMonth("2027-03")
            val spawnedMonthsForResumed = db.expenseDao().getAllExpenses().first()
                .filter { it.id == masterResumedId || it.originalRecurringExpenseId == masterResumedId }
                .map { it.month }.sorted()
            assertEquals(listOf("2026-11", "2027-03"), spawnedMonthsForResumed)

            val pausedAll = db.expenseDao().getAllExpenses().first()
                .filter { it.id == masterPausedId || it.originalRecurringExpenseId == masterPausedId }
            assertEquals(1, pausedAll.size)

            val deletedAll = db.expenseDao().getAllExpenses().first()
                .filter { it.id == masterDeletedId || it.originalRecurringExpenseId == masterDeletedId }
            assertEquals(1, deletedAll.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste16_casRejeitaConflitoEExecutaRollbackIntegral() = runBlocking {
        val db = openPhysicalDb("lote048_t16.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "CAS", icon = "🔐", color = "#455A64", type = "expense"))
            val masterId = repo.insertExpenseDirectCents("Seguro CAS", null, 15000L, catId, "boleto", dateMillis(2026, 11, 10), isRecurring = true, isInstallment = false, totalInstallments = null)

            val staleToken = ExpectedRevisionToken.Exact("token_obsoleto_invalido")
            val resPause = repo.pauseRecurringExpenseRule(masterId, staleToken)
            val resResume = repo.resumeRecurringExpenseRule(masterId, staleToken)
            val resDelete = repo.deleteRecurringExpenseRule(masterId, staleToken)

            assertTrue(resPause is UpdateResult.ConcurrencyConflict)
            assertTrue(resResume is UpdateResult.ConcurrencyConflict)
            assertTrue(resDelete is UpdateResult.ConcurrencyConflict)

            // Estado no banco permanece intacto (ACTIVE)
            val ruleAfter = repo.getAllRecurringExpenseRules().single { it.masterId == masterId }
            assertEquals(RecurrenceRuleStatus.ACTIVE, ruleAfter.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun teste17_backupExportRestorePreservaEstadoDeRegras() = runBlocking {
        val db = openPhysicalDb("lote048_t17.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Backup", icon = "☁️", color = "#00838F", type = "expense"))
            val pausedId = repo.insertExpenseDirectCents("Regra Backup Pausada", null, 4500L, catId, "pix_debit", dateMillis(2026, 11, 5), isRecurring = true, isInstallment = false, totalInstallments = null)
            val deletedId = repo.insertExpenseDirectCents("Regra Backup Excluída", null, 8500L, catId, "pix_debit", dateMillis(2026, 11, 5), isRecurring = true, isInstallment = false, totalInstallments = null)

            val pausedUuid = db.expenseDao().getExpenseById(pausedId)!!.syncUuid
            val deletedUuid = db.expenseDao().getExpenseById(deletedId)!!.syncUuid

            repo.pauseRecurringExpenseRule(pausedId, repo.getAllRecurringExpenseRules().first { it.masterId == pausedId }.expectedMasterToken)
            repo.deleteRecurringExpenseRule(deletedId, repo.getAllRecurringExpenseRules().first { it.masterId == deletedId }.expectedMasterToken)

            val backupManager = DatabaseBackupManager(context, db)
            val payloadJson = backupManager.buildJsonBackupPayload().first

            // Limpa e restaura do zero
            db.expenseDao().deleteAllExpenses()
            db.syncMetadataDao().deleteAllRevisions()

            val restoreRes = backupManager.importFromJsonText(payloadJson, replaceExisting = true)
            assertTrue(restoreRes.success)

            val restoredRules = repo.getAllRecurringExpenseRules()
            assertEquals(1, restoredRules.size)
            assertEquals(pausedUuid, restoredRules.single().masterSyncUuid)
            assertEquals(RecurrenceRuleStatus.PAUSED, restoredRules.single().status)

            val restoredDeletedRev = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, deletedUuid)!!
            assertEquals(
                RecurrenceRuleStatus.DELETED,
                LinkedAliasesPayload.fromJsonString(restoredDeletedRev.linkedAliasesJson).effectiveRecurrenceRuleState
            )
            // Lançamento histórico da regra excluída também foi restaurado
            assertNotNull(db.expenseDao().getExpenseBySyncUuid(deletedUuid))
        } finally {
            db.close()
        }
    }

    @Test
    fun teste18_backupMergeEngineConvergeEstadosPausadaEReativada() = runBlocking {
        val localDb = openPhysicalDb("lote048_t18_local.db", resetFile = true)
        val remoteDb = openPhysicalDb("lote048_t18_remote.db", resetFile = true)
        try {
            val localRepo = FinanceRepository(localDb)
            val remoteRepo = FinanceRepository(remoteDb)

            val catId = localDb.categoryDao().insertCategory(Category(name = "Casa", icon = "🏠", color = "#5E35B1", type = "expense"))
            val masterId = localRepo.insertExpenseDirectCents(
                description = "Água Mensal",
                invoiceName = null,
                amountCents = 8000L,
                categoryId = catId,
                paymentMethod = "boleto",
                date = dateMillis(2026, 11, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )
            val fixedUuid = localDb.expenseDao().getExpenseById(masterId)!!.syncUuid

            // Clona estado inicial ativo (com mesma linhagem causal) para remoteDb
            val baseJson = DatabaseBackupManager(context, localDb).buildJsonBackupPayload().first
            assertTrue(DatabaseBackupManager(context, remoteDb).importFromJsonText(baseJson, replaceExisting = true).success)

            // Dispositivo remoto pausa a regra (avança revisão mantendo hash de conteúdo)
            val remoteMaster = remoteRepo.getAllRecurringExpenseRules().single { it.masterSyncUuid == fixedUuid }
            assertTrue(remoteRepo.pauseRecurringExpenseRule(remoteMaster.masterId, remoteMaster.expectedMasterToken) is UpdateResult.Success)

            val remoteJson = DatabaseBackupManager(context, remoteDb).buildJsonBackupPayload().first

            // Merge automático no localDb deve convergir para PAUSED sem criar duplicidade
            val mergeRes = DatabaseBackupManager(context, localDb).importFromJsonText(remoteJson, replaceExisting = false)
            assertTrue(mergeRes.success)
            assertFalse(mergeRes.requiresConflictResolution)

            val convergedRule = localRepo.getAllRecurringExpenseRules().single { it.masterSyncUuid == fixedUuid }
            assertEquals(RecurrenceRuleStatus.PAUSED, convergedRule.status)

            // Depois reativa no localDb e valida que novo backup propaga ACTIVE + resumeMinDateMillis para remoteDb
            val resumeFloorRef = dateMillis(2027, 2, 15)
            val resumeRes = localRepo.resumeRecurringExpenseRule(
                convergedRule.masterId,
                convergedRule.expectedMasterToken,
                referenceNowMillis = resumeFloorRef
            )
            assertTrue(resumeRes is UpdateResult.Success)
            val updatedLocalJson = DatabaseBackupManager(context, localDb).buildJsonBackupPayload().first
            val mergeBackRes = DatabaseBackupManager(context, remoteDb).importFromJsonText(updatedLocalJson, replaceExisting = false)
            assertTrue(mergeBackRes.success)
            val convergedRemote = remoteRepo.getAllRecurringExpenseRules(referenceNowMillis = resumeFloorRef).single { it.masterSyncUuid == fixedUuid }
            assertEquals(RecurrenceRuleStatus.ACTIVE, convergedRemote.status)
            assertEquals(com.example.domain.PtBrDateUtils.startOfDayMillis(resumeFloorRef), convergedRemote.resumeMinDateMillis)
        } finally {
            localDb.close()
            remoteDb.close()
        }
    }

    @Test
    fun teste19_integridadeCentavosESplitsPreservadaNasOperacoesDeRecorrencia() = runBlocking {
        val db = openPhysicalDb("lote048_t19.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(Category(name = "Compartilhado", icon = "🤝", color = "#FB8C00", type = "expense"))
            val exactCents = 19999L
            val splitList = listOf(
                ExpenseSplitParticipant(expenseId = 0, participantName = "Você", shareBasisPoints = 5000, amountCents = 10000L, isPayer = true, isSettled = true),
                ExpenseSplitParticipant(expenseId = 0, participantName = "Ana", shareBasisPoints = 5000, amountCents = 9999L, isPayer = false, isSettled = false)
            )
            val masterId = repo.insertExpenseDirectCents(
                description = "Aluguel Dividido",
                invoiceName = null,
                amountCents = exactCents,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 5),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                splitParticipants = splitList
            )

            // Organiza em Grupo B e garante integridade de centavos + splits ao pausar, reativar e excluir regra
            val rule = repo.getAllRecurringExpenseRules().single { it.masterId == masterId }
            val p1 = repo.pauseRecurringExpenseRule(masterId, rule.expectedMasterToken) as UpdateResult.Success
            val r1 = repo.resumeRecurringExpenseRule(masterId, p1.data.expectedMasterToken, dateMillis(2026, 12, 1)) as UpdateResult.Success
            val d1 = repo.deleteRecurringExpenseRule(masterId, r1.data.expectedMasterToken)
            assertTrue(d1 is UpdateResult.Success)

            val persistedExp = db.expenseDao().getExpenseById(masterId)!!
            val persistedSplits = db.expenseSplitDao().getParticipantsForExpenseOnce(masterId)
            assertEquals(exactCents, persistedExp.amountCents)
            assertEquals(exactCents, persistedSplits.sumOf { it.amountCents })
            assertEquals(2, persistedSplits.size)
            assertTrue(persistedSplits.first { it.participantName == "Você" }.isSettled)
        } finally {
            db.close()
        }
    }
}
