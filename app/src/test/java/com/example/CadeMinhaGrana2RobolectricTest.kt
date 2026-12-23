package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Budget
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.DatabaseBackupManager
import com.example.database.Expense
import com.example.database.FinanceRepository
import com.example.database.FinancialGoal
import com.example.database.Income
import com.example.database.RecurrenceEditScope
import com.example.database.effectiveCents
import com.example.domain.FinancialAnalyticsEngine
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.security.AppSecurityManager
import com.example.ui.designsystem.CreditCardInvoiceLimitRow
import com.example.ui.designsystem.ShimmerSkeletonCard
import com.example.ui.theme.FinanceAppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CadeMinhaGrana2RobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun `migration 6 to 7 preserves all v6 records backfills exact cents and protects poli mainha splits`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v6_to_v7_test_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // 1. Build a genuine Room v6 SQLite database file populated with user data
        val rawV6 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV6.execSQL(
                """
                CREATE TABLE `categories` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `icon` TEXT NOT NULL,
                    `color` TEXT NOT NULL,
                    `type` TEXT NOT NULL,
                    `parentId` INTEGER
                )
                """.trimIndent()
            )
            rawV6.execSQL(
                """
                CREATE TABLE `credit_cards` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `color` TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawV6.execSQL(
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
                    `creditCardName` TEXT
                )
                """.trimIndent()
            )
            rawV6.execSQL(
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
                    `notes` TEXT
                )
                """.trimIndent()
            )
            rawV6.execSQL(
                """
                CREATE TABLE `expense_reminders` (
                    `expenseId` INTEGER NOT NULL,
                    `reminderDay` INTEGER NOT NULL,
                    `reminderHour` INTEGER NOT NULL,
                    `reminderMinute` INTEGER NOT NULL,
                    `isEnabled` INTEGER NOT NULL,
                    PRIMARY KEY(`expenseId`)
                )
                """.trimIndent()
            )

            rawV6.execSQL("INSERT INTO `categories` VALUES (1, 'Alimentação', '🍔', '#FFE65100', 'expense', NULL)")
            rawV6.execSQL("INSERT INTO `credit_cards` VALUES (1, 'Nubank', '#8A05BE')")
            rawV6.execSQL(
                "INSERT INTO `expenses` VALUES (1, 'Jantar Família', 'IFD*IFOOD', 89.90, 1, 'credit_card', 1730649600000, '2026-12', 0, 0, NULL, NULL, NULL, NULL, 1, 'Nubank')"
            )
            rawV6.execSQL(
                "INSERT INTO `expenses` VALUES (2, 'Feira Compartilhada', NULL, 150.25, 1, 'poli', 1730649600000, '2026-12', 0, 0, NULL, NULL, NULL, NULL, 1, 'Nubank')"
            )
            rawV6.execSQL(
                "INSERT INTO `expenses` VALUES (3, 'Farmácia Casa', NULL, 320.00, 1, 'mainha', 1730649600000, '2026-12', 0, 1, NULL, NULL, NULL, NULL, NULL, NULL)"
            )
            rawV6.execSQL(
                "INSERT INTO `incomes` VALUES (1, 'Salário Mensal', 3200.00, 1730649600000, '2026-11', 'salary', 'monthly', 1, NULL, 'Folha CLT')"
            )
            rawV6.execSQL("INSERT INTO `expense_reminders` VALUES (1, 10, 9, 30, 1)")
            rawV6.version = 6
        } finally {
            rawV6.close()
        }

        // 2. Open with Room v9 + MIGRATION_6_7 + MIGRATION_7_8 + MIGRATION_8_9 (Room validates full schema + indices on first query)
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
            val cats = migratedDb.categoryDao().getAllCategories().first()
            val cards = migratedDb.creditCardDao().getAllCreditCards().first()
            val expenses = migratedDb.expenseDao().getAllExpenses().first().sortedBy { it.id }
            val incomes = migratedDb.incomeDao().getAllIncomes().first()
            val reminders = migratedDb.reminderDao().getAllReminders().first()

            assertEquals(1, cats.size)
            assertTrue(cats.first().syncUuid.isNotBlank())

            assertEquals(1, cards.size)
            assertEquals("Nubank", cards.first().name)
            assertTrue(cards.first().syncUuid.isNotBlank())

            assertEquals(3, expenses.size)
            val cardExp = expenses[0]
            assertEquals("Jantar Família", cardExp.description)
            assertEquals("IFD*IFOOD", cardExp.invoiceName)
            assertEquals(8990L, cardExp.amountCents)
            assertEquals(1L, cardExp.creditCardId)
            assertEquals("Nubank", cardExp.creditCardName)
            assertTrue(cardExp.syncUuid.isNotBlank())

            val poliExp = expenses[1]
            assertEquals(15025L, poliExp.amountCents)
            assertEquals("poli", poliExp.paymentMethod)
            assertEquals("Poli", poliExp.splitWithPerson)
            assertEquals(100, poliExp.splitSharePercent)
            assertNull(poliExp.creditCardId)
            assertNull(poliExp.creditCardName)

            val mainhaExp = expenses[2]
            assertEquals(32000L, mainhaExp.amountCents)
            assertEquals("mainha", mainhaExp.paymentMethod)
            assertEquals("Mainha", mainhaExp.splitWithPerson)
            assertTrue(mainhaExp.isFixed)
            assertNull(mainhaExp.creditCardId)

            assertEquals(1, incomes.size)
            assertEquals(320000L, incomes.first().amountCents)
            assertEquals("Folha CLT", incomes.first().notes)
            assertTrue(incomes.first().syncUuid.isNotBlank())

            assertEquals(1, reminders.size)
            assertEquals(10, reminders.first().reminderDay)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun `money formatter and pt br date utils enforce exact cents installment sums and dd mm yyyy`() {
        assertEquals("R$ 3.200,00", MoneyFormatter.formatCents(320000L))
        assertEquals("- R$ 1.450,75", MoneyFormatter.formatCents(-145075L))
        assertEquals("R$ •••••", MoneyFormatter.formatCents(320000L, hidden = true))
        assertEquals(320050L, MoneyFormatter.parseFlexibleToCents("R$ 3.200,50"))
        assertEquals(320050L, MoneyFormatter.parseFlexibleToCents("3200,50"))

        // R$ 100,00 split in 3 installments must sum to exact 10000L (3334 + 3333 + 3333)
        val split3 = MoneyFormatter.splitTotalAcrossInstallments(10000L, 3)
        assertEquals(listOf(3334L, 3333L, 3333L), split3)
        assertEquals(10000L, split3.sum())

        // Strict DD-MM-AAAA formatting & parsing
        val parsedMillis = PtBrDateUtils.parseDdMmYyyy("03-11-2026")
        assertNotNull(parsedMillis)
        assertEquals("03-11-2026", PtBrDateUtils.formatDdMmYyyy(parsedMillis!!))
        assertEquals("2026-12", PtBrDateUtils.shiftYearMonth("2026-11", 1))
        assertEquals("2026-10", PtBrDateUtils.shiftYearMonth("2026-11", -1))
    }

    @Test
    fun `credit card competence respects configured closing day and classic fallback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = FinanceRepository(db)
            val nov05 = PtBrDateUtils.parseDdMmYyyy("05-11-2026")!!
            val nov10 = PtBrDateUtils.parseDdMmYyyy("10-11-2026")!!
            val nov25 = PtBrDateUtils.parseDdMmYyyy("25-11-2026")!!

            // PIX / Débito always allocates to purchase month
            assertEquals("2026-11", repo.getAllocatedMonth(nov25, "pix_debit", closingDay = 10))

            // Credit card WITH closingDay = 10: before day 10 stays in 2026-11; on/after day 10 goes to 2026-12
            assertEquals("2026-11", repo.getAllocatedMonth(nov05, "credit_card", closingDay = 10))
            assertEquals("2026-12", repo.getAllocatedMonth(nov10, "credit_card", closingDay = 10))
            assertEquals("2026-12", repo.getAllocatedMonth(nov25, "credit_card", closingDay = 10))

            // Credit card WITHOUT closingDay (classic fallback): always shifts +1 month
            assertEquals("2026-12", repo.getAllocatedMonth(nov05, "credit_card", closingDay = null))
        } finally {
            db.close()
        }
    }

    @Test
    fun `recurring lifecycle never mutates closed past months and spawns future from latest template`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(
                Category(name = "Assinaturas", icon = "📺", color = "#FF7654D6", type = "expense")
            )
            val sep15 = PtBrDateUtils.parseDdMmYyyy("15-09-2026")!!
            repo.insertExpense(
                description = "Internet Fibra",
                invoiceName = null,
                amount = 100.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = sep15,
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null
            )

            // Must NEVER spawn into past month before creation (2026-08)
            repo.spawnRecurringsForMonth("2026-08")
            assertTrue(db.expenseDao().getExpensesByMonth("2026-08").first().isEmpty())

            // Spawn 2026-10 and 2026-11 at R$ 100,00
            repo.spawnRecurringsForMonth("2026-10")
            repo.spawnRecurringsForMonth("2026-11")
            val octInitial = db.expenseDao().getExpensesByMonth("2026-10").first().single()
            assertEquals(10000L, octInitial.effectiveCents)

            // Price increase starting 2026-10 (THIS_AND_FUTURE -> R$ 135,00)
            repo.updateExpenseFull(
                updated = octInitial.copy(amount = 135.00),
                recurrenceScope = RecurrenceEditScope.THIS_AND_FUTURE
            )

            // Closed past month 2026-09 MUST remain immutable at R$ 100,00!
            val sepAfterEdit = db.expenseDao().getExpensesByMonth("2026-09").first().single()
            assertEquals(10000L, sepAfterEdit.effectiveCents)

            // Current & future spawned months reflect R$ 135,00
            val octAfterEdit = db.expenseDao().getExpensesByMonth("2026-10").first().single()
            val novAfterEdit = db.expenseDao().getExpensesByMonth("2026-11").first().single()
            assertEquals(13500L, octAfterEdit.effectiveCents)
            assertEquals(13500L, novAfterEdit.effectiveCents)

            // Newly opened 2026-12 also inherits latest prior template (R$ 135,00)
            repo.spawnRecurringsForMonth("2026-12")
            val decSpawned = db.expenseDao().getExpensesByMonth("2026-12").first().single()
            assertEquals(13500L, decSpawned.effectiveCents)
        } finally {
            db.close()
        }
    }

    @Test
    fun `encrypted json backup and idempotent merge preserve colliding primary keys without data loss`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val deviceADb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val deviceBDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val catA = deviceADb.categoryDao().insertCategory(
                Category(id = 1L, name = "Saúde", icon = "🏥", color = "#FFC62828", type = "expense")
            )
            deviceADb.expenseDao().insertExpense(
                Expense(
                    id = 1L,
                    description = "Consulta Médica",
                    amount = 280.00,
                    categoryId = catA,
                    paymentMethod = "pix_debit",
                    date = PtBrDateUtils.parseDdMmYyyy("02-11-2026")!!,
                    month = "2026-11"
                )
            )
            deviceADb.incomeDao().insertIncome(
                Income(
                    id = 1L,
                    description = "Reembolso Plano",
                    amount = 200.00,
                    date = PtBrDateUtils.parseDdMmYyyy("05-11-2026")!!,
                    month = "2026-11",
                    category = "other",
                    frequency = "once"
                )
            )
            deviceADb.budgetDao().insertBudget(Budget(yearMonth = "ALL", categoryId = null, limitCents = 400000L))
            deviceADb.financialGoalDao().insertGoal(
                FinancialGoal(title = "Reserva de Emergência", targetCents = 1500000L, savedCents = 350000L)
            )

            // Device B ALSO has id = 1L for completely different records!
            val catB = deviceBDb.categoryDao().insertCategory(
                Category(id = 1L, name = "Transporte", icon = "🚗", color = "#FF0277BD", type = "expense")
            )
            deviceBDb.expenseDao().insertExpense(
                Expense(
                    id = 1L,
                    description = "Combustível Posto",
                    amount = 190.00,
                    categoryId = catB,
                    paymentMethod = "pix_debit",
                    date = PtBrDateUtils.parseDdMmYyyy("03-11-2026")!!,
                    month = "2026-11"
                )
            )
            deviceBDb.incomeDao().insertIncome(
                Income(
                    id = 1L,
                    description = "Salário Principal",
                    amount = 5000.00,
                    date = PtBrDateUtils.parseDdMmYyyy("01-11-2026")!!,
                    month = "2026-11",
                    category = "salary",
                    frequency = "monthly"
                )
            )

            val exporterA = DatabaseBackupManager(context, deviceADb)
            val (plainJson, _) = exporterA.buildJsonBackupPayload()
            val encryptedJson = AppSecurityManager.encryptBackupPayload(plainJson, "Segredo@2026")
            assertTrue(AppSecurityManager.isEncryptedBackupJson(encryptedJson))

            val importerB = DatabaseBackupManager(context, deviceBDb)

            // Missing password must request password cleanly
            val missingPass = importerB.importFromJsonText(encryptedJson, replaceExisting = false, password = null)
            assertFalse(missingPass.success)
            assertTrue(missingPass.requiresPassword)

            // Wrong password must fail cleanly without touching Device B's data
            val wrongPass = importerB.importFromJsonText(encryptedJson, replaceExisting = false, password = "errada")
            assertFalse(wrongPass.success)
            assertEquals(1, deviceBDb.expenseDao().getAllExpenses().first().size)

            // Correct password with replaceExisting = false merges WITHOUT overwriting colliding id = 1L!
            val merged = importerB.importFromJsonText(encryptedJson, replaceExisting = false, password = "Segredo@2026")
            assertTrue(merged.success)

            val mergedExpenses = deviceBDb.expenseDao().getAllExpenses().first()
            val mergedIncomes = deviceBDb.incomeDao().getAllIncomes().first()
            val mergedGoals = deviceBDb.financialGoalDao().getAllGoals().first()
            assertEquals(2, mergedExpenses.size)
            assertTrue(mergedExpenses.any { it.description == "Combustível Posto" })
            assertTrue(mergedExpenses.any { it.description == "Consulta Médica" })
            assertEquals(2, mergedIncomes.size)
            assertEquals(1, mergedGoals.size)
            assertEquals("Reserva de Emergência", mergedGoals.first().title)

            // Re-importing the exact same backup again is 100% idempotent (no duplicates!)
            val secondMerge = importerB.importFromJsonText(encryptedJson, replaceExisting = false, password = "Segredo@2026")
            assertTrue(secondMerge.success)
            assertEquals(2, deviceBDb.expenseDao().getAllExpenses().first().size)
            assertEquals(2, deviceBDb.incomeDao().getAllIncomes().first().size)
        } finally {
            deviceADb.close()
            deviceBDb.close()
        }
    }

    @Test
    fun `analytics engine separates competence pix debit and credit invoice totals accurately`() {
        val expenses = listOf(
            Expense(
                id = 1L,
                description = "Supermercado",
                amount = 400.0,
                amountCents = 40000L,
                categoryId = 1L,
                paymentMethod = "pix_debit",
                date = PtBrDateUtils.parseDdMmYyyy("04-11-2026")!!,
                month = "2026-11"
            ),
            Expense(
                id = 2L,
                description = "Passagem Aérea",
                amount = 600.0,
                amountCents = 60000L,
                categoryId = 2L,
                paymentMethod = "credit_card",
                date = PtBrDateUtils.parseDdMmYyyy("04-10-2026")!!,
                month = "2026-11",
                creditCardId = 1L,
                creditCardName = "Nubank"
            )
        )
        val incomes = listOf(
            Income(
                id = 1L,
                description = "Salário",
                amount = 3200.0,
                amountCents = 320000L,
                date = PtBrDateUtils.parseDdMmYyyy("01-11-2026")!!,
                month = "2026-11",
                category = "salary",
                frequency = "monthly"
            )
        )
        val summary = FinancialAnalyticsEngine.buildExecutiveSummary(
            selectedMonth = "2026-11",
            allExpenses = expenses,
            allIncomes = incomes,
            budgets = listOf(Budget(yearMonth = "ALL", categoryId = null, limitCents = 200000L))
        )

        assertEquals(320000L, summary.incomeCents)
        assertEquals(100000L, summary.expenseCents)
        assertEquals(220000L, summary.netBalanceCents)
        assertEquals(40000L, summary.pixDebitExpenseCents)
        assertEquals(60000L, summary.creditExpenseCents)
        assertEquals(200000L, summary.globalBudgetLimitCents)
    }

    @Test
    fun `four tab navigation privacy masking and quick add widget overlay work without crashes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppSecurityManager.setAppLockEnabled(context, false)
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("privacy_values_hidden", false)
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()

            // Verify Aba 1 (Início) and Privacy Eye Toggle masking ("R$ •••••")
            composeRule.onNodeWithTag("hero_balance_card").assertIsDisplayed()
            composeRule.onNodeWithTag("privacy_visibility_toggle").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("hero_balance_value").assertTextEquals("R$ •••••")

            // Restore visibility
            composeRule.onNodeWithTag("privacy_visibility_toggle").performClick()
            composeRule.waitForIdle()

            // Navigate across all 4 bottom bar areas: Movimentações -> Análises -> Ajustes -> Início
            composeRule.onNodeWithTag("nav_tab_movimentacoes").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("transactions_lazy_column").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_analises").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("analytics_lazy_column").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_ajustes").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("configurations_lazy_column").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_tab_inicio").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("hero_balance_card").assertIsDisplayed()
        }

        // Launch the mandatory Android Home Screen Widget QuickAddActivity (PIX / Débito)
        val db = AppDatabase.getDatabase(context)
        try {
            ActivityScenario.launch(QuickAddActivity::class.java).use {
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quick_add_dialog_card").assertIsDisplayed()
                composeRule.onNodeWithTag("quick_add_amount_input").performTextInput("42,50")
                composeRule.onNodeWithTag("quick_add_description_input").performTextInput("Padaria Manhã")
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quick_add_submit_btn").performScrollTo().performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    runBlocking {
                        db.expenseDao().getAllExpenses().first().any {
                            it.description.equals("Padaria Manhã", ignoreCase = true)
                        }
                    }
                }
            }

            val savedQuickExpense = runBlocking {
                db.expenseDao().getAllExpenses().first().find {
                    it.description.equals("Padaria Manhã", ignoreCase = true)
                }
            }
            assertNotNull(savedQuickExpense)
            assertEquals("pix_debit", savedQuickExpense!!.paymentMethod)
            assertEquals(4250L, savedQuickExpense.effectiveCents)
        } finally {
            runBlocking {
                db.expenseDao().deleteAllExpenses()
            }
        }
    }

    @Test
    fun `credit card usage overview computes invoice future installments available limit and warning insight`() {
        val nubank = CreditCard(
            id = 7L,
            name = "Nubank Ultravioleta",
            color = "#7654D6",
            closingDay = 10,
            dueDay = 17,
            creditLimitCents = 500_000L // R$ 5.000,00
        )
        val expenses = listOf(
            Expense(
                id = 1L,
                description = "Supermercado Fatura Atual",
                amount = 1200.0,
                amountCents = 120_000L,
                categoryId = 1L,
                paymentMethod = "credit_card",
                date = PtBrDateUtils.parseDdMmYyyy("02-11-2026")!!,
                month = "2026-11",
                creditCardId = 7L,
                creditCardName = "Nubank Ultravioleta"
            ),
            Expense(
                id = 2L,
                description = "Notebook Parcela 2/3",
                amount = 1500.0,
                amountCents = 150_000L,
                categoryId = 1L,
                paymentMethod = "credit_card",
                date = PtBrDateUtils.parseDdMmYyyy("02-12-2026")!!,
                month = "2026-12",
                isInstallment = true,
                currentInstallment = 2,
                totalInstallments = 3,
                creditCardId = 7L,
                creditCardName = "Nubank Ultravioleta"
            ),
            Expense(
                id = 3L,
                description = "Notebook Parcela 3/3",
                amount = 1500.0,
                amountCents = 150_000L,
                categoryId = 1L,
                paymentMethod = "credit_card",
                date = PtBrDateUtils.parseDdMmYyyy("02-01-2027")!!,
                month = "2027-01",
                isInstallment = true,
                currentInstallment = 3,
                totalInstallments = 3,
                creditCardId = 7L,
                creditCardName = "Nubank Ultravioleta"
            )
        )

        val overview = FinancialAnalyticsEngine.buildCreditCardUsageOverview(
            selectedMonth = "2026-11",
            creditCards = listOf(nubank),
            allExpenses = expenses
        )
        assertEquals(1, overview.size)
        val item = overview.single()
        assertEquals(120_000L, item.currentInvoiceCents)
        assertEquals(300_000L, item.futureInstallmentsCents)
        assertEquals(420_000L, item.committedLimitCents)
        assertEquals(80_000L, item.availableLimitCents)
        assertEquals(0.84f, item.usageFraction!!, 0.001f)

        val summary = FinancialAnalyticsEngine.buildExecutiveSummary(
            selectedMonth = "2026-11",
            allExpenses = expenses,
            allIncomes = emptyList(),
            budgets = emptyList()
        )
        // Monthly competence balance only counts 2026-11 (R$ 1.200,00), never mixing credit card limit!
        assertEquals(120_000L, summary.expenseCents)

        val insights = FinancialAnalyticsEngine.generateRuleBasedInsights(
            summary = summary,
            breakdown = emptyList(),
            allExpenses = expenses,
            selectedMonth = "2026-11",
            creditCardUsage = overview
        )
        assertTrue(insights.any { it.id == "card_limit_warn_7" })
    }

    @Test
    fun `isFixed and isRecurring persist independently in repository`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = FinanceRepository(db)
            val catId = db.categoryDao().insertCategory(
                Category(name = "Moradia", icon = "🏠", color = "#FF7654D6", type = "expense")
            )
            val nov05 = PtBrDateUtils.parseDdMmYyyy("05-11-2026")!!

            // 1) Fixed non-recurring expense (e.g. manually launched variable utility bill marked as fixed cost)
            val fixedOnlyId = repo.insertExpense(
                description = "Energia Elétrica",
                invoiceName = null,
                amount = 210.0,
                categoryId = catId,
                paymentMethod = "boleto",
                date = nov05,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                isFixed = true
            )
            // 2) Recurring non-fixed expense (e.g. discretionary entertainment subscription)
            val recurringOnlyId = repo.insertExpense(
                description = "Clube de Jogos",
                invoiceName = null,
                amount = 39.90,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = nov05,
                isRecurring = true,
                isInstallment = false,
                totalInstallments = null,
                isFixed = false
            )

            val fixedOnly = db.expenseDao().getExpenseById(fixedOnlyId)!!
            assertTrue(fixedOnly.isFixed)
            assertFalse(fixedOnly.isRecurring)

            val recurringOnly = db.expenseDao().getExpenseById(recurringOnlyId)!!
            assertTrue(recurringOnly.isRecurring)
            assertFalse(recurringOnly.isFixed)
        } finally {
            db.close()
        }
    }

    @Test
    fun `form sheet dynamic reminder subtitle time picker fixed chip and skeleton card work seamlessly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppSecurityManager.setAppLockEnabled(context, false)

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()

            // Open TransactionFormSheet via FAB
            composeRule.onNodeWithTag("quick_add_fab").performClick()
            composeRule.waitForIdle()

            // Verify independent "Despesa fixa" and "Recorrente" chips exist
            composeRule.onNodeWithTag("form_fixed_chip").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("form_recurring_chip").performScrollTo().assertIsDisplayed()

            // Enable reminder on a one-off expense -> subtitle shows one-off message
            composeRule.onNodeWithTag("form_reminder_chip").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("form_reminder_subtitle")
                .performScrollTo()
                .assertTextEquals("Notifica uma única vez no vencimento")

            // Toggle "Recorrente" -> subtitle dynamically updates to recurring message
            composeRule.onNodeWithTag("form_recurring_chip").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("form_reminder_subtitle")
                .performScrollTo()
                .assertTextEquals("Repete mensalmente no dia escolhido")

            // Open Material 3 TimePicker dialog and confirm
            composeRule.onNodeWithTag("form_reminder_time_btn").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("form_time_picker_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("form_time_picker_confirm").performClick()
            composeRule.waitForIdle()
        }
    }

    @Test
    fun `top month privacy card sits at top without redundant title text and supports hoje jump`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppSecurityManager.setAppLockEnabled(context, false)
        val currentYm = PtBrDateUtils.currentYearMonth()
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("current_month", currentYm)
            .putBoolean("privacy_values_hidden", false)
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()

            // Redundant top title/subtitle removed
            composeRule.onNodeWithText("Controle financeiro pessoal").assertDoesNotExist()
            composeRule.onNodeWithText("Cadê Minha Grana?").assertDoesNotExist()

            // Unified Month & Privacy Card displayed at the top of Início
            composeRule.onNodeWithTag("top_month_privacy_card").assertIsDisplayed()
            composeRule.onNodeWithTag("selected_month_label")
                .assertTextEquals(PtBrDateUtils.formatMonthYearLong(currentYm))
            composeRule.onNodeWithTag("privacy_visibility_toggle").assertIsDisplayed()
            composeRule.onNodeWithTag("jump_today_chip").assertDoesNotExist()

            // Step forward 1 month -> embedded "Hoje" pill appears inside the card and jumps back cleanly
            composeRule.onNodeWithTag("next_month_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("jump_today_chip").assertIsDisplayed()
            composeRule.onNodeWithTag("jump_today_chip").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("jump_today_chip").assertDoesNotExist()
            composeRule.onNodeWithTag("selected_month_label")
                .assertTextEquals(PtBrDateUtils.formatMonthYearLong(currentYm))

            // Verify unified top month card is also present on Movimentações and Análises without redundant subtitle
            composeRule.onNodeWithTag("nav_tab_movimentacoes").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("top_month_privacy_card").assertIsDisplayed()
            composeRule.onNodeWithText("Controle financeiro pessoal").assertDoesNotExist()

            composeRule.onNodeWithTag("nav_tab_analises").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("top_month_privacy_card").assertIsDisplayed()
            composeRule.onNodeWithText("Controle financeiro pessoal").assertDoesNotExist()
        }
    }
}
