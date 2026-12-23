package com.example

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.CanonicalEntityHasher
import com.example.database.Category
import com.example.database.Expense
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.PaymentMethodConfig
import com.example.database.SyncEntityType
import com.example.ui.forms.FormEntryMode
import com.example.ui.forms.TransactionFormSheet
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PaymentMethodsPoliMainhaTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        val db = AppDatabase.getDatabase(context)
        db.expenseDao().deleteAllExpenses()
        db.paymentMethodDao().deleteAllPaymentMethods()
        db.categoryDao().deleteAllCategories()
        context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        Unit
    }

    @Test
    fun freshInstall_prepopulatesOnlyPixCreditPoliAndMainha_withoutBoletoOrCash() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = FinanceRepository(db)
            repo.prepopulatePaymentMethods(context)

            val methods = db.paymentMethodDao().getAllPaymentMethods().first()
            assertEquals(listOf("pix_debit", "credit_card", "poli", "mainha"), methods.map { it.code })
            assertEquals(listOf("PIX / Débito", "Crédito", "Poli", "Mainha"), methods.map { it.label })
            assertTrue(methods.all { it.isEnabled && !it.isSplitPartner })
        } finally {
            db.close()
        }
    }

    @Test
    fun upgradeFromLegacyPaymentMethods_removesBoletoAndCash_promotesPoliAndMainha_andPreservesHistory() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val catId = db.categoryDao().insertCategory(
                Category(name = "Outros", icon = "🪙", color = "#546E7A", type = "expense")
            )
            // Simula base v2.0.9 já populada com Boleto, Dinheiro, Poli/Mainha ocultos (isSplitPartner = true) e um custom
            db.paymentMethodDao().insertPaymentMethods(
                listOf(
                    PaymentMethodConfig(code = "pix_debit", label = "PIX / Débito", icon = "⚡", isCardBased = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:pix_debit")),
                    PaymentMethodConfig(code = "credit_card", label = "Crédito", icon = "💳", isCardBased = true, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:credit_card")),
                    PaymentMethodConfig(code = "boleto", label = "Boleto", icon = "📄", isCardBased = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:boleto")),
                    PaymentMethodConfig(code = "cash", label = "Dinheiro", icon = "💵", isCardBased = false, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:cash")),
                    PaymentMethodConfig(code = "poli", label = "Poli", icon = "🤝", isCardBased = false, isSplitPartner = true, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:poli")),
                    PaymentMethodConfig(code = "mainha", label = "Mainha", icon = "🤝", isCardBased = false, isSplitPartner = true, syncUuid = CanonicalEntityHasher.seedSyncUuid("pm:mainha")),
                    PaymentMethodConfig(code = "vr", label = "Vale Refeição", icon = "🍽️", isCardBased = false, isSplitPartner = false)
                )
            )
            db.expenseDao().insertExpense(
                Expense(
                    description = "Conta Antiga",
                    amount = 80.0,
                    amountCents = 8000L,
                    categoryId = catId,
                    paymentMethod = "boleto",
                    date = 1763000000000L,
                    month = "2026-11"
                )
            )

            val repo = FinanceRepository(db)
            repo.prepopulatePaymentMethods(context)

            val methodsAfter = db.paymentMethodDao().getAllPaymentMethods().first()
            assertEquals(listOf("pix_debit", "credit_card", "poli", "mainha", "vr"), methodsAfter.map { it.code })
            assertTrue(methodsAfter.none { it.code == "boleto" || it.code == "cash" })

            val poli = methodsAfter.first { it.code == "poli" }
            val mainha = methodsAfter.first { it.code == "mainha" }
            assertFalse(poli.isSplitPartner)
            assertFalse(mainha.isSplitPartner)
            assertTrue(poli.isEnabled && mainha.isEnabled)

            // Tombstones registrados para sync
            assertNotNull(db.syncMetadataDao().getTombstone(SyncEntityType.PAYMENT_METHOD.name, CanonicalEntityHasher.seedSyncUuid("pm:boleto")))
            assertNotNull(db.syncMetadataDao().getTombstone(SyncEntityType.PAYMENT_METHOD.name, CanonicalEntityHasher.seedSyncUuid("pm:cash")))

            // Histórico de despesa antiga preservado
            val expenses = db.expenseDao().getAllExpenses().first()
            assertEquals(1, expenses.size)
            assertEquals("boleto", expenses.first().paymentMethod)

            // Após migração única, preferência manual do usuário (desativar Poli) é respeitada
            repo.savePaymentMethodConfig(poli.copy(isEnabled = false))
            repo.prepopulatePaymentMethods(context)
            assertFalse(db.paymentMethodDao().getByCode("poli")!!.isEnabled)
        } finally {
            db.close()
        }
    }

    @Test
    fun transactionFormSheet_displaysPoliAndMainha_hidesBoletoAndCash_andSavesExpenseWithPoli() = runBlocking {
        val db = AppDatabase.getDatabase(context)
        db.expenseDao().deleteAllExpenses()
        db.paymentMethodDao().deleteAllPaymentMethods()
        db.categoryDao().deleteAllCategories()
        db.categoryDao().insertCategory(Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense"))

        val vm = FinanceViewModel(app)
        val deadline = System.currentTimeMillis() + 5_000L
        while (db.paymentMethodDao().countPaymentMethods() == 0 && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            delay(25)
        }

        var dismissed by mutableStateOf(false)
        composeRule.setContent {
            MyApplicationTheme {
                TransactionFormSheet(
                    viewModel = vm,
                    initialMode = FormEntryMode.EXPENSE,
                    onDismiss = { dismissed = true }
                )
            }
        }

        val uiDeadline = System.currentTimeMillis() + 5_000L
        while (vm.paymentMethods.value.isEmpty() && System.currentTimeMillis() < uiDeadline) {
            ShadowLooper.idleMainLooper()
            delay(25)
        }
        composeRule.waitForIdle()

        // Garante que a seção de forma de pagamento esteja visível no scroll vertical antes do scroll horizontal nos chips
        composeRule.onNodeWithTag("form_fixed_chip").performScrollTo()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("form_payment_method_chip_pix_debit").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("form_payment_method_chip_credit_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("form_payment_method_chip_poli").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("form_payment_method_chip_mainha").performScrollTo().assertIsDisplayed()

        assertEquals(0, composeRule.onAllNodesWithTag("form_payment_method_chip_boleto").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("form_payment_method_chip_cash").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("form_amount_input").performScrollTo().performTextReplacement("75,50")
        composeRule.onNodeWithTag("form_description_input").performScrollTo().performTextReplacement("Almoço Poli")
        composeRule.onNodeWithTag("form_fixed_chip").performScrollTo()
        composeRule.onNodeWithTag("form_payment_method_chip_poli").performScrollTo().performClick()
        composeRule.onNodeWithTag("form_submit_button").performScrollTo().performClick()

        val saveDeadline = System.currentTimeMillis() + 5_000L
        while ((!dismissed || db.expenseDao().getAllExpenses().first().isEmpty()) && System.currentTimeMillis() < saveDeadline) {
            ShadowLooper.idleMainLooper()
            delay(25)
        }

        assertTrue(dismissed)
        val saved = db.expenseDao().getAllExpenses().first()
        assertEquals(1, saved.size)
        assertEquals("poli", saved.first().paymentMethod)
        assertEquals(7550L, saved.first().amountCents)
    }
}
