package com.example

import android.graphics.BitmapFactory
import java.io.File
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.performTouchInput
import android.app.Application
import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import com.example.database.FinanceViewModel
import com.example.ui.forms.TransactionFormSheet
import com.example.ui.forms.FormEntryMode
import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.nubank.*
import com.example.ui.components.FluidGlowBottomBar
import com.example.ui.components.NubankPendingReviewDialog
import com.example.ui.theme.FinanceAppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h820dp-port-mdpi")
class Finance21InteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun floatingTabsSelectTheLogicalDestination() {
        ui.setContent {
            var tab by remember { mutableStateOf(CurrentTab.INICIO) }
            FinanceAppTheme { FluidGlowBottomBar(tab, { tab = it }) }
        }
        listOf("movimentacoes", "ajustes", "analises", "inicio").forEach { tab ->
            ui.onNodeWithTag("nav_tab_$tab").performClick().assertIsSelected()
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun holdingATabDoesNotPaintItsRectangularTouchArea() {
        ui.setContent {
            var tab by remember { mutableStateOf(CurrentTab.INICIO) }
            FinanceAppTheme { FluidGlowBottomBar(tab, { tab = it }) }
        }
        val bar = ui.onNodeWithTag("bottom_nav_bar")
        val tab = ui.onNodeWithTag("nav_tab_ajustes")
        val image = File.createTempFile("dock-press", ".png")
        fun snapshot(): android.graphics.Bitmap {
            bar.captureRoboImage(filePath = image.absolutePath,
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
            return requireNotNull(BitmapFactory.decodeFile(image.absolutePath))
        }
        try {
            val idle = snapshot()
            tab.performTouchInput { down(center) }
            ui.mainClock.advanceTimeBy(160)
            assertTrue("A held tab must not paint a rectangular overlay", idle.sameAs(snapshot()))
            tab.performTouchInput { up() }
            tab.assertIsSelected()
        } finally {
            image.delete()
        }
    }

    @Test fun declinedNoticeOnlyOffersArchive() {
        val item = PendingBankNotification("declined", NubankParsedMovement(
            NubankMovementType.PURCHASE_DECLINED, 5000, "Loja", null, 1L, null,
            "refused", NubankConfidenceLevel.HIGH, rawTitle = null, rawText = null
        ), 1L)
        var archived = false
        ui.setContent {
            FinanceAppTheme {
                NubankPendingReviewDialog(listOf(item), onDiscard = { archived = true }, onDismiss = {})
            }
        }
        ui.onNodeWithTag("confirm_nubank_declined").assertDoesNotExist()
        ui.onNodeWithTag("edit_nubank_declined").assertDoesNotExist()
        ui.onNodeWithTag("archive_nubank_declined").performScrollTo().performClick()
        assertTrue(archived)
    }

    @Test fun simulationComparesTheSamePurchaseBeforeSaving() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val vm = FinanceViewModel(app)
        val db = AppDatabase.getDatabase(app)
        ui.setContent { FinanceAppTheme {
            TransactionFormSheet(viewModel = vm, initialMode = FormEntryMode.EXPENSE,
                editingExpense = null, editingIncome = null, onDismiss = {})
        } }
        ui.onNodeWithTag("form_description_input").performScrollTo().performTextInput("Compra Simulada")
        ui.onNodeWithTag("form_amount_input").performScrollTo().performTextInput("600")
        ui.onNodeWithTag("form_payment_method_chip_credit_card").performScrollTo().performClick()
        ui.onNodeWithTag("form_installment_switch").performScrollTo().performClick()
        ui.onNodeWithTag("form_installment_count_input").performScrollTo().performTextReplacement("3")
        ui.onNodeWithTag("form_installment_preview_summary").assertTextContains("200,00", substring = true)
        ui.onNodeWithTag("toggle_invoice_simulator").performScrollTo().performClick()
        ui.onNodeWithTag("simulate_6x").performScrollTo().performClick()
        ui.onNodeWithTag("form_installment_preview_summary").assertTextContains("100,00", substring = true)
        assertTrue(runBlocking { db.expenseDao().getAllExpenses().first().none { it.description == "Compra Simulada" } })
        ui.onNodeWithTag("form_submit_button").performScrollTo().performClick()
        ui.waitUntil(15_000) {
            runBlocking { db.expenseDao().getAllExpenses().first().count { it.description == "Compra Simulada" } == 6 }
        }
        val rows = runBlocking { db.expenseDao().getAllExpenses().first().filter { it.description == "Compra Simulada" } }
        assertEquals(60000L, rows.sumOf { it.amountCents })
        assertEquals(6, rows.distinctBy { it.month }.size)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun categoryPencilEditsTheBudgetAndCategoryRowOpensTheStatement() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val db = AppDatabase.getDatabase(app)
        val now = System.currentTimeMillis()
        val month = com.example.database.RecurrenceScheduleCalculator.yearMonthFromMillis(now)
        val category = Category(name = "Passeios", icon = "🚗", color = "#69877B", type = "expense")
        val id = runBlocking {
            val categoryId = db.categoryDao().insertCategory(category)
            db.expenseDao().insertExpense(com.example.database.Expense(description = "Passeio de teste",
                amount = 42.0, categoryId = categoryId, paymentMethod = "pix_debit", date = now, month = month))
            categoryId
        }
        val vm = FinanceViewModel(app)
        ui.setContent { FinanceAppTheme { CadeMinhaGranaRoot(vm) } }
        ui.onNodeWithTag("nav_tab_analises").performClick()
        ui.waitUntil(15_000) { vm.categoryBreakdown.value.any { it.categoryId == id } }
        ui.onNodeWithTag("analytics_lazy_column").performScrollToNode(hasTestTag("edit_budget_$id"))
        ui.onNodeWithTag("edit_budget_$id").performClick()
        ui.onNodeWithText("Teto por Categoria").assertExists()
        ui.onNodeWithText("Cancelar").performScrollTo().performClick()
        ui.onNodeWithTag("open_category_$id").performClick()
        ui.onNodeWithTag("nav_tab_movimentacoes").assertIsSelected()
        assertEquals(setOf(id), vm.selectedCategories.value)
        assertEquals(month, vm.currentMonth.value)
    }

    @Test fun favoriteReopensWithItsCategoryAndSavesOnce() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = AppDatabase.getDatabase(context)
        val category = Category(name = "Cafés", icon = "☕", color = "#80695D", type = "expense", syncUuid = "fav-cafes")
        val categoryId = runBlocking { db.categoryDao().insertCategory(category) }
        QuickAddFavorites.pin(context, "Café favorito", category)
        QuickAddFavorites.pin(context, "café favorito", category)
        val favorite = QuickAddFavorites.list(context).single()
        var finished = false
        ui.setContent { FinanceAppTheme { QuickAddScreen(favorite.id) { finished = true } } }
        ui.waitUntil(15_000) {
            runCatching { ui.onNodeWithTag("quick_add_description_input").assertTextContains("Café favorito"); true }.getOrDefault(false)
        }
        ui.onNodeWithTag("quick_add_amount_input").performScrollTo().performTextInput("12,75")
        ui.onNodeWithTag("quick_add_submit_btn").performScrollTo().performClick()
        ui.waitUntil(15_000) {
            runBlocking { db.expenseDao().getAllExpenses().first().any { it.description == "Café favorito" } } || finished
        }
        val saved = runBlocking { db.expenseDao().getAllExpenses().first().single { it.description == "Café favorito" } }
        assertEquals(1275L, saved.amountCents)
        assertEquals(categoryId, saved.categoryId)
        QuickAddFavorites.remove(context, favorite.id)
        assertTrue(QuickAddFavorites.list(context).isEmpty())
    }
}
