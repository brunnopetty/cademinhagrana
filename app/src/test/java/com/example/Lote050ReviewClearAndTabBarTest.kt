package com.example

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import com.example.nubank.NubankConfidenceLevel
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankParsedMovement
import com.example.nubank.PendingBankNotification
import com.example.ui.components.FluidGlowBottomBar
import com.example.ui.components.NubankPendingReviewDialog
import com.example.ui.theme.MyApplicationTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 2.4.2: X que apaga a descrição na revisão do Nubank e nome só na aba atual. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote050ReviewClearAndTabBarTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val item = PendingBankNotification(
        id = "c1",
        parsedMovement = NubankParsedMovement(
            movementType = NubankMovementType.CREDIT_PURCHASE,
            amountCents = 2500L,
            description = "PADARIA CENTRAL",
            invoiceNameSuggested = "PADARIA CENTRAL",
            timestampMillis = 1763000000000L,
            paymentMethodSuggested = "credit_card",
            notificationOriginId = "origin_c1",
            confidenceLevel = NubankConfidenceLevel.HIGH,
            rawTitle = "Compra aprovada",
            rawText = "Compra de R$ 25,00"
        ),
        capturedAtMillis = 1763000000000L
    )

    private fun text(value: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value))

    @Test
    fun clearButton_appearsWhileEditing_andErasesDescription() {
        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    onConfirm = { _, _, _, _, _ -> },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }
        val field = composeRule.onNodeWithTag("nubank_desc_input_c1")
        field.assert(text("PADARIA CENTRAL"))
        composeRule.onNodeWithTag("nubank_desc_input_c1_clear").assertDoesNotExist()

        field.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nubank_desc_input_c1_clear").performClick()
        composeRule.waitForIdle()

        field.assert(text(""))
        composeRule.onNodeWithTag("nubank_desc_input_c1_clear").assertDoesNotExist()
        // O nome na fatura não é apagado junto.
        composeRule.onNodeWithTag("nubank_invoice_input_c1").assert(text("PADARIA CENTRAL"))
    }

    @Test
    fun bottomBar_showsOnlyTheSelectedTabName() {
        composeRule.setContent {
            MyApplicationTheme {
                FluidGlowBottomBar(activeTab = CurrentTab.INICIO, onTabSelected = {})
            }
        }
        composeRule.onNodeWithTag("nav_tab_inicio").assertIsSelected()
        composeRule.onNodeWithText("Início").assertExists()
        listOf("Extrato", "Análises", "Ajustes").forEach {
            composeRule.onNodeWithText(it).assertDoesNotExist()
        }
    }
}
