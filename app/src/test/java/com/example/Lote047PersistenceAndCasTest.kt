package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.ConflictResolutionChoice
import com.example.database.DatabaseBackupManager
import com.example.database.Expense
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.Income
import com.example.database.LinkedAliasesPayload
import com.example.database.RecurrenceEditScope
import com.example.database.SyncEntityType
import com.example.database.UpdateResult
import com.example.database.effectiveCents
import com.example.ui.forms.FormEntryMode
import com.example.ui.forms.TransactionFormSheet
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger

/**
 * LOTE 0.4.7 — Testes de persistência durável das exceções ONLY_THIS,
 * compatibilidade com backup/restore/merge, CAS integral em ocorrências futuras
 * (THIS_AND_FUTURE) e fluxo Compose ponta a ponta.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote047PersistenceAndCasTest {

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

    private fun assertZeroForeignKeyViolations(db: AppDatabase) {
        val writable = db.openHelper.writableDatabase
        writable.query("PRAGMA foreign_key_check").use { cursor ->
            if (cursor.moveToFirst()) {
                val table = cursor.getString(0)
                val rowId = cursor.getLong(1)
                val parent = cursor.getString(2)
                fail("SQLite PRAGMA foreign_key_check violation: table=$table rowId=$rowId parent=$parent")
            }
        }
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

    private suspend fun <T> runOnMainAndAwait(timeoutMs: Long = 10_000L, block: suspend () -> T): T {
        val deferred = kotlinx.coroutines.CompletableDeferred<T>()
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

    // =========================================================================
    // 1. PERSISTÊNCIA APÓS REINICIALIZAÇÃO DO BANCO/REPOSITÓRIO (DESPESA ONLY_THIS)
    // =========================================================================

    @Test
    fun t01_restartPersistence_onlyThisExpense_preservesOverrideAndSpawnsOriginalInJanFeb() = runBlocking {
        val dbName = "lote047_restart_exp_only_this.db"
        val db1 = openPhysicalDb(dbName, resetFile = true)
        val catId: Long
        val decUuid: String
        val novUuid: String

        try {
            val repo1 = FinanceRepository(db1)
            catId = repo1.insertCategory("Moradia", "🏠", "#5E35B1", "expense")

            // 1. Criar recorrência mensal em novembro (120000 centavos = R$ 1.200,00)
            repo1.insertExpense(
                description = "Aluguel Apartamento",
                invoiceName = null,
                amount = 1200.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true,
                recurrenceFrequency = "monthly"
            )

            // 2. Materializar dezembro
            repo1.spawnRecurringsForMonth("2026-12")
            val expensesPhase1 = db1.expenseDao().getAllExpenses().first()
            val nov1 = expensesPhase1.single { it.month == "2026-11" }
            val dec1 = expensesPhase1.single { it.month == "2026-12" }
            assertEquals(120_000L, nov1.effectiveCents)
            assertEquals(120_000L, dec1.effectiveCents)
            novUuid = nov1.syncUuid
            decUuid = dec1.syncUuid

            // 3. Editar dezembro com ONLY_THIS para R$ 1.850,00 (185000 centavos)
            val decVersioned = repo1.getExpenseVersioned(dec1.id)!!
            val updRes = repo1.updateExpenseUnified(
                id = dec1.id,
                expectedToken = decVersioned.token,
                description = "Aluguel Apartamento",
                categoryId = catId,
                date = dec1.date,
                notes = "Ajuste pontual de dezembro",
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 185_000L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                isFixed = true
            )
            assertTrue(updRes is UpdateResult.Success)
            assertEquals(185_000L, db1.expenseDao().getExpenseById(dec1.id)!!.effectiveCents)
            assertEquals(120_000L, db1.expenseDao().getExpenseById(nov1.id)!!.effectiveCents)

            // Confirmar flag persistida diretamente em entity_revisions (Room v10)
            val decRev = db1.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, decUuid)!!
            val novRev = db1.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, novUuid)!!
            assertTrue(LinkedAliasesPayload.fromJsonString(decRev.linkedAliasesJson).onlyThisRecurrenceOverride)
            assertFalse(LinkedAliasesPayload.fromJsonString(novRev.linkedAliasesJson).onlyThisRecurrenceOverride)
        } finally {
            // 4. Simular encerramento total do processo / perda completa de estado em memória
            db1.close()
        }

        // 5. Recriar banco + repositório do zero em cima do SQLite persistido e materializar jan/fev
        val db2 = openPhysicalDb(dbName, resetFile = false)
        try {
            val repo2 = FinanceRepository(db2)
            repo2.spawnRecurringsForMonth("2027-01")
            repo2.spawnRecurringsForMonth("2027-01") // idempotência após restart
            repo2.spawnRecurringsForMonth("2027-02")

            val allAfterRestart = db2.expenseDao().getAllExpenses().first()
            val novList = allAfterRestart.filter { it.month == "2026-11" }
            val decList = allAfterRestart.filter { it.month == "2026-12" }
            val janList = allAfterRestart.filter { it.month == "2027-01" }
            val febList = allAfterRestart.filter { it.month == "2027-02" }

            assertEquals(1, novList.size)
            assertEquals(1, decList.size)
            assertEquals(1, janList.size)
            assertEquals(1, febList.size)

            assertEquals(120_000L, novList.single().effectiveCents)
            assertEquals(185_000L, decList.single().effectiveCents)
            assertEquals(120_000L, janList.single().effectiveCents)
            assertEquals(120_000L, febList.single().effectiveCents)
            assertEquals("2027-01", janList.single().month)
            assertEquals("2027-02", febList.single().month)
            assertZeroForeignKeyViolations(db2)
        } finally {
            db2.close()
        }
    }

    // =========================================================================
    // 2. PERSISTÊNCIA APÓS REINICIALIZAÇÃO DO BANCO/REPOSITÓRIO (RECEITA ONLY_THIS)
    // =========================================================================

    @Test
    fun t02_restartPersistence_onlyThisIncome_preservesOverrideAndSpawnsOriginalInJanFeb() = runBlocking {
        val dbName = "lote047_restart_inc_only_this.db"
        val db1 = openPhysicalDb(dbName, resetFile = true)

        try {
            val repo1 = FinanceRepository(db1)
            val catId = repo1.insertCategory("Salário", "💼", "#2E7D32", "income")

            repo1.insertIncome(
                description = "Salário Mensal",
                amount = 5000.00,
                date = dateMillis(2026, 11, 5),
                category = "salary",
                frequency = "monthly",
                isRecurring = true,
                notes = null,
                categoryId = catId
            )

            repo1.spawnRecurringsForMonth("2026-12")
            val phase1 = db1.incomeDao().getAllIncomes().first()
            val nov1 = phase1.single { it.month == "2026-11" }
            val dec1 = phase1.single { it.month == "2026-12" }

            val decVersioned = repo1.getIncomeVersioned(dec1.id)!!
            val updRes = repo1.updateIncomeUnified(
                id = dec1.id,
                expectedToken = decVersioned.token,
                description = "Salário Mensal",
                categoryId = catId,
                category = "salary",
                date = dec1.date,
                notes = "13º / Bônus de dezembro",
                isRecurring = true,
                frequency = "monthly",
                amountCents = 750_000L,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS
            )
            assertTrue(updRes is UpdateResult.Success)
            assertEquals(750_000L, db1.incomeDao().getIncomeById(dec1.id)!!.effectiveCents)
            assertEquals(500_000L, db1.incomeDao().getIncomeById(nov1.id)!!.effectiveCents)
        } finally {
            db1.close()
        }

        val db2 = openPhysicalDb(dbName, resetFile = false)
        try {
            val repo2 = FinanceRepository(db2)
            repo2.spawnRecurringsForMonth("2027-01")
            repo2.spawnRecurringsForMonth("2027-01")
            repo2.spawnRecurringsForMonth("2027-02")

            val allAfter = db2.incomeDao().getAllIncomes().first()
            assertEquals(1, allAfter.count { it.month == "2026-11" })
            assertEquals(1, allAfter.count { it.month == "2026-12" })
            assertEquals(1, allAfter.count { it.month == "2027-01" })
            assertEquals(1, allAfter.count { it.month == "2027-02" })

            assertEquals(500_000L, allAfter.single { it.month == "2026-11" }.effectiveCents)
            assertEquals(750_000L, allAfter.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(500_000L, allAfter.single { it.month == "2027-01" }.effectiveCents)
            assertEquals(500_000L, allAfter.single { it.month == "2027-02" }.effectiveCents)
            assertZeroForeignKeyViolations(db2)
        } finally {
            db2.close()
        }
    }

    // =========================================================================
    // 3. ONLY_THIS SEGUIDO DE THIS_AND_FUTURE LIMPA MARCAÇÃO E PERSISTE APÓS RESTART
    // =========================================================================

    @Test
    fun t03_restartPersistence_thisAndFutureClearsOnlyThisOverrideAndPropagatesInJanFeb() = runBlocking {
        val dbName = "lote047_restart_this_and_future.db"
        val db1 = openPhysicalDb(dbName, resetFile = true)

        try {
            val repo1 = FinanceRepository(db1)
            val expCatId = repo1.insertCategory("Serviços", "🌐", "#00838F", "expense")
            val incCatId = repo1.insertCategory("Freela", "💻", "#2E7D32", "income")

            repo1.insertExpense(
                description = "Internet Fibra",
                invoiceName = null,
                amount = 100.00,
                categoryId = expCatId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 12),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true
            )
            repo1.insertIncome(
                description = "Consultoria Fixa",
                amount = 2000.00,
                date = dateMillis(2026, 11, 15),
                category = "salary",
                frequency = "monthly",
                isRecurring = true,
                notes = null,
                categoryId = incCatId
            )

            repo1.spawnRecurringsForMonth("2026-12")
            val decExp = db1.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
            val decInc = db1.incomeDao().getAllIncomes().first().single { it.month == "2026-12" }

            // Passo A: marca dezembro como ONLY_THIS
            val expV1 = repo1.getExpenseVersioned(decExp.id)!!
            assertTrue(
                repo1.updateExpenseUnified(
                    id = decExp.id,
                    expectedToken = expV1.token,
                    description = "Internet Fibra",
                    categoryId = expCatId,
                    date = decExp.date,
                    notes = null,
                    invoiceName = null,
                    isRecurring = true,
                    recurrenceFrequency = "monthly",
                    amountCents = 15_000L,
                    paymentMethod = "pix_debit",
                    creditCardId = null,
                    recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                    isFixed = true
                ) is UpdateResult.Success
            )
            val incV1 = repo1.getIncomeVersioned(decInc.id)!!
            assertTrue(
                repo1.updateIncomeUnified(
                    id = decInc.id,
                    expectedToken = incV1.token,
                    description = "Consultoria Fixa",
                    categoryId = incCatId,
                    category = "salary",
                    date = decInc.date,
                    notes = null,
                    isRecurring = true,
                    frequency = "monthly",
                    amountCents = 250_000L,
                    recurrenceScope = RecurrenceEditScope.ONLY_THIS
                ) is UpdateResult.Success
            )

            // Passo B: usuário volta em dezembro e edita com THIS_AND_FUTURE -> deve limpar o override!
            val expV2 = repo1.getExpenseVersioned(decExp.id)!!
            assertTrue(
                repo1.updateExpenseUnified(
                    id = decExp.id,
                    expectedToken = expV2.token,
                    description = "Internet Fibra",
                    categoryId = expCatId,
                    date = decExp.date,
                    notes = null,
                    invoiceName = null,
                    isRecurring = true,
                    recurrenceFrequency = "monthly",
                    amountCents = 13_500L,
                    paymentMethod = "pix_debit",
                    creditCardId = null,
                    recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                    isFixed = true,
                    expectedSiblingTokens = repo1.getExpenseFutureSiblingTokens(decExp.id)
                ) is UpdateResult.Success
            )
            val incV2 = repo1.getIncomeVersioned(decInc.id)!!
            assertTrue(
                repo1.updateIncomeUnified(
                    id = decInc.id,
                    expectedToken = incV2.token,
                    description = "Consultoria Fixa",
                    categoryId = incCatId,
                    category = "salary",
                    date = decInc.date,
                    notes = null,
                    isRecurring = true,
                    frequency = "monthly",
                    amountCents = 230_000L,
                    recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                    expectedSiblingTokens = repo1.getIncomeFutureSiblingTokens(decInc.id)
                ) is UpdateResult.Success
            )

            val decExpRev = db1.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, decExp.syncUuid)!!
            val decIncRev = db1.syncMetadataDao().getRevision(SyncEntityType.INCOME.name, decInc.syncUuid)!!
            assertFalse(LinkedAliasesPayload.fromJsonString(decExpRev.linkedAliasesJson).onlyThisRecurrenceOverride)
            assertFalse(LinkedAliasesPayload.fromJsonString(decIncRev.linkedAliasesJson).onlyThisRecurrenceOverride)
        } finally {
            db1.close()
        }

        val db2 = openPhysicalDb(dbName, resetFile = false)
        try {
            val repo2 = FinanceRepository(db2)
            repo2.spawnRecurringsForMonth("2027-01")
            repo2.spawnRecurringsForMonth("2027-02")

            val allExp = db2.expenseDao().getAllExpenses().first()
            assertEquals(10_000L, allExp.single { it.month == "2026-11" }.effectiveCents)
            assertEquals(13_500L, allExp.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(13_500L, allExp.single { it.month == "2027-01" }.effectiveCents)
            assertEquals(13_500L, allExp.single { it.month == "2027-02" }.effectiveCents)

            val allInc = db2.incomeDao().getAllIncomes().first()
            assertEquals(200_000L, allInc.single { it.month == "2026-11" }.effectiveCents)
            assertEquals(230_000L, allInc.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(230_000L, allInc.single { it.month == "2027-01" }.effectiveCents)
            assertEquals(230_000L, allInc.single { it.month == "2027-02" }.effectiveCents)
            assertZeroForeignKeyViolations(db2)
        } finally {
            db2.close()
        }
    }

    // =========================================================================
    // 4. BACKUP / RESTAURAÇÃO COMPLETA E MERGE PRESERVAM EXCEÇÕES ONLY_THIS
    // =========================================================================

    @Test
    fun t04_backupRestoreAndMerge_preserveOnlyThisOverrideFlagAcrossDevices() = runBlocking {
        val dbA = openPhysicalDb("lote047_backup_src.db", resetFile = true)
        val dbB = openPhysicalDb("lote047_backup_dst.db", resetFile = true)
        val dbMerge = openPhysicalDb("lote047_backup_merge.db", resetFile = true)

        try {
            val repoA = FinanceRepository(dbA)
            val expCatId = repoA.insertCategory("Moradia", "🏠", "#5E35B1", "expense")
            val incCatId = repoA.insertCategory("Salário", "💼", "#2E7D32", "income")

            repoA.insertExpense(
                description = "Condomínio",
                invoiceName = null,
                amount = 450.00,
                categoryId = expCatId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 8),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true
            )
            repoA.insertIncome(
                description = "Aluguel Recebido",
                amount = 1500.00,
                date = dateMillis(2026, 11, 8),
                category = "other",
                frequency = "monthly",
                isRecurring = true,
                notes = null,
                categoryId = incCatId
            )

            repoA.spawnRecurringsForMonth("2026-12")
            val decExpA = dbA.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
            val decIncA = dbA.incomeDao().getAllIncomes().first().single { it.month == "2026-12" }

            // Exportar snapshot base ANTES da edição pontual para simular outro dispositivo no merge
            val baseJson = DatabaseBackupManager(context, dbA).buildJsonBackupPayload().first

            // Editar dezembro no dispositivo A com ONLY_THIS
            val expTok = repoA.getExpenseVersioned(decExpA.id)!!.token
            assertTrue(
                repoA.updateExpenseUnified(
                    id = decExpA.id,
                    expectedToken = expTok,
                    description = "Condomínio",
                    categoryId = expCatId,
                    date = decExpA.date,
                    notes = "Rateio extra dezembro",
                    invoiceName = null,
                    isRecurring = true,
                    recurrenceFrequency = "monthly",
                    amountCents = 68_000L,
                    paymentMethod = "pix_debit",
                    creditCardId = null,
                    recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                    isFixed = true
                ) is UpdateResult.Success
            )
            val incTok = repoA.getIncomeVersioned(decIncA.id)!!.token
            assertTrue(
                repoA.updateIncomeUnified(
                    id = decIncA.id,
                    expectedToken = incTok,
                    description = "Aluguel Recebido",
                    categoryId = incCatId,
                    category = "other",
                    date = decIncA.date,
                    notes = null,
                    isRecurring = true,
                    frequency = "monthly",
                    amountCents = 210_000L,
                    recurrenceScope = RecurrenceEditScope.ONLY_THIS
                ) is UpdateResult.Success
            )

            val backupJsonWithOverrides = DatabaseBackupManager(context, dbA).buildJsonBackupPayload().first

            // Parte A: Full restore (replaceExisting = true) no banco B
            val restoreRes = DatabaseBackupManager(context, dbB).importFromJsonText(backupJsonWithOverrides, replaceExisting = true)
            assertTrue(restoreRes.success)

            val repoB = FinanceRepository(dbB)
            repoB.spawnRecurringsForMonth("2027-01")
            val restoredExp = dbB.expenseDao().getAllExpenses().first()
            val restoredInc = dbB.incomeDao().getAllIncomes().first()
            assertEquals(45_000L, restoredExp.single { it.month == "2026-11" }.effectiveCents)
            assertEquals(68_000L, restoredExp.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(45_000L, restoredExp.single { it.month == "2027-01" }.effectiveCents)
            assertEquals(150_000L, restoredInc.single { it.month == "2026-11" }.effectiveCents)
            assertEquals(210_000L, restoredInc.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(150_000L, restoredInc.single { it.month == "2027-01" }.effectiveCents)

            // Parte B: Merge inteligente com resolução explícita (ApplyBackup vence mantendo flag ONLY_THIS)
            val mgrMerge = DatabaseBackupManager(context, dbMerge)
            assertTrue(mgrMerge.importFromJsonText(baseJson, replaceExisting = true).success)

            // No dispositivo dbMerge, faz uma alteração concorrente na ocorrência de dezembro com valor diferente
            val repoMerge = FinanceRepository(dbMerge)
            val decMergeExp = dbMerge.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
            val mergeExpTok = repoMerge.getExpenseVersioned(decMergeExp.id)!!.token
            assertTrue(
                repoMerge.updateExpenseUnified(
                    id = decMergeExp.id,
                    expectedToken = mergeExpTok,
                    description = "Condomínio",
                    categoryId = decMergeExp.categoryId,
                    date = decMergeExp.date,
                    notes = "Alterado concorrentemente THIS_AND_FUTURE",
                    invoiceName = null,
                    isRecurring = true,
                    recurrenceFrequency = "monthly",
                    amountCents = 52_000L,
                    paymentMethod = "pix_debit",
                    creditCardId = null,
                    recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                    isFixed = true
                ) is UpdateResult.Success
            )

            // Recebe backup A (onde dez teve ONLY_THIS = 68000): escolhe ApplyBackup
            val conflictCheck = mgrMerge.importFromJsonText(backupJsonWithOverrides, replaceExisting = false)
            assertTrue(conflictCheck.requiresConflictResolution)
            val plan = conflictCheck.pendingMergePlan!!
            val resolutions = plan.conflicts.associate { c ->
                c.conflictId to ConflictResolutionChoice.ApplyBackup
            }
            val applied = mgrMerge.executeMergePlan(plan, resolutions)
            assertTrue(applied.success)

            repoMerge.spawnRecurringsForMonth("2027-01")
            val mergedExp = dbMerge.expenseDao().getAllExpenses().first()
            assertEquals(68_000L, mergedExp.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(45_000L, mergedExp.single { it.month == "2027-01" }.effectiveCents)
            assertZeroForeignKeyViolations(dbB)
            assertZeroForeignKeyViolations(dbMerge)
        } finally {
            dbA.close()
            dbB.close()
            dbMerge.close()
        }
    }

    // =========================================================================
    // 5. CONFLITO CAS EM OCORRÊNCIA FUTURA (DESPESA) -> ROLLBACK ATÔMICO TOTAL
    // =========================================================================

    @Test
    fun t05_casFutureSiblingConflict_expense_rollsBackPrimaryAndAllSiblingsAtomically() = runBlocking {
        val db = openPhysicalDb("lote047_cas_exp_sibling.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = repo.insertCategory("Moradia", "🏠", "#5E35B1", "expense")

            repo.insertExpense(
                description = "Academia",
                invoiceName = null,
                amount = 100.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 10),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true
            )
            repo.spawnRecurringsForMonth("2026-12")
            repo.spawnRecurringsForMonth("2027-01")
            repo.spawnRecurringsForMonth("2027-02")

            val allInitial = db.expenseDao().getAllExpenses().first()
            val nov = allInitial.single { it.month == "2026-11" }
            val dec = allInitial.single { it.month == "2026-12" }
            val jan = allInitial.single { it.month == "2027-01" }
            val feb = allInitial.single { it.month == "2027-02" }

            // Captura snapshot de tokens ao abrir o formulário em dezembro
            val decTokenSnapshot = repo.getExpenseVersioned(dec.id)!!.token
            val siblingTokensSnapshot = repo.getExpenseFutureSiblingTokens(dec.id)
            val decRevBefore = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, dec.syncUuid)!!.rev
            val febRevBefore = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, feb.syncUuid)!!.rev

            // Concorrente modifica APENAS janeiro (dec e feb permanecem com tokens antigos!)
            val janCurrentToken = repo.getExpenseVersioned(jan.id)!!.token
            val concurrentRes = repo.updateExpenseUnified(
                id = jan.id,
                expectedToken = janCurrentToken,
                description = "Academia",
                categoryId = catId,
                date = jan.date,
                notes = "Modificado concorrentemente em janeiro",
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 11_500L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                isFixed = true
            )
            assertTrue(concurrentRes is UpdateResult.Success)
            val janRevConcurrent = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, jan.syncUuid)!!.currentToken

            // Agora usuário salva dezembro com THIS_AND_FUTURE usando tokens antigos dos irmãos futuros
            val conflictRes = repo.updateExpenseUnified(
                id = dec.id,
                expectedToken = decTokenSnapshot,
                description = "Academia VIP",
                categoryId = catId,
                date = dec.date,
                notes = "Novo plano",
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 20_000L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                isFixed = true,
                expectedSiblingTokens = siblingTokensSnapshot
            )

            assertTrue("Esperado ConcurrencyConflict para irmão futuro, obtido: $conflictRes", conflictRes is UpdateResult.ConcurrencyConflict)
            val conflict = conflictRes as UpdateResult.ConcurrencyConflict
            assertEquals(jan.id, conflict.entityId)
            assertEquals(jan.syncUuid, conflict.syncUuid)
            assertEquals(janRevConcurrent, conflict.actualToken)

            // Verificar rollback atômico completo: nenhum dos registros (dez, jan, fev) foi gravado pelo salvamento rejeitado!
            val novAfter = db.expenseDao().getExpenseById(nov.id)!!
            val decAfter = db.expenseDao().getExpenseById(dec.id)!!
            val janAfter = db.expenseDao().getExpenseById(jan.id)!!
            val febAfter = db.expenseDao().getExpenseById(feb.id)!!

            assertEquals(10_000L, novAfter.effectiveCents)
            assertEquals(10_000L, decAfter.effectiveCents)
            assertEquals("Academia", decAfter.description)
            assertEquals(11_500L, janAfter.effectiveCents)
            assertEquals("Modificado concorrentemente em janeiro", janAfter.notes)
            assertEquals(10_000L, febAfter.effectiveCents)
            assertEquals("Academia", febAfter.description)

            // Revisões de dez e fev não avançaram
            assertEquals(decRevBefore, db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, dec.syncUuid)!!.rev)
            assertEquals(febRevBefore, db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, feb.syncUuid)!!.rev)
            assertZeroForeignKeyViolations(db)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 6. CONFLITO CAS EM OCORRÊNCIA FUTURA (RECEITA) -> ROLLBACK ATÔMICO TOTAL
    // =========================================================================

    @Test
    fun t06_casFutureSiblingConflict_income_rollsBackPrimaryAndAllSiblingsAtomically() = runBlocking {
        val db = openPhysicalDb("lote047_cas_inc_sibling.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = repo.insertCategory("Salário", "💼", "#2E7D32", "income")

            repo.insertIncome(
                description = "Bolsa Pesquisa",
                amount = 3000.00,
                date = dateMillis(2026, 11, 5),
                category = "salary",
                frequency = "monthly",
                isRecurring = true,
                notes = null,
                categoryId = catId
            )
            repo.spawnRecurringsForMonth("2026-12")
            repo.spawnRecurringsForMonth("2027-01")
            repo.spawnRecurringsForMonth("2027-02")

            val allInitial = db.incomeDao().getAllIncomes().first()
            val nov = allInitial.single { it.month == "2026-11" }
            val dec = allInitial.single { it.month == "2026-12" }
            val jan = allInitial.single { it.month == "2027-01" }
            val feb = allInitial.single { it.month == "2027-02" }

            val decTokenSnapshot = repo.getIncomeVersioned(dec.id)!!.token
            val siblingTokensSnapshot = repo.getIncomeFutureSiblingTokens(dec.id)

            // Concorrente altera janeiro (dez e fev intactos)
            val janToken = repo.getIncomeVersioned(jan.id)!!.token
            assertTrue(
                repo.updateIncomeUnified(
                    id = jan.id,
                    expectedToken = janToken,
                    description = "Bolsa Pesquisa",
                    categoryId = catId,
                    category = "salary",
                    date = jan.date,
                    notes = "Reajuste paralelo",
                    isRecurring = true,
                    frequency = "monthly",
                    amountCents = 325_000L,
                    recurrenceScope = RecurrenceEditScope.ONLY_THIS
                ) is UpdateResult.Success
            )

            // Tentativa em dezembro com THIS_AND_FUTURE -> deve falhar por CAS em jan e fazer rollback total
            val res = repo.updateIncomeUnified(
                id = dec.id,
                expectedToken = decTokenSnapshot,
                description = "Bolsa Pesquisa Atualizada",
                categoryId = catId,
                category = "salary",
                date = dec.date,
                notes = "Lote futuro",
                isRecurring = true,
                frequency = "monthly",
                amountCents = 400_000L,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                expectedSiblingTokens = siblingTokensSnapshot
            )

            assertTrue(res is UpdateResult.ConcurrencyConflict)
            assertEquals(jan.id, (res as UpdateResult.ConcurrencyConflict).entityId)

            assertEquals(300_000L, db.incomeDao().getIncomeById(nov.id)!!.effectiveCents)
            assertEquals(300_000L, db.incomeDao().getIncomeById(dec.id)!!.effectiveCents)
            assertEquals("Bolsa Pesquisa", db.incomeDao().getIncomeById(dec.id)!!.description)
            assertEquals(325_000L, db.incomeDao().getIncomeById(jan.id)!!.effectiveCents)
            assertEquals(300_000L, db.incomeDao().getIncomeById(feb.id)!!.effectiveCents)
            assertZeroForeignKeyViolations(db)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 7. NOVO IRMÃO CONCORRENTE APÓS SNAPSHOT + VALIDAÇÃO INDIVIDUAL SEM PULAR CAS
    // =========================================================================

    @Test
    fun t07_casFutureSibling_detectsNewlySpawnedSiblingAfterSnapshotAndAdvancesOwnSiblingRevision() = runBlocking {
        val db = openPhysicalDb("lote047_cas_new_sibling_and_direct.db", resetFile = true)
        try {
            val repo = FinanceRepository(db)
            val catId = repo.insertCategory("Assinaturas", "📺", "#1976D2", "expense")

            repo.insertExpense(
                description = "Streaming",
                invoiceName = null,
                amount = 50.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = dateMillis(2026, 11, 20),
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true
            )
            repo.spawnRecurringsForMonth("2026-12")
            repo.spawnRecurringsForMonth("2027-01")

            val dec = db.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
            val jan = db.expenseDao().getAllExpenses().first().single { it.month == "2027-01" }

            // Snapshot antes da materialização de fevereiro
            val decTok = repo.getExpenseVersioned(dec.id)!!.token
            val siblingSnapBeforeFeb = repo.getExpenseFutureSiblingTokens(dec.id)

            // Concorrência: outro fluxo materializa fevereiro depois do snapshot
            repo.spawnRecurringsForMonth("2027-02")
            val feb = db.expenseDao().getAllExpenses().first().single { it.month == "2027-02" }

            // Tentativa de salvar THIS_AND_FUTURE com mapa que desconhece fevereiro -> ConcurrencyConflict!
            val conflictOnFeb = repo.updateExpenseUnified(
                id = dec.id,
                expectedToken = decTok,
                description = "Streaming 4K",
                categoryId = catId,
                date = dec.date,
                notes = null,
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 7_990L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                isFixed = true,
                expectedSiblingTokens = siblingSnapBeforeFeb
            )
            assertTrue(conflictOnFeb is UpdateResult.ConcurrencyConflict)
            assertEquals(feb.id, (conflictOnFeb as UpdateResult.ConcurrencyConflict).entityId)
            assertEquals(5_000L, db.expenseDao().getExpenseById(dec.id)!!.effectiveCents)
            assertEquals(5_000L, db.expenseDao().getExpenseById(jan.id)!!.effectiveCents)
            assertEquals(5_000L, db.expenseDao().getExpenseById(feb.id)!!.effectiveCents)

            // Recarregar tokens e salvar com expectedSiblingTokens atualizado (e também testar caller direto sem mapa)
            val janRevBefore = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, jan.syncUuid)!!
            val febRevBefore = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, feb.syncUuid)!!

            val directRes = repo.updateExpenseUnified(
                id = dec.id,
                expectedToken = repo.getExpenseVersioned(dec.id)!!.token,
                description = "Streaming 4K",
                categoryId = catId,
                date = dec.date,
                notes = null,
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 7_990L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE,
                isFixed = true
            )
            assertTrue(directRes is UpdateResult.Success)

            val decRevAfter = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, dec.syncUuid)!!
            val janRevAfter = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, jan.syncUuid)!!
            val febRevAfter = db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, feb.syncUuid)!!

            assertTrue(janRevAfter.rev > janRevBefore.rev)
            assertTrue(febRevAfter.rev > febRevBefore.rev)
            assertNotEquals(decRevAfter.currentToken, janRevAfter.currentToken)
            assertNotEquals(janRevAfter.currentToken, febRevAfter.currentToken)
            assertZeroForeignKeyViolations(db)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 8. COMPOSE UI: CONFLITO CAS EM IRMÃO FUTURO EXIBE DIÁLOGO, FAZ ROLLBACK E RECARREGA TOKENS
    // =========================================================================

    @Test
    fun t08_composeUi_futureSiblingCasConflict_showsConflictDialogRollsBackAndReloadsSiblingTokens() {
        val (singletonDb, vm, decExp, janExp) = runBlocking {
            val db = AppDatabase.getDatabase(context)
            db.expenseDao().deleteAllExpenses()
            db.incomeDao().deleteAllIncomes()
            db.creditCardDao().deleteAllCreditCards()
            db.categoryDao().deleteAllCategories()
            db.syncMetadataDao().deleteAllRevisions()
            db.syncMetadataDao().deleteAllTombstones()
            context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE).edit().clear().commit()

            val catId = db.categoryDao().insertCategory(
                Category(name = "Moradia", icon = "🏠", color = "#5E35B1", type = "expense")
            )
            val model = FinanceViewModel(app)
            model.setMonth("2026-12")
            runOnMainAndAwait {
                model.addExpenseCentsSecure(
                    description = "Internet Residencial",
                    invoiceName = null,
                    amountCents = 10_000L,
                    categoryId = catId,
                    paymentMethod = "pix_debit",
                    date = dateMillis(2026, 12, 10),
                    isRecurring = true,
                    isInstallment = false,
                    totalInstallments = null,
                    isFixed = true
                )
            }
            model.setMonth("2027-01")
            waitUntilCondition { db.expenseDao().getAllExpenses().first().any { it.month == "2027-01" } }
            model.setMonth("2027-02")
            waitUntilCondition { db.expenseDao().getAllExpenses().first().any { it.month == "2027-02" } }
            model.setMonth("2026-12")

            val all = db.expenseDao().getAllExpenses().first()
            val dec = all.single { it.month == "2026-12" }
            val jan = all.single { it.month == "2027-01" }
            val loadedDec = runOnMainAndAwait { model.getExpenseVersioned(dec.id) }
            assertNotNull(loadedDec)

            data class Quad(
                val db: AppDatabase,
                val vm: FinanceViewModel,
                val dec: Expense,
                val jan: Expense
            )
            Quad(db, model, dec, jan)
        }

        val dismissCount = AtomicInteger(0)

        composeRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                TransactionFormSheet(
                    viewModel = vm,
                    editingExpense = decExp,
                    initialMode = FormEntryMode.EXPENSE,
                    onDismiss = { dismissCount.incrementAndGet() }
                )
            }
        }

        // Aguarda formulário carregar ExpectedRevisionToken + ExpectedSiblingTokens
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.mainClock.advanceTimeBy(16)
            runCatching {
                composeRule.onNodeWithTag("form_submit_button").assertIsEnabled()
                true
            }.getOrDefault(false)
        }

        // Enquanto o formulário está aberto em dezembro, outro fluxo altera JANEIRO no repositório
        runBlocking {
            val repo = FinanceRepository(singletonDb)
            val janToken = repo.getExpenseVersioned(janExp.id)!!.token
            val concurrentUpdate = repo.updateExpenseUnified(
                id = janExp.id,
                expectedToken = janToken,
                description = "Internet Residencial",
                categoryId = janExp.categoryId,
                date = janExp.date,
                notes = "Ajuste paralelo jan",
                invoiceName = null,
                isRecurring = true,
                recurrenceFrequency = "monthly",
                amountCents = 11_500L,
                paymentMethod = "pix_debit",
                creditCardId = null,
                recurrenceScope = RecurrenceEditScope.ONLY_THIS,
                isFixed = true
            )
            assertTrue(concurrentUpdate is UpdateResult.Success)
        }

        // Usuário altera o valor no formulário em dezembro para R$ 220,00 com THIS_AND_FUTURE e salva
        composeRule.onNodeWithTag("form_amount_input").performScrollTo().performTextReplacement("220,00")
        composeRule.onNodeWithTag("form_recurrence_scope_this_and_future").performScrollTo().performClick()
        composeRule.onNodeWithTag("form_submit_button").performScrollTo().performClick()

        // Deve abrir o diálogo de Conflito de Concorrência (CAS do irmão futuro) sem fechar o sheet
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.mainClock.advanceTimeBy(16)
            runCatching {
                composeRule.onNodeWithTag("form_conflict_dialog").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertEquals(0, dismissCount.get())

        // Banco deve estar intacto (rollback atômico total em dez e fev; jan mantém modificação concorrente)
        runBlocking {
            val afterConflict = singletonDb.expenseDao().getAllExpenses().first()
            assertEquals(10_000L, afterConflict.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(11_500L, afterConflict.single { it.month == "2027-01" }.effectiveCents)
            assertEquals(10_000L, afterConflict.single { it.month == "2027-02" }.effectiveCents)
        }

        // Clica "Recarregar Dados" -> recarrega token principal + expectedSiblingTokensState
        composeRule.onNodeWithTag("form_conflict_confirm_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.mainClock.advanceTimeBy(16)
            runCatching {
                composeRule.onNodeWithTag("form_conflict_dialog").assertDoesNotExist()
                true
            }.getOrDefault(false)
        }

        // Digita R$ 220,00 novamente após o reload e salva -> agora DEVE suceder em dez, jan e fev!
        composeRule.onNodeWithTag("form_amount_input").performScrollTo().performTextReplacement("220,00")
        composeRule.onNodeWithTag("form_recurrence_scope_this_and_future").performScrollTo().performClick()
        composeRule.onNodeWithTag("form_submit_button").performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.mainClock.advanceTimeBy(16)
            dismissCount.get() == 1
        }

        runBlocking {
            val afterRetry = singletonDb.expenseDao().getAllExpenses().first()
            assertEquals(22_000L, afterRetry.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(22_000L, afterRetry.single { it.month == "2027-01" }.effectiveCents)
            assertEquals(22_000L, afterRetry.single { it.month == "2027-02" }.effectiveCents)
        }
    }
}
