package com.example

import android.app.Application
import android.content.Context
import android.content.res.XmlResourceParser
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.BackupFormat
import com.example.database.CreditCard
import com.example.database.CsvDuplicateReason
import com.example.database.CsvImportAnalyzer
import com.example.database.DatabaseBackupManager
import com.example.database.Expense
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.FinancialGoal
import com.example.database.Income
import com.example.database.ReportExporter
import com.example.database.effectiveCents
import com.example.domain.CategorySuggester
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.FinancialAnalyticsEngine
import com.example.domain.PtBrDateUtils
import com.example.domain.SplitParticipantDraft
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StabilizationPhase2RobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @After
    fun tearDownSingletonDatabase() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getDatabase(context)
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.creditCardDao().deleteAllCreditCards()
        db.budgetDao().deleteAllBudgets()
        db.financialGoalDao().deleteAllGoals()
    }

    private fun createInMemoryDb(): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    // =========================================================================
    // 1. CARTÕES DE CRÉDITO — SEM ASSOCIAÇÃO SILENCIOSA EM MASSA
    // =========================================================================

    @Test
    fun `credit cards never auto-assign historical unassigned purchases to Nubank and respect cleared default card`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val singletonDb = AppDatabase.getDatabase(context)
        val repo = FinanceRepository(singletonDb)

        singletonDb.expenseDao().deleteAllExpenses()
        singletonDb.creditCardDao().deleteAllCreditCards()
        repo.prepopulateCategories(context)
        val nubankId = repo.insertCreditCard("Nubank", "#8A05BE")
        val interId = repo.insertCreditCard("Inter", "#FF7A00")
        val interCard = singletonDb.creditCardDao().getCreditCardById(interId)!!
        val nubankCard = singletonDb.creditCardDao().getCreditCardById(nubankId)!!
        val catId = singletonDb.categoryDao().getAllCategories().first().first { it.type == "expense" }.id

        // Insert 2 legacy unassigned credit card expenses + 1 assigned to Inter
        val legacyUnassigned1Id = singletonDb.expenseDao().insertExpense(
            Expense(
                description = "Compra Antiga Sem Cartão 1",
                amount = 120.00,
                amountCents = 12_000L,
                categoryId = catId,
                paymentMethod = "credit_card",
                creditCardId = null,
                creditCardName = null,
                date = 1730649600000L,
                month = "2026-12"
            )
        )
        val legacyUnassigned2Id = singletonDb.expenseDao().insertExpense(
            Expense(
                description = "Compra Antiga Sem Cartão 2",
                amount = 85.50,
                amountCents = 8_550L,
                categoryId = catId,
                paymentMethod = "credit_card",
                creditCardId = null,
                creditCardName = null,
                date = 1730649600000L,
                month = "2026-12"
            )
        )
        val interExpenseId = singletonDb.expenseDao().insertExpense(
            Expense(
                description = "Assinatura Inter",
                amount = 49.90,
                amountCents = 4_990L,
                categoryId = catId,
                paymentMethod = "credit_card",
                creditCardId = interCard.id,
                creditCardName = interCard.name,
                date = 1730649600000L,
                month = "2026-12"
            )
        )

        // Instantiate FinanceViewModel (triggers init block)
        val vm1 = FinanceViewModel(context)
        delay(250)

        // Verify neither unassigned historical expense was mutated to Nubank, and Inter stayed Inter
        val exp1AfterInit = singletonDb.expenseDao().getExpenseById(legacyUnassigned1Id)!!
        val exp2AfterInit = singletonDb.expenseDao().getExpenseById(legacyUnassigned2Id)!!
        val interAfterInit = singletonDb.expenseDao().getExpenseById(interExpenseId)!!

        assertNull(exp1AfterInit.creditCardId)
        assertNull(exp1AfterInit.creditCardName)
        assertNull(exp2AfterInit.creditCardId)
        assertEquals(interCard.id, interAfterInit.creditCardId)
        assertEquals("Inter", interAfterInit.creditCardName)

        // User explicitly clears default card -> must persist across ViewModel recreation
        vm1.setDefaultCreditCard(null)
        assertNull(vm1.defaultCreditCardId.value)

        val vm2 = FinanceViewModel(context)
        delay(200)
        assertNull(vm2.defaultCreditCardId.value)

        // User reviews and assigns ONLY legacyUnassigned1Id to Nubank -> legacyUnassigned2Id stays untouched
        repo.assignCreditCardToSingleExpense(legacyUnassigned1Id, nubankCard)
        val exp1Reviewed = singletonDb.expenseDao().getExpenseById(legacyUnassigned1Id)!!
        val exp2Untouched = singletonDb.expenseDao().getExpenseById(legacyUnassigned2Id)!!

        assertEquals(nubankCard.id, exp1Reviewed.creditCardId)
        assertEquals("Nubank", exp1Reviewed.creditCardName)
        assertEquals("2026-12", exp1Reviewed.month)
        assertNull(exp2Untouched.creditCardId)
    }

    // =========================================================================
    // 2. METAS FINANCEIRAS & HISTÓRICO DE APORTES (MIGRATION 7 -> 8 + TRANSAÇÕES)
    // =========================================================================

    @Test
    fun `migration 7 to 8 preserves legacy goal savedCents without fake contributions and recalculates contributions atomically`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v7_to_v8_test_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create a real v7 database with an existing FinancialGoal that already had R$ 1.500,00 saved
        val rawV7 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV7.execSQL("CREATE TABLE `categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `color` TEXT NOT NULL, `type` TEXT NOT NULL, `parentId` INTEGER, `syncUuid` TEXT NOT NULL)")
            rawV7.execSQL("CREATE INDEX `index_categories_type` ON `categories` (`type`)")
            rawV7.execSQL("CREATE INDEX `index_categories_parentId` ON `categories` (`parentId`)")
            rawV7.execSQL("CREATE INDEX `index_categories_syncUuid` ON `categories` (`syncUuid`)")

            rawV7.execSQL("CREATE TABLE `credit_cards` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `color` TEXT NOT NULL, `closingDay` INTEGER, `dueDay` INTEGER, `creditLimitCents` INTEGER, `syncUuid` TEXT NOT NULL)")
            rawV7.execSQL("CREATE INDEX `index_credit_cards_syncUuid` ON `credit_cards` (`syncUuid`)")

            rawV7.execSQL(
                """
                CREATE TABLE `expenses` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `description` TEXT NOT NULL,
                    `invoiceName` TEXT,
                    `amount` REAL NOT NULL,
                    `categoryId` INTEGER NOT NULL,
                    `paymentMethod` TEXT NOT NULL,
                    `date` INTEGER NOT NULL,
                    `month` TEXT NOT NULL,
                    `isInstallment` INTEGER NOT NULL,
                    `isRecurring` INTEGER NOT NULL,
                    `currentInstallment` INTEGER,
                    `totalInstallments` INTEGER,
                    `masterExpenseId` INTEGER,
                    `originalRecurringExpenseId` INTEGER,
                    `creditCardId` INTEGER,
                    `creditCardName` TEXT,
                    `amountCents` INTEGER NOT NULL,
                    `notes` TEXT,
                    `isFixed` INTEGER NOT NULL,
                    `recurrenceFrequency` TEXT NOT NULL,
                    `splitWithPerson` TEXT,
                    `splitSharePercent` INTEGER,
                    `syncUuid` TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawV7.execSQL("CREATE INDEX `index_expenses_month` ON `expenses` (`month`)")
            rawV7.execSQL("CREATE INDEX `index_expenses_date` ON `expenses` (`date`)")
            rawV7.execSQL("CREATE INDEX `index_expenses_categoryId` ON `expenses` (`categoryId`)")
            rawV7.execSQL("CREATE INDEX `index_expenses_creditCardId` ON `expenses` (`creditCardId`)")
            rawV7.execSQL("CREATE INDEX `index_expenses_masterExpenseId` ON `expenses` (`masterExpenseId`)")
            rawV7.execSQL("CREATE INDEX `index_expenses_originalRecurringExpenseId` ON `expenses` (`originalRecurringExpenseId`)")
            rawV7.execSQL("CREATE INDEX `index_expenses_syncUuid` ON `expenses` (`syncUuid`)")

            rawV7.execSQL(
                """
                CREATE TABLE `incomes` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `description` TEXT NOT NULL,
                    `amount` REAL NOT NULL,
                    `date` INTEGER NOT NULL,
                    `month` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `frequency` TEXT NOT NULL,
                    `isRecurring` INTEGER NOT NULL,
                    `originalRecurringIncomeId` INTEGER,
                    `notes` TEXT,
                    `amountCents` INTEGER NOT NULL,
                    `categoryId` INTEGER,
                    `syncUuid` TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawV7.execSQL("CREATE INDEX `index_incomes_month` ON `incomes` (`month`)")
            rawV7.execSQL("CREATE INDEX `index_incomes_date` ON `incomes` (`date`)")
            rawV7.execSQL("CREATE INDEX `index_incomes_categoryId` ON `incomes` (`categoryId`)")
            rawV7.execSQL("CREATE INDEX `index_incomes_originalRecurringIncomeId` ON `incomes` (`originalRecurringIncomeId`)")
            rawV7.execSQL("CREATE INDEX `index_incomes_syncUuid` ON `incomes` (`syncUuid`)")

            rawV7.execSQL("CREATE TABLE `expense_reminders` (`expenseId` INTEGER NOT NULL, `reminderDay` INTEGER NOT NULL, `reminderHour` INTEGER NOT NULL, `reminderMinute` INTEGER NOT NULL, `isEnabled` INTEGER NOT NULL, PRIMARY KEY(`expenseId`))")

            rawV7.execSQL("CREATE TABLE `budgets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `yearMonth` TEXT NOT NULL, `categoryId` INTEGER, `limitCents` INTEGER NOT NULL, `alertThresholdPercent` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)")
            rawV7.execSQL("CREATE INDEX `index_budgets_yearMonth` ON `budgets` (`yearMonth`)")
            rawV7.execSQL("CREATE INDEX `index_budgets_categoryId` ON `budgets` (`categoryId`)")
            rawV7.execSQL("CREATE INDEX `index_budgets_syncUuid` ON `budgets` (`syncUuid`)")

            rawV7.execSQL("CREATE TABLE `financial_goals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `targetCents` INTEGER NOT NULL, `savedCents` INTEGER NOT NULL, `deadlineDate` INTEGER, `icon` TEXT NOT NULL, `color` TEXT NOT NULL, `notes` TEXT, `isCompleted` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)")
            rawV7.execSQL("CREATE INDEX `index_financial_goals_syncUuid` ON `financial_goals` (`syncUuid`)")

            rawV7.execSQL("CREATE TABLE `payment_methods` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `code` TEXT NOT NULL, `label` TEXT NOT NULL, `icon` TEXT NOT NULL, `isCardBased` INTEGER NOT NULL, `isSplitPartner` INTEGER NOT NULL, `isEnabled` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)")
            rawV7.execSQL("CREATE INDEX `index_payment_methods_code` ON `payment_methods` (`code`)")
            rawV7.execSQL("CREATE INDEX `index_payment_methods_syncUuid` ON `payment_methods` (`syncUuid`)")

            rawV7.execSQL(
                "INSERT INTO `financial_goals` VALUES (1, 'Reserva de Emergência', 500000, 150000, NULL, '🎯', '#7654D6', 'Meta legada', 0, 'goal-v7-1')"
            )
            rawV7.version = 7
        } finally {
            rawV7.close()
        }

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10
            )
            .allowMainThreadQueries()
            .build()

        try {
            val repo = FinanceRepository(migratedDb)
            val legacyGoal = migratedDb.financialGoalDao().getGoalById(1L)!!
            val initialContribs = migratedDb.goalContributionDao().getContributionsForGoalOnce(1L)

            // Preserved R$ 1.500,00 (150_000L) in initialSavedCents with 0 fake contributions
            assertEquals(150_000L, legacyGoal.savedCents)
            assertEquals(150_000L, legacyGoal.initialSavedCents)
            assertTrue(initialContribs.isEmpty())

            // Add 2 contributions: R$ 500,00 (50_000L) and R$ 750,50 (75_050L)
            val c1Id = repo.addGoalContribution(1L, 50_000L, 1730736000000L, "Aporte Novembro")
            val c2Id = repo.addGoalContribution(1L, 75_050L, 1733328000000L, "13º Salário")

            val afterAdd = migratedDb.financialGoalDao().getGoalById(1L)!!
            assertEquals(275_050L, afterAdd.savedCents)
            assertEquals(2, migratedDb.goalContributionDao().getContributionsForGoalOnce(1L).size)

            // Edit 1st contribution from R$ 500,00 (50_000L) to R$ 800,00 (80_000L)
            val c1Stored = migratedDb.goalContributionDao().getContributionById(c1Id)!!
            repo.updateGoalContribution(c1Stored.copy(amountCents = 80_000L, notes = "Aporte Novembro Ajustado"))

            val afterEdit = migratedDb.financialGoalDao().getGoalById(1L)!!
            assertEquals(305_050L, afterEdit.savedCents)

            // Delete 2nd contribution (75_050L) -> exact balance 150_000L + 80_000L = 230_000L
            repo.deleteGoalContribution(c2Id)
            val afterDelete = migratedDb.financialGoalDao().getGoalById(1L)!!
            assertEquals(230_000L, afterDelete.savedCents)
            assertEquals(150_000L, afterDelete.initialSavedCents)
            assertEquals(1, migratedDb.goalContributionDao().getContributionsForGoalOnce(1L).size)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    // =========================================================================
    // 3. DIVISÃO DE DESPESAS MULTI-PARTICIPANTES & ACERTOS
    // =========================================================================

    @Test
    fun `multi-participant split distributes exact cents tracks settlements and preserves original expense and legacy splits`() = runBlocking {
        val db = createInMemoryDb()
        try {
            val repo = FinanceRepository(db)
            repo.prepopulateCategories()
            val catId = db.categoryDao().getAllCategories().first().first { it.type == "expense" }.id

            // 1. Prompt scenario: R$ 300,00 (30_000L) paid by Participante 1, split equally among 3
            val threeEqual = ExpenseSplitCalculator.buildEqualSplit(
                totalCents = 30_000L,
                participantNames = listOf("Participante 1", "Participante 2", "Participante 3"),
                payerIndex = 0
            )
            assertEquals(listOf(10_000L, 10_000L, 10_000L), threeEqual.map { it.amountCents })
            assertEquals(30_000L, threeEqual.sumOf { it.amountCents })

            val initialSummary = ExpenseSplitCalculator.summarize(30_000L, threeEqual)
            assertEquals("Participante 1", initialSummary.payerName)
            assertEquals(20_000L, initialSummary.pendingReimbursementCents) // R$ 200,00 pending

            // 2. Non-divisible cent remainder: R$ 100,00 (10_000L) / 3 -> [3_334L, 3_333L, 3_333L]
            val remainderSplit = ExpenseSplitCalculator.buildEqualSplit(
                totalCents = 10_000L,
                participantNames = listOf("Ana", "Bruno", "Carla"),
                payerIndex = 0
            )
            assertEquals(listOf(3_334L, 3_333L, 3_333L), remainderSplit.map { it.amountCents })
            assertEquals(10_000L, remainderSplit.sumOf { it.amountCents })

            // Percentage split with basis points summing to 100.00%
            val pctSplit = ExpenseSplitCalculator.buildPercentageSplit(
                totalCents = 10_000L,
                drafts = listOf(
                    SplitParticipantDraft("Ana", isPayer = true, shareBasisPoints = 5000),
                    SplitParticipantDraft("Bruno", isPayer = false, shareBasisPoints = 3000),
                    SplitParticipantDraft("Carla", isPayer = false, shareBasisPoints = 2000)
                )
            )
            assertEquals(listOf(5_000L, 3_000L, 2_000L), pctSplit.map { it.amountCents })
            assertEquals(10_000L, pctSplit.sumOf { it.amountCents })

            // 3. Persist in Room & mark settlement without mutating original expense amount
            val sharedExpId = repo.insertExpense(
                description = "Churrasco Fim de Semana",
                invoiceName = null,
                amount = 300.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = 1730649600000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                paidByName = "Participante 1",
                splitParticipants = threeEqual
            )

            // Legacy expense with splitWithPerson must remain untouched
            val legacyExpId = repo.insertExpense(
                description = "Conta Antiga Poli",
                invoiceName = null,
                amount = 90.00,
                categoryId = catId,
                paymentMethod = "poli",
                date = 1730649600000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                splitWithPerson = "Poli",
                splitSharePercent = 50
            )

            val storedParticipants = repo.getSplitParticipantsForExpenseOnce(sharedExpId)
            assertEquals(3, storedParticipants.size)
            val p2 = storedParticipants.first { it.participantName == "Participante 2" }
            assertFalse(p2.isSettled)

            repo.setSplitParticipantSettled(p2.id, true, 1730822400000L)

            val updatedParticipants = repo.getSplitParticipantsForExpenseOnce(sharedExpId)
            val updatedSummary = ExpenseSplitCalculator.summarize(30_000L, updatedParticipants)
            assertEquals(10_000L, updatedSummary.pendingReimbursementCents) // Only Participante 3 pending (R$ 100,00)
            assertTrue(updatedParticipants.first { it.id == p2.id }.isSettled)
            assertEquals(1730822400000L, updatedParticipants.first { it.id == p2.id }.settledAtMillis)

            // Original expense totalCents untouched, legacy Poli expense has 0 rows in expense_split_participants
            assertEquals(30_000L, db.expenseDao().getExpenseById(sharedExpId)!!.effectiveCents)
            assertTrue(repo.getSplitParticipantsForExpenseOnce(legacyExpId).isEmpty())
            assertEquals("Poli", db.expenseDao().getExpenseById(legacyExpId)!!.splitWithPerson)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 4. IMPORTAÇÃO CSV & PREVENÇÃO DETERMINÍSTICA DE DUPLICIDADE
    // =========================================================================

    @Test
    fun `csv import analyzer prevents duplicates on re-import while preserving two legitimate identical purchases in same file`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb()
        try {
            val repo = FinanceRepository(db)
            repo.prepopulateCategories()
            val exporter = ReportExporter(context, db)
            val analyzer = CsvImportAnalyzer(db)

            // CSV containing TWO legitimate identical coffee purchases on the same day + 1 salary income
            val csvWithTwinPurchases = """
                TIPO,DESCRICAO,NOME_FATURA,VALOR_REAIS,VALOR_CENTAVOS,CATEGORIA_ID,CATEGORIA_NOME,FORMA_PAGAMENTO,CARTAO,DATA_DD_MM_AAAA,TIMESTAMP,COMPETENCIA,PARCELA_ATUAL,TOTAL_PARCELAS,RECORRENTE,DIVIDIDO_COM,OBSERVACOES
                "DESPESA","Café Expresso","","15.9","1590","1","Alimentação","pix_debit","","04-11-2026","1762268400000","2026-11","","","false","","Manhã"
                "DESPESA","Café Expresso","","15.9","1590","1","Alimentação","pix_debit","","04-11-2026","1762268400000","2026-11","","","false","","Tarde"
                "RECEITA","Salário","","3200.0","320000","0","Salário","receita","","04-11-2026","1762268400000","2026-11","","","false","",""
            """.trimIndent()

            // First import: both identical coffee purchases must be accepted as distinct occurrences (ord=1, ord=2)
            val firstPass = analyzer.analyze(ByteArrayInputStream(csvWithTwinPurchases.toByteArray(Charsets.UTF_8)))
            assertEquals(3, firstPass.uniqueRecords.size)
            assertEquals(0, firstPass.duplicateCandidates.size)

            val firstCommit = analyzer.commit(firstPass, importDuplicates = false)
            assertEquals(3, firstCommit.importedCount)
            assertEquals(2, db.expenseDao().getAllExpenses().first().size)
            assertEquals(1, db.incomeDao().getAllIncomes().first().size)

            // Second import of the EXACT same CSV: all 3 must be flagged as duplicates!
            val secondPass = analyzer.analyze(ByteArrayInputStream(csvWithTwinPurchases.toByteArray(Charsets.UTF_8)))
            assertEquals(0, secondPass.uniqueRecords.size)
            assertEquals(3, secondPass.duplicateCandidates.size)
            assertTrue(secondPass.duplicateCandidates.all { it.duplicateReason == CsvDuplicateReason.CONTENT_HASH_MATCH })

            // Ignoring duplicates imports 0 new records and deletes 0 existing records
            val secondCommitIgnored = analyzer.commit(secondPass, importDuplicates = false)
            assertEquals(0, secondCommitIgnored.importedCount)
            assertEquals(3, secondCommitIgnored.skippedDuplicatesCount)
            assertEquals(2, db.expenseDao().getAllExpenses().first().size)

            // Export CSV from database (includes ID_ORIGEM) and re-analyze -> ORIGIN_ID_MATCH
            val outCsv = ByteArrayOutputStream()
            assertTrue(exporter.exportCsv(outCsv))
            val exportedPass = analyzer.analyze(ByteArrayInputStream(outCsv.toByteArray()))
            assertEquals(3, exportedPass.duplicateCandidates.size)
            assertTrue(exportedPass.duplicateCandidates.all { it.duplicateReason == CsvDuplicateReason.ORIGIN_ID_MATCH })

            // Explicit user override ("Importar mesmo assim") for 1 selected row works without deleting existing rows
            val singleRowNumber = secondPass.duplicateCandidates.first().rowNumber
            val overrideCommit = analyzer.commit(
                secondPass,
                importDuplicates = false,
                selectedDuplicateRowNumbers = setOf(singleRowNumber)
            )
            assertEquals(1, overrideCommit.importedCount)
            assertEquals(3, db.expenseDao().getAllExpenses().first().size)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 5. BACKUP CRIPTOGRAFADO V8, CACHE TEMPORÁRIO & REGRAS DE EXTRAÇÃO
    // =========================================================================

    @Test
    fun `encrypted v8 json backup preserves goal contributions and split participants and cache cleanup purges stale files`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceDb = createInMemoryDb()
        val targetDb = createInMemoryDb()
        val backupUriFile = File(context.cacheDir, "test_v8_encrypted_backup.json")

        try {
            val sourceRepo = FinanceRepository(sourceDb)
            sourceRepo.prepopulateCategories()
            val catId = sourceDb.categoryDao().getAllCategories().first().first { it.type == "expense" }.id

            val goalId = sourceRepo.saveFinancialGoal(
                FinancialGoal(title = "Viagem Japão", targetCents = 1_000_000L, savedCents = 200_000L, initialSavedCents = 200_000L)
            )
            sourceRepo.addGoalContribution(goalId, 55_000L, 1762268400000L, "Bônus")

            val splits = ExpenseSplitCalculator.buildEqualSplit(
                totalCents = 15_000L,
                participantNames = listOf("Brunno", "Poli", "Mainha"),
                payerIndex = 0
            )
            sourceRepo.insertExpense(
                description = "Almoço Domingo",
                invoiceName = null,
                amount = 150.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = 1762268400000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                paidByName = "Brunno",
                splitParticipants = splits
            )

            val sourceBackup = DatabaseBackupManager(context, sourceDb)
            val exportRes = sourceBackup.exportToUri(
                uri = android.net.Uri.fromFile(backupUriFile),
                format = BackupFormat.JSON,
                password = "SenhaForte#2026"
            )
            assertTrue(exportRes.success)

            val targetBackup = DatabaseBackupManager(context, targetDb)
            val wrongPassRes = targetBackup.importFromUri(
                uri = android.net.Uri.fromFile(backupUriFile),
                replaceExisting = true,
                password = "SenhaErrada"
            )
            assertFalse(wrongPassRes.success)

            val restoreRes = targetBackup.importFromUri(
                uri = android.net.Uri.fromFile(backupUriFile),
                replaceExisting = true,
                password = "SenhaForte#2026"
            )
            assertTrue(restoreRes.success)

            val restoredGoals = targetDb.financialGoalDao().getAllGoals().first()
            assertEquals(1, restoredGoals.size)
            assertEquals(255_000L, restoredGoals.first().savedCents)
            assertEquals(200_000L, restoredGoals.first().initialSavedCents)
            assertEquals(1, targetDb.goalContributionDao().getAllContributions().first().size)
            assertEquals(3, targetDb.expenseSplitDao().getAllSplitParticipants().first().size)

            // Re-importing in merge mode (replaceExisting = false) is idempotent
            val mergeRes = targetBackup.importFromUri(
                uri = android.net.Uri.fromFile(backupUriFile),
                replaceExisting = false,
                password = "SenhaForte#2026"
            )
            assertTrue(mergeRes.success)
            assertEquals(1, targetDb.goalContributionDao().getAllContributions().first().size)
            assertEquals(3, targetDb.expenseSplitDao().getAllSplitParticipants().first().size)

            // Verify stale cache cleanup
            val cacheBackupDir = File(context.cacheDir, "backups").apply { mkdirs() }
            val staleFile = File(cacheBackupDir, "stale_report.pdf").apply {
                writeText("stale")
                setLastModified(System.currentTimeMillis() - 7_200_000L) // 2 hours ago
            }
            val freshFile = File(cacheBackupDir, "fresh_report.pdf").apply {
                writeText("fresh")
                setLastModified(System.currentTimeMillis())
            }
            ReportExporter.cleanupStaleExportCache(context, maxAgeMillis = 3_600_000L)
            assertFalse(staleFile.exists())
            assertTrue(freshFile.exists())
            freshFile.delete()

            // Verify backup_rules.xml excludes database & expenses_prefs.xml
            val excludedPaths = mutableListOf<Pair<String, String>>()
            val parser = context.resources.getXml(R.xml.backup_rules)
            while (parser.eventType != XmlResourceParser.END_DOCUMENT) {
                if (parser.eventType == XmlResourceParser.START_TAG && parser.name == "exclude") {
                    val domain = parser.getAttributeValue(null, "domain").orEmpty()
                    val path = parser.getAttributeValue(null, "path").orEmpty()
                    excludedPaths.add(domain to path)
                }
                parser.next()
            }
            parser.close()
            assertTrue(excludedPaths.contains("database" to "."))
            assertTrue(excludedPaths.contains("sharedpref" to "expenses_prefs.xml"))
        } finally {
            sourceDb.close()
            targetDb.close()
            backupUriFile.delete()
        }
    }

    // =========================================================================
    // 6. WIDGET ANDROID DE LANÇAMENTO RÁPIDO (PIX / DÉBITO -> ROOM V8)
    // =========================================================================

    @Test
    fun `quick add widget activity suggests category saves pix debit expense in Room and updates monthly balance`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getDatabase(context)
        val repo = FinanceRepository(db)
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        repo.prepopulateCategories(context)

        val currentMonth = PtBrDateUtils.currentYearMonth()
        db.incomeDao().insertIncome(
            Income(
                description = "Salário Base",
                amount = 5000.00,
                amountCents = 500_000L,
                date = System.currentTimeMillis(),
                month = currentMonth,
                category = "salary",
                frequency = "once"
            )
        )

        ActivityScenario.launch(QuickAddActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("quick_add_dialog_card").assertIsDisplayed()
            composeRule.onNodeWithTag("quick_add_amount_input").performTextInput("42,50")
            composeRule.onNodeWithTag("quick_add_description_input").performTextInput("Padaria Central")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("quick_add_submit_btn").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runBlocking {
                    db.expenseDao().getAllExpenses().first().isNotEmpty()
                }
            }
        }

        val savedExpenses = db.expenseDao().getAllExpenses().first()
        assertEquals(1, savedExpenses.size)
        val saved = savedExpenses.first()
        assertEquals(4_250L, saved.effectiveCents)
        assertEquals("pix_debit", saved.paymentMethod)
        assertEquals(currentMonth, saved.month)

        val alimentacaoCat = db.categoryDao().getAllCategories().first().find { it.name == "Alimentação" }
        assertNotNull(alimentacaoCat)
        assertEquals(alimentacaoCat!!.id, saved.categoryId)

        // Verify CategorySuggester prioritizes user history as well
        val suggestedFromHistory = CategorySuggester.suggestExpenseCategory(
            description = "Padaria Central",
            categories = db.categoryDao().getAllCategories().first(),
            historicalExpenses = savedExpenses
        )
        assertEquals(alimentacaoCat.id, suggestedFromHistory?.id)

        // Verify monthly balance reflects the widget expense immediately (500_000L - 4_250L = 495_750L)
        val summary = FinancialAnalyticsEngine.buildExecutiveSummary(
            selectedMonth = currentMonth,
            allExpenses = savedExpenses,
            allIncomes = db.incomeDao().getAllIncomes().first(),
            budgets = emptyList()
        )
        assertEquals(495_750L, summary.netBalanceCents)
    }

    // =========================================================================
    // 7. EXPORTAÇÃO DE RELATÓRIOS PNG (MENSAL E ANUAL) + PRESERVAÇÃO PDF/CSV
    // =========================================================================

    @Test
    fun `report exporter generates valid 1080px PNG monthly and annual reports while preserving PDF and CSV`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb()
        try {
            val repo = FinanceRepository(db)
            repo.prepopulateCategories()
            val catId = db.categoryDao().getAllCategories().first().first { it.type == "expense" }.id

            db.incomeDao().insertIncome(
                Income(
                    description = "Salário Novembro",
                    amount = 6500.00,
                    amountCents = 650_000L,
                    date = 1762268400000L,
                    month = "2026-11",
                    category = "salary",
                    frequency = "monthly",
                    isRecurring = true
                )
            )
            db.expenseDao().insertExpense(
                Expense(
                    description = "Supermercado Mensal",
                    amount = 1240.90,
                    amountCents = 124_090L,
                    categoryId = catId,
                    paymentMethod = "pix_debit",
                    date = 1762268400000L,
                    month = "2026-11"
                )
            )

            val exporter = ReportExporter(context, db)

            // 1. Monthly PNG
            val monthlyPngUri = exporter.createPngFinancialReportUri("2026-11", "Relatório Mensal Novembro de 2026")
            assertNotNull(monthlyPngUri)
            val monthlyPngFile = File(File(context.cacheDir, "backups"), "relatorio_financeiro_2026-11.png")
            assertTrue(monthlyPngFile.exists())
            assertTrue(monthlyPngFile.length() > 1024L)

            val pngHeader = monthlyPngFile.inputStream().use { stream ->
                ByteArray(4).also { stream.read(it) }
            }
            // PNG magic signature: 89 50 4E 47
            assertEquals(0x89.toByte(), pngHeader[0])
            assertEquals(0x50.toByte(), pngHeader[1])
            assertEquals(0x4E.toByte(), pngHeader[2])
            assertEquals(0x47.toByte(), pngHeader[3])

            val decodedMonthly = BitmapFactory.decodeFile(monthlyPngFile.absolutePath)
            assertNotNull(decodedMonthly)
            assertEquals(1080, decodedMonthly.width)
            assertTrue(decodedMonthly.height >= 1000)

            // 2. Annual PNG
            val annualPngUri = exporter.createPngFinancialReportUri("2026", "Relatório Anual 2026")
            assertNotNull(annualPngUri)
            val annualPngFile = File(File(context.cacheDir, "backups"), "relatorio_financeiro_2026.png")
            assertTrue(annualPngFile.exists())
            val decodedAnnual = BitmapFactory.decodeFile(annualPngFile.absolutePath)
            assertNotNull(decodedAnnual)
            assertEquals(1080, decodedAnnual.width)

            // 3. PDF & CSV remain fully functional alongside PNG
            val monthlyPdfUri = exporter.createPdfFinancialReportUri("2026-11", "Relatório Mensal Novembro de 2026")
            assertNotNull("PDF generation failed: ${exporter.lastExportError}", monthlyPdfUri)
            val pdfFile = File(File(context.cacheDir, "backups"), "relatorio_financeiro_2026-11.pdf")
            assertTrue(pdfFile.exists())
            val pdfMagic = pdfFile.inputStream().use { s -> ByteArray(4).also { s.read(it) } }.toString(Charsets.US_ASCII)
            assertEquals("%PDF", pdfMagic)

            val csvOut = ByteArrayOutputStream()
            assertTrue(exporter.exportCsv(csvOut, onlyMonth = "2026-11"))
            val csvText = csvOut.toString(Charsets.UTF_8.name())
            assertTrue(csvText.contains("Supermercado Mensal"))
            assertTrue(csvText.contains("124090"))
            assertTrue(csvText.contains("ID_ORIGEM"))
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 8. LOTE 1 — MIGRAÇÃO ROOM 8 -> 9 E ÍNDICES NÃO ÚNICOS EM originId
    // =========================================================================

    @Test
    fun `migration 8 to 9 creates non-unique originId indices on physical v8 database and preserves all records`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v8_to_v9_test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // 1. Build a real physical v8 SQLite database (exact v8 DDL, without originId indices)
        val rawV8 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV8.execSQL("PRAGMA foreign_keys = ON")

            rawV8.execSQL(
                "CREATE TABLE `categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `color` TEXT NOT NULL, `type` TEXT NOT NULL, `parentId` INTEGER, `syncUuid` TEXT NOT NULL)"
            )
            rawV8.execSQL("CREATE INDEX `index_categories_type` ON `categories` (`type`)")
            rawV8.execSQL("CREATE INDEX `index_categories_parentId` ON `categories` (`parentId`)")
            rawV8.execSQL("CREATE INDEX `index_categories_syncUuid` ON `categories` (`syncUuid`)")

            rawV8.execSQL(
                "CREATE TABLE `credit_cards` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `color` TEXT NOT NULL, `closingDay` INTEGER, `dueDay` INTEGER, `creditLimitCents` INTEGER, `syncUuid` TEXT NOT NULL)"
            )
            rawV8.execSQL("CREATE INDEX `index_credit_cards_syncUuid` ON `credit_cards` (`syncUuid`)")

            rawV8.execSQL(
                "CREATE TABLE `expenses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `description` TEXT NOT NULL, `invoiceName` TEXT, `amount` REAL NOT NULL, `categoryId` INTEGER NOT NULL, `paymentMethod` TEXT NOT NULL, `date` INTEGER NOT NULL, `month` TEXT NOT NULL, `isInstallment` INTEGER NOT NULL, `isRecurring` INTEGER NOT NULL, `currentInstallment` INTEGER, `totalInstallments` INTEGER, `masterExpenseId` INTEGER, `originalRecurringExpenseId` INTEGER, `creditCardId` INTEGER, `creditCardName` TEXT, `amountCents` INTEGER NOT NULL, `notes` TEXT, `isFixed` INTEGER NOT NULL, `recurrenceFrequency` TEXT NOT NULL, `splitWithPerson` TEXT, `splitSharePercent` INTEGER, `syncUuid` TEXT NOT NULL, `paidByName` TEXT, `originId` TEXT, `importContentHash` TEXT)"
            )
            rawV8.execSQL("CREATE INDEX `index_expenses_month` ON `expenses` (`month`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_date` ON `expenses` (`date`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_categoryId` ON `expenses` (`categoryId`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_creditCardId` ON `expenses` (`creditCardId`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_masterExpenseId` ON `expenses` (`masterExpenseId`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_originalRecurringExpenseId` ON `expenses` (`originalRecurringExpenseId`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_syncUuid` ON `expenses` (`syncUuid`)")
            rawV8.execSQL("CREATE INDEX `index_expenses_importContentHash` ON `expenses` (`importContentHash`)")

            rawV8.execSQL(
                "CREATE TABLE `incomes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `description` TEXT NOT NULL, `amount` REAL NOT NULL, `date` INTEGER NOT NULL, `month` TEXT NOT NULL, `category` TEXT NOT NULL, `frequency` TEXT NOT NULL, `isRecurring` INTEGER NOT NULL, `originalRecurringIncomeId` INTEGER, `notes` TEXT, `amountCents` INTEGER NOT NULL, `categoryId` INTEGER, `syncUuid` TEXT NOT NULL, `originId` TEXT, `importContentHash` TEXT)"
            )
            rawV8.execSQL("CREATE INDEX `index_incomes_month` ON `incomes` (`month`)")
            rawV8.execSQL("CREATE INDEX `index_incomes_date` ON `incomes` (`date`)")
            rawV8.execSQL("CREATE INDEX `index_incomes_categoryId` ON `incomes` (`categoryId`)")
            rawV8.execSQL("CREATE INDEX `index_incomes_originalRecurringIncomeId` ON `incomes` (`originalRecurringIncomeId`)")
            rawV8.execSQL("CREATE INDEX `index_incomes_syncUuid` ON `incomes` (`syncUuid`)")
            rawV8.execSQL("CREATE INDEX `index_incomes_importContentHash` ON `incomes` (`importContentHash`)")

            rawV8.execSQL(
                "CREATE TABLE `expense_reminders` (`expenseId` INTEGER NOT NULL, `reminderDay` INTEGER NOT NULL, `reminderHour` INTEGER NOT NULL, `reminderMinute` INTEGER NOT NULL, `isEnabled` INTEGER NOT NULL, PRIMARY KEY(`expenseId`))"
            )

            rawV8.execSQL(
                "CREATE TABLE `budgets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `yearMonth` TEXT NOT NULL, `categoryId` INTEGER, `limitCents` INTEGER NOT NULL, `alertThresholdPercent` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)"
            )
            rawV8.execSQL("CREATE INDEX `index_budgets_yearMonth` ON `budgets` (`yearMonth`)")
            rawV8.execSQL("CREATE INDEX `index_budgets_categoryId` ON `budgets` (`categoryId`)")
            rawV8.execSQL("CREATE INDEX `index_budgets_syncUuid` ON `budgets` (`syncUuid`)")

            rawV8.execSQL(
                "CREATE TABLE `financial_goals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `targetCents` INTEGER NOT NULL, `savedCents` INTEGER NOT NULL, `deadlineDate` INTEGER, `icon` TEXT NOT NULL, `color` TEXT NOT NULL, `notes` TEXT, `isCompleted` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL, `initialSavedCents` INTEGER NOT NULL DEFAULT 0)"
            )
            rawV8.execSQL("CREATE INDEX `index_financial_goals_syncUuid` ON `financial_goals` (`syncUuid`)")

            rawV8.execSQL(
                "CREATE TABLE `goal_contributions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `goalId` INTEGER NOT NULL, `amountCents` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL, `notes` TEXT, `createdAtMillis` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL, FOREIGN KEY(`goalId`) REFERENCES `financial_goals`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
            rawV8.execSQL("CREATE INDEX `index_goal_contributions_goalId` ON `goal_contributions` (`goalId`)")
            rawV8.execSQL("CREATE INDEX `index_goal_contributions_syncUuid` ON `goal_contributions` (`syncUuid`)")

            rawV8.execSQL(
                "CREATE TABLE `expense_split_participants` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `expenseId` INTEGER NOT NULL, `participantName` TEXT NOT NULL, `isPayer` INTEGER NOT NULL, `shareBasisPoints` INTEGER NOT NULL, `amountCents` INTEGER NOT NULL, `isSettled` INTEGER NOT NULL, `settledAtMillis` INTEGER, `notes` TEXT, `syncUuid` TEXT NOT NULL, FOREIGN KEY(`expenseId`) REFERENCES `expenses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
            rawV8.execSQL("CREATE INDEX `index_expense_split_participants_expenseId` ON `expense_split_participants` (`expenseId`)")
            rawV8.execSQL("CREATE INDEX `index_expense_split_participants_syncUuid` ON `expense_split_participants` (`syncUuid`)")

            rawV8.execSQL(
                "CREATE TABLE `payment_methods` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `code` TEXT NOT NULL, `label` TEXT NOT NULL, `icon` TEXT NOT NULL, `isCardBased` INTEGER NOT NULL, `isSplitPartner` INTEGER NOT NULL, `isEnabled` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)"
            )
            rawV8.execSQL("CREATE INDEX `index_payment_methods_code` ON `payment_methods` (`code`)")
            rawV8.execSQL("CREATE INDEX `index_payment_methods_syncUuid` ON `payment_methods` (`syncUuid`)")

            // Insert real v8 records (including NULL and repeated originId values to prove non-uniqueness)
            rawV8.execSQL("INSERT INTO `categories` VALUES (1, 'Mercado', '🛒', '#4CAF50', 'expense', NULL, 'cat-v8-1')")
            rawV8.execSQL("INSERT INTO `credit_cards` VALUES (1, 'Nubank', '#8A05BE', 5, 12, 600000, 'card-v8-1')")
            rawV8.execSQL(
                "INSERT INTO `expenses` VALUES (1, 'Supermercado', 'SUPERMERCADO LTDA', 245.90, 1, 'credit_card', 1762268400000, '2026-11', 0, 0, NULL, NULL, NULL, NULL, 1, 'Nubank', 24590, 'Compra mensal', 0, 'monthly', NULL, NULL, 'exp-v8-1', 'Brunno', 'origin-exp-001', 'hash-exp-001')"
            )
            rawV8.execSQL(
                "INSERT INTO `expenses` VALUES (2, 'Padaria Bairro', NULL, 18.50, 1, 'pix_debit', 1762268400000, '2026-11', 0, 0, NULL, NULL, NULL, NULL, NULL, NULL, 1850, NULL, 0, 'monthly', NULL, NULL, 'exp-v8-2', NULL, NULL, NULL)"
            )
            rawV8.execSQL(
                "INSERT INTO `expenses` VALUES (3, 'Estorno Parcial', NULL, 245.90, 1, 'credit_card', 1762268400000, '2026-11', 0, 0, NULL, NULL, NULL, NULL, 1, 'Nubank', 24590, 'Mesma origem reimportada manual', 0, 'monthly', NULL, NULL, 'exp-v8-3', 'Brunno', 'origin-exp-001', 'hash-exp-003')"
            )

            rawV8.execSQL(
                "INSERT INTO `incomes` VALUES (1, 'Salário CLT', 5400.00, 1762268400000, '2026-11', 'Salário', 'monthly', 1, NULL, 'Folha', 540000, NULL, 'inc-v8-1', 'origin-inc-001', 'hash-inc-001')"
            )
            rawV8.execSQL(
                "INSERT INTO `incomes` VALUES (2, 'Reembolso Pix', 120.75, 1762268400000, '2026-11', 'Outros', 'once', 0, NULL, NULL, 12075, NULL, 'inc-v8-2', NULL, NULL)"
            )
            rawV8.execSQL(
                "INSERT INTO `incomes` VALUES (3, 'Salário Complementar', 300.00, 1762268400000, '2026-11', 'Salário', 'once', 0, NULL, NULL, 30000, NULL, 'inc-v8-3', 'origin-inc-001', 'hash-inc-003')"
            )

            rawV8.execSQL(
                "INSERT INTO `financial_goals` VALUES (1, 'Reserva', 1000000, 350000, NULL, '🎯', '#7654D6', NULL, 0, 'goal-v8-1', 300000)"
            )
            rawV8.execSQL(
                "INSERT INTO `goal_contributions` VALUES (1, 1, 50000, 1762268400000, 'Aporte v8', 1762268400000, 'gc-v8-1')"
            )
            rawV8.execSQL(
                "INSERT INTO `expense_split_participants` VALUES (1, 1, 'Brunno', 1, 5000, 12295, 1, NULL, NULL, 'sp-v8-1')"
            )
            rawV8.execSQL(
                "INSERT INTO `expense_split_participants` VALUES (2, 1, 'Poli', 0, 5000, 12295, 0, NULL, NULL, 'sp-v8-2')"
            )

            rawV8.version = 8
        } finally {
            rawV8.close()
        }

        // 2. Open with Room v10 using explicit MIGRATION_8_9 + MIGRATION_9_10 (zero destructive fallback)
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_8_9, AppDatabase.MIGRATION_9_10)
            .allowMainThreadQueries()
            .build()

        try {
            val allExpenses = migratedDb.expenseDao().getAllExpenses().first().sortedBy { it.id }
            val allIncomes = migratedDb.incomeDao().getAllIncomes().first().sortedBy { it.id }
            val goal = migratedDb.financialGoalDao().getGoalById(1L)
            val contribs = migratedDb.goalContributionDao().getContributionsForGoalOnce(1L)
            val splits = migratedDb.expenseSplitDao().getParticipantsForExpenseOnce(1L)

            // Verify 100% data preservation
            assertEquals(3, allExpenses.size)
            assertEquals(24_590L, allExpenses[0].amountCents)
            assertEquals("origin-exp-001", allExpenses[0].originId)
            assertEquals("Brunno", allExpenses[0].paidByName)
            assertNull(allExpenses[1].originId)
            assertEquals(1_850L, allExpenses[1].amountCents)
            assertEquals("origin-exp-001", allExpenses[2].originId)

            assertEquals(3, allIncomes.size)
            assertEquals(540_000L, allIncomes[0].amountCents)
            assertEquals("origin-inc-001", allIncomes[0].originId)
            assertNull(allIncomes[1].originId)
            assertEquals(12_075L, allIncomes[1].amountCents)
            assertEquals("origin-inc-001", allIncomes[2].originId)

            assertNotNull(goal)
            assertEquals(350_000L, goal!!.savedCents)
            assertEquals(300_000L, goal.initialSavedCents)
            assertEquals(1, contribs.size)
            assertEquals(2, splits.size)

            // Lookup via indexed originId queries
            assertNotNull(migratedDb.expenseDao().getExpenseByOriginId("origin-exp-001"))
            assertNotNull(migratedDb.incomeDao().getIncomeByOriginId("origin-inc-001"))

            // Verify PRAGMA index_list confirms non-unique index_expenses_originId & index_incomes_originId
            val sqlDb = migratedDb.openHelper.readableDatabase
            assertEquals(10, sqlDb.version)

            var expOriginIndexFound = false
            var expOriginIndexUnique = -1
            sqlDb.query("PRAGMA index_list('expenses')").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                val uniqueCol = cursor.getColumnIndexOrThrow("unique")
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameCol) == "index_expenses_originId") {
                        expOriginIndexFound = true
                        expOriginIndexUnique = cursor.getInt(uniqueCol)
                    }
                }
            }
            assertTrue("index_expenses_originId must exist", expOriginIndexFound)
            assertEquals("index_expenses_originId must be non-unique (0)", 0, expOriginIndexUnique)

            var incOriginIndexFound = false
            var incOriginIndexUnique = -1
            sqlDb.query("PRAGMA index_list('incomes')").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                val uniqueCol = cursor.getColumnIndexOrThrow("unique")
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameCol) == "index_incomes_originId") {
                        incOriginIndexFound = true
                        incOriginIndexUnique = cursor.getInt(uniqueCol)
                    }
                }
            }
            assertTrue("index_incomes_originId must exist", incOriginIndexFound)
            assertEquals("index_incomes_originId must be non-unique (0)", 0, incOriginIndexUnique)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }
}
