package com.example

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.Expense
import com.example.database.FinanceViewModel
import com.example.database.Income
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger

/**
 * LOTE 0.4.6 — Suíte de interface Jetpack Compose (TransactionFormSheet real).
 * Valida seleção de escopo de recorrência (ONLY_THIS vs THIS_AND_FUTURE),
 * paridade com Receitas e trava anti-duplicidade no botão Salvar.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote046ComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
    }

    @After
    fun tearDown(): Unit = runBlocking {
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

    @Test
    fun ui09_composeFormSheet_selectingOnlyThisVsThisAndFuture_propagatesToViewModelAndDatabase() {
        val (singletonDb, vm, decExpense) = runBlocking {
            val (db, catExpId, _) = setupFreshSingletonForViewModel()
            val model = FinanceViewModel(app)
            model.setMonth("2026-12")
            runOnMainAndAwait {
                model.addExpenseCentsSecure(
                    description = "Aluguel Apartamento",
                    invoiceName = null,
                    amountCents = 150000L,
                    categoryId = catExpId,
                    paymentMethod = "pix_debit",
                    date = dateMillis(2026, 12, 5),
                    isRecurring = true,
                    isInstallment = false,
                    totalInstallments = null,
                    isFixed = true
                )
            }
            model.setMonth("2027-01")
            waitUntilCondition { db.expenseDao().getAllExpenses().first().any { it.month == "2027-01" } }
            model.setMonth("2026-12")
            val dec = db.expenseDao().getAllExpenses().first().single { it.month == "2026-12" }
            Triple(db, model, dec)
        }

        var editingState by mutableStateOf<Expense?>(decExpense)
        var dismissCount = 0

        composeRule.setContent {
            MyApplicationTheme {
                editingState?.let { target ->
                    TransactionFormSheet(
                        viewModel = vm,
                        initialMode = FormEntryMode.EXPENSE,
                        editingExpense = target,
                        onDismiss = {
                            dismissCount++
                            editingState = null
                        }
                    )
                }
            }
        }

        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            runCatching {
                composeRule.onNodeWithTag("form_submit_button").assertIsEnabled()
                true
            }.getOrDefault(false)
        }

        // 1. Edita pela UI escolhendo "Só este mês" -> R$ 1.750,00
        composeRule.onNodeWithTag("form_amount_input")
            .performScrollTo()
            .performTextReplacement("1750,00")
        composeRule.onNodeWithTag("form_recurrence_scope_only_this")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("form_submit_button")
            .performScrollTo()
            .performClick()

        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            dismissCount == 1
        }
        composeRule.waitForIdle()
        val updatedDecExpense = runBlocking {
            waitUntilCondition {
                singletonDb.expenseDao().getExpenseById(decExpense.id)?.effectiveCents == 175000L
            }
            val afterOnlyThis = singletonDb.expenseDao().getAllExpenses().first()
            assertEquals(1, afterOnlyThis.count { it.month == "2026-12" })
            assertEquals(1, afterOnlyThis.count { it.month == "2027-01" })
            assertEquals(175000L, afterOnlyThis.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(150000L, afterOnlyThis.single { it.month == "2027-01" }.effectiveCents)
            val exp = singletonDb.expenseDao().getExpenseById(decExpense.id)!!
            // Garante que todos os jobs pendentes do Room/ViewModel assentaram antes de reabrir o modal
            val snap = runOnMainAndAwait { vm.getExpenseEditSnapshot(exp.id) }
            assertTrue("Snapshot da despesa deve existir antes da reabertura", snap != null)
            exp
        }
        composeRule.runOnUiThread {
            editingState = updatedDecExpense
        }
        composeRule.waitForIdle()

        // 2. Reabre o mesmo TransactionFormSheet para Dezembro e usa "Este e próximos meses" -> R$ 1.900,00
        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            runCatching {
                composeRule.onNodeWithTag("form_submit_button").assertIsEnabled()
                true
            }.getOrDefault(false)
        }

        composeRule.onNodeWithTag("form_amount_input")
            .performScrollTo()
            .performTextReplacement("1900,00")
        composeRule.onNodeWithTag("form_recurrence_scope_this_and_future")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("form_submit_button")
            .performScrollTo()
            .performClick()

        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            dismissCount == 2
        }
        runBlocking {
            waitUntilCondition {
                val list = singletonDb.expenseDao().getAllExpenses().first()
                list.singleOrNull { it.month == "2026-12" }?.effectiveCents == 190000L &&
                    list.singleOrNull { it.month == "2027-01" }?.effectiveCents == 190000L
            }
            val afterFuture = singletonDb.expenseDao().getAllExpenses().first()
            assertEquals(1, afterFuture.count { it.month == "2026-12" })
            assertEquals(1, afterFuture.count { it.month == "2027-01" })
            assertEquals(190000L, afterFuture.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(190000L, afterFuture.single { it.month == "2027-01" }.effectiveCents)
        }
    }

    @Test
    fun ui10_composeFormSheet_doubleTapSaveLockAndSessionOriginId_preventsDuplicateCreation() {
        val (singletonDb, vm) = runBlocking {
            val (db, _, _) = setupFreshSingletonForViewModel()
            val model = FinanceViewModel(app)
            model.setMonth(com.example.domain.PtBrDateUtils.currentYearMonth())
            runOnMainAndAwait {
                model.categories.first { it.any { c -> c.type == "expense" } }
            }
            db to model
        }

        var showForm by mutableStateOf(true)
        val dismissCounter = AtomicInteger(0)

        composeRule.setContent {
            MyApplicationTheme {
                if (showForm) {
                    TransactionFormSheet(
                        viewModel = vm,
                        initialMode = FormEntryMode.EXPENSE,
                        onDismiss = {
                            dismissCounter.incrementAndGet()
                            showForm = false
                        }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("form_amount_input")
            .performScrollTo()
            .performTextReplacement("299,90")
        composeRule.onNodeWithTag("form_description_input")
            .performScrollTo()
            .performTextReplacement("Seguro Residencial")
        composeRule.onNodeWithTag("form_recurring_chip")
            .performScrollTo()
            .performClick()

        val saveBtn = composeRule.onNodeWithTag("form_submit_button").performScrollTo()
        saveBtn.assertIsDisplayed()
        // Dispara duplo clique consecutivo antes de o frame fechar o sheet
        saveBtn.performClick()
        runCatching { saveBtn.performClick() }

        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            dismissCounter.get() >= 1
        }
        runBlocking {
            waitUntilCondition {
                singletonDb.expenseDao().getAllExpenses().first().isNotEmpty()
            }
            delay(250)
            ShadowLooper.idleMainLooper()

            val created = singletonDb.expenseDao().getAllExpenses().first()
            assertEquals("Duplo clique não pode gerar mais de 1 despesa", 1, created.size)
            assertEquals(29990L, created.single().effectiveCents)
            assertTrue(created.single().isRecurring)
            assertEquals(1, dismissCounter.get())
        }
    }

    @Test
    fun ui11_composeFormSheet_incomeRecurrenceScope_propagatesThroughUi() {
        val (singletonDb, vm, decIncome) = runBlocking {
            val (db, _, catIncId) = setupFreshSingletonForViewModel()
            val model = FinanceViewModel(app)

            model.setMonth("2026-12")
            runOnMainAndAwait {
                model.addIncomeCentsSecure(
                    description = "Pró-labore",
                    amountCents = 400000L,
                    date = dateMillis(2026, 12, 10),
                    category = "salary",
                    frequency = "monthly",
                    isRecurring = true,
                    notes = null,
                    categoryId = catIncId
                )
            }
            model.setMonth("2027-01")
            waitUntilCondition { db.incomeDao().getAllIncomes().first().any { it.month == "2027-01" } }
            model.setMonth("2026-12")

            val dec = db.incomeDao().getAllIncomes().first().single { it.month == "2026-12" }
            Triple(db, model, dec)
        }

        var editingState by mutableStateOf<Income?>(decIncome)
        var dismissed = false

        composeRule.setContent {
            MyApplicationTheme {
                editingState?.let { target ->
                    TransactionFormSheet(
                        viewModel = vm,
                        initialMode = FormEntryMode.INCOME,
                        editingIncome = target,
                        onDismiss = {
                            dismissed = true
                            editingState = null
                        }
                    )
                }
            }
        }

        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            runCatching {
                composeRule.onNodeWithTag("form_submit_button").assertIsEnabled()
                true
            }.getOrDefault(false)
        }

        composeRule.onNodeWithTag("form_amount_input")
            .performScrollTo()
            .performTextReplacement("4800,00")
        composeRule.onNodeWithTag("form_recurrence_scope_this_and_future")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("form_submit_button")
            .performScrollTo()
            .performClick()

        composeRule.waitUntil(5_000L) {
            ShadowLooper.idleMainLooper()
            dismissed
        }
        runBlocking {
            waitUntilCondition {
                val list = singletonDb.incomeDao().getAllIncomes().first()
                list.singleOrNull { it.month == "2026-12" }?.effectiveCents == 480000L &&
                    list.singleOrNull { it.month == "2027-01" }?.effectiveCents == 480000L
            }

            val incomes = singletonDb.incomeDao().getAllIncomes().first()
            assertEquals(1, incomes.count { it.month == "2026-12" })
            assertEquals(1, incomes.count { it.month == "2027-01" })
            assertEquals(480000L, incomes.single { it.month == "2026-12" }.effectiveCents)
            assertEquals(480000L, incomes.single { it.month == "2027-01" }.effectiveCents)
        }
    }
}
