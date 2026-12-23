package com.example

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.Expense
import com.example.database.FinanceViewModel
import com.example.database.effectiveCents
import com.example.nubank.NubankConfidenceLevel
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankParsedMovement
import com.example.nubank.PendingBankNotification
import com.example.ui.components.NubankPendingReviewDialog
import com.example.ui.components.NubankReviewConfirmOptions
import com.example.ui.forms.FormEntryMode
import com.example.ui.forms.TransactionFormSheet
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.Calendar

/**
 * LOTE 0.4.9 — Suíte Jetpack Compose (UI real) para:
 * - Edição de gasto avulso no crédito com parcelamento + prévia no TransactionFormSheet
 * - Bloqueio visual de parcelamento em despesa já parcelada ou recorrente
 * - Edição de categoria + parcelamento exclusivo para crédito no NubankPendingReviewDialog
 * - Preservação em StateRestorationTester (categoria + parcelamento)
 * - Bloqueio visual do parcelamento para PIX / Débito / Estorno / Recusada
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote049ComposeUiTest {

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
        val db = AppDatabase.getDatabase(context)
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.creditCardDao().deleteAllCreditCards()
        db.categoryDao().deleteAllCategories()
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

    private suspend fun seedDb(): Triple<AppDatabase, Long, Long> {
        val db = AppDatabase.getDatabase(context)
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.creditCardDao().deleteAllCreditCards()
        db.categoryDao().deleteAllCategories()
        val cat1 = db.categoryDao().insertCategory(Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense"))
        val cat2 = db.categoryDao().insertCategory(Category(name = "Eletrônicos", icon = "📱", color = "#0277BD", type = "expense"))
        db.creditCardDao().insertCreditCard(CreditCard(name = "Nubank", color = "#8A05BE", closingDay = 10, dueDay = 17))
        return Triple(db, cat1, cat2)
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (predicate()) return
            delay(25)
        }
        ShadowLooper.idleMainLooper()
        assertTrue("Condição não satisfeita em ${timeoutMs}ms", predicate())
    }

    private fun makePending(
        id: String,
        type: NubankMovementType,
        paymentMethodSuggested: String?,
        amountCents: Long = 120000L,
        description: String = "MERCADO LIVRE"
    ): PendingBankNotification {
        return PendingBankNotification(
            id = id,
            parsedMovement = NubankParsedMovement(
                movementType = type,
                amountCents = amountCents,
                description = description,
                invoiceNameSuggested = description,
                timestampMillis = 1763000000000L,
                paymentMethodSuggested = paymentMethodSuggested,
                notificationOriginId = "orig_$id",
                confidenceLevel = NubankConfidenceLevel.HIGH,
                rawTitle = "Nubank",
                rawText = description
            ),
            capturedAtMillis = 1763000000000L
        )
    }

    @Test
    fun ui01_editingStandaloneCreditExpense_allowsInstallmentWithPreviewAndSavesInstallments() = runBlocking {
        val (db, cat1, _) = seedDb()
        val vm = FinanceViewModel(app)
        val expId = db.expenseDao().insertExpense(
            Expense(
                description = "Cadeira Gamer",
                amount = 1200.0,
                amountCents = 120000L,
                categoryId = cat1,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 3, 5),
                month = "2026-03",
                isInstallment = false,
                isRecurring = false
            )
        )
        val existing = db.expenseDao().getExpenseById(expId)!!
        var dismissed by mutableStateOf(false)

        composeRule.setContent {
            MyApplicationTheme {
                TransactionFormSheet(
                    viewModel = vm,
                    initialMode = FormEntryMode.EXPENSE,
                    editingExpense = existing,
                    onDismiss = { dismissed = true }
                )
            }
        }

        // Aguarda categorias e token carregarem
        waitUntil { vm.categories.value.isNotEmpty() }

        composeRule.onNodeWithTag("form_installment_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("form_installment_count_input").performScrollTo().performTextReplacement("4")
        composeRule.onNodeWithTag("form_installment_mode_total").performScrollTo().performClick()

        composeRule.onNodeWithTag("form_installment_preview_summary")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("4x de R$ 300,00", substring = true)

        composeRule.onNodeWithTag("form_submit_button").performScrollTo().performClick()

        waitUntil {
            dismissed && db.expenseDao().getInstallmentsByMasterId(expId).size == 4
        }

        val parcels = db.expenseDao().getInstallmentsByMasterId(expId)
        assertEquals(4, parcels.size)
        assertEquals(120000L, parcels.sumOf { it.effectiveCents })
    }

    @Test
    fun ui02_editingAlreadyInstallmentOrRecurringExpense_doesNotAllowNewInstallmentPlan() = runBlocking {
        val (db, cat1, _) = seedDb()
        val vm = FinanceViewModel(app)

        val instId = db.expenseDao().insertExpense(
            Expense(
                description = "TV 3x",
                amount = 500.0,
                amountCents = 50000L,
                categoryId = cat1,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 3, 5),
                month = "2026-03",
                isInstallment = true,
                currentInstallment = 1,
                totalInstallments = 3,
                masterExpenseId = 1L
            )
        )
        val instExp = db.expenseDao().getExpenseById(instId)!!

        composeRule.setContent {
            MyApplicationTheme {
                TransactionFormSheet(
                    viewModel = vm,
                    initialMode = FormEntryMode.EXPENSE,
                    editingExpense = instExp,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("form_installment_locked_info").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("form_installment_switch").fetchSemanticsNodes().size)
    }

    @Test
    fun ui02b_editingRecurringExpense_blocksInstallmentConversionInUi() = runBlocking {
        val (db, cat1, _) = seedDb()
        val vm = FinanceViewModel(app)
        val recId = db.expenseDao().insertExpense(
            Expense(
                description = "Academia",
                amount = 120.0,
                amountCents = 12000L,
                categoryId = cat1,
                paymentMethod = "credit_card",
                date = dateMillis(2026, 3, 5),
                month = "2026-03",
                isRecurring = true,
                isFixed = true
            )
        )
        val recExp = db.expenseDao().getExpenseById(recId)!!

        composeRule.setContent {
            MyApplicationTheme {
                TransactionFormSheet(
                    viewModel = vm,
                    initialMode = FormEntryMode.EXPENSE,
                    editingExpense = recExp,
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("form_recurring_installment_blocked_info").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("form_installment_switch").fetchSemanticsNodes().size)
    }

    @Test
    fun ui03_nubankDialog_creditPurchaseShowsCategoryAndInstallmentPreview_andRestoresState() {
        val cats = listOf(
            Category(id = 10L, name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense"),
            Category(id = 20L, name = "Eletrônicos", icon = "📱", color = "#0277BD", type = "expense")
        )
        val item = makePending(
            id = "nb_ui_1",
            type = NubankMovementType.CREDIT_PURCHASE,
            paymentMethodSuggested = "credit_card",
            amountCents = 120000L,
            description = "IFOOD"
        )
        val restorationTester = StateRestorationTester(composeRule)
        var captured: NubankReviewConfirmOptions? = null

        restorationTester.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    expenseCategories = cats,
                    suggestCategoryForDescription = { cats.first() },
                    onConfirmWithOptions = { _, options -> captured = options },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        // Seleciona categoria Eletrônicos (id = 20)
        composeRule.onNodeWithTag("nubank_category_selector_nb_ui_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("nubank_category_option_nb_ui_1_20").performClick()
        composeRule.onNodeWithTag("nubank_category_selected_label_nb_ui_1", useUnmergedTree = true)
            .assertTextContains("Eletrônicos", substring = true)

        // Ativa parcelamento em 6x dividindo valor total (R$ 1.200,00 -> 6x R$ 200,00)
        composeRule.onNodeWithTag("nubank_installment_switch_nb_ui_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("nubank_installment_count_nb_ui_1").performScrollTo().performTextReplacement("6")
        composeRule.onNodeWithTag("nubank_installment_mode_total_nb_ui_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("nubank_installment_preview_nb_ui_1_summary")
            .performScrollTo()
            .assertTextContains("6x de R$ 200,00", substring = true)

        // Simula recriação de estado (config change)
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nubank_category_selector_nb_ui_1").performScrollTo()
        composeRule.onNodeWithTag("nubank_category_selected_label_nb_ui_1", useUnmergedTree = true)
            .assertTextContains("Eletrônicos", substring = true)
        composeRule.onNodeWithTag("nubank_installment_preview_nb_ui_1_summary")
            .performScrollTo()
            .assertTextContains("6x de R$ 200,00", substring = true)

        composeRule.onNodeWithTag("confirm_nubank_nb_ui_1").performScrollTo().performClick()
        assertNotNull(captured)
        assertEquals(20L, captured!!.categoryId)
        assertEquals(true, captured!!.isInstallment)
        assertEquals(6, captured!!.totalInstallments)
        assertEquals(true, captured!!.installmentTotalMode)
    }

    @Test
    fun ui04_nubankDialog_disablesConfirmWhenInstallmentCountInvalid() {
        val cats = listOf(Category(id = 10L, name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense"))
        val item = makePending("nb_inv", NubankMovementType.CREDIT_PURCHASE, "credit_card", 50000L)

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    expenseCategories = cats,
                    onConfirmWithOptions = { _, _ -> },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_installment_switch_nb_inv").performScrollTo().performClick()
        composeRule.onNodeWithTag("nubank_installment_count_nb_inv").performScrollTo().performTextReplacement("49")
        composeRule.onNodeWithTag("nubank_installment_preview_nb_inv_error").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_nubank_nb_inv").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun ui05_nubankDialog_hidesInstallmentControlsForPixDebitRefundDeclined() {
        val cats = listOf(Category(id = 10L, name = "Outros", icon = "🪙", color = "#546E7A", type = "expense"))
        val nonCreditItems = listOf(
            makePending("p_pix_sent", NubankMovementType.PIX_SENT, "pix_debit", 4000L, "Pix Maria"),
            makePending("p_pix_recv", NubankMovementType.PIX_RECEIVED, "pix_debit", 9000L, "Pix Ana"),
            makePending("p_debit", NubankMovementType.DEBIT_PURCHASE, "pix_debit", 3000L, "Padaria"),
            makePending("p_refund", NubankMovementType.REFUND, "credit_card", 5000L, "Estorno"),
            makePending("p_declined", NubankMovementType.PURCHASE_DECLINED, "credit_card", 2000L, "Recusada")
        )

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = nonCreditItems,
                    expenseCategories = cats,
                    onConfirmWithOptions = { _, _ -> },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        nonCreditItems.forEach { item ->
            assertEquals(
                "Não deve exibir controle de parcelamento para ${item.parsedMovement.movementType}",
                0,
                composeRule.onAllNodesWithTag("nubank_installment_switch_${item.id}").fetchSemanticsNodes().size
            )
        }
    }
}
