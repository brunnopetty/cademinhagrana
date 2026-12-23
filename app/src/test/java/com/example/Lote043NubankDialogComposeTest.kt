package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import com.example.nubank.NubankConfidenceLevel
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankParsedMovement
import com.example.nubank.PendingBankNotification
import com.example.ui.components.NubankPendingReviewDialog
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Suíte de testes de interface Jetpack Compose para o Lote 0.4.3:
 * Valida o comportamento real do NubankPendingReviewDialog:
 * 1. Abertura com sugestão reconhecida já preenchida diretamente no campo editável.
 * 2. Abertura com campo vazio quando a sugestão for nula.
 * 3. Preservação da edição manual após recomposição e atualização da fila.
 * 4. Preservação do nome manual após edição da descrição.
 * 5. Apagamento completo do nome gera edição explícita vazia (""), e não null.
 * 6. Mudança de notificação usa a sugestão da nova notificação sem herdar a anterior.
 * 7. Mudança de configuração (StateRestorationTester) preserva o rascunho editado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote043NubankDialogComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun makePendingItem(
        id: String,
        description: String = "PADARIA CENTRAL",
        invoiceNameSuggested: String? = "PADARIA CENTRAL",
        amountCents: Long = 2500L
    ): PendingBankNotification {
        return PendingBankNotification(
            id = id,
            parsedMovement = NubankParsedMovement(
                movementType = NubankMovementType.CREDIT_PURCHASE,
                amountCents = amountCents,
                description = description,
                invoiceNameSuggested = invoiceNameSuggested,
                timestampMillis = 1763000000000L,
                paymentMethodSuggested = "credit_card",
                notificationOriginId = "origin_$id",
                confidenceLevel = NubankConfidenceLevel.HIGH,
                rawTitle = "Compra aprovada",
                rawText = "Compra de R$ 25,00"
            ),
            capturedAtMillis = 1763000000000L
        )
    }

    @Test
    fun test01_recognizedMerchant_opensPrefilledInEditableField() {
        val item = makePendingItem(id = "n1", invoiceNameSuggested = "SUPERMERCADO EXTRA")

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

        composeRule.onNodeWithTag("nubank_invoice_input_n1")
            .assertIsDisplayed()
            .assertTextContains("SUPERMERCADO EXTRA")
    }

    @Test
    fun test02_nullSuggestion_opensEmptyEditableField() {
        val item = makePendingItem(
            id = "n2",
            description = "Compra no Cartão",
            invoiceNameSuggested = null
        )

        var capturedInvoice: String? = "SENTINEL"

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    onConfirm = { _, _, _, customInvoice, _ -> capturedInvoice = customInvoice },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_invoice_input_n2")
            .assertIsDisplayed()

        // Sem digitar nada e confirmando, não envia nome inventado
        composeRule.onNodeWithTag("confirm_nubank_n2").performScrollTo().performClick()
        assertNull(capturedInvoice)
    }

    @Test
    fun test03_manualEdit_survivesRecompositionAndQueueUpdate() {
        val item1 = makePendingItem(id = "n3", invoiceNameSuggested = "PADARIA CENTRAL")
        val item2 = makePendingItem(id = "n3_extra", invoiceNameSuggested = "OUTRO LOCAL")
        var listState by mutableStateOf(listOf(item1))
        var capturedInvoice: String? = null

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listState,
                    onConfirm = { _, _, _, customInvoice, _ -> capturedInvoice = customInvoice },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_invoice_input_n3")
            .performTextReplacement("PADARIA DO JOAO")

        // Força atualização da fila (chegada de outra notificação) e recomposição
        composeRule.runOnUiThread {
            listState = listOf(item1, item2)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nubank_invoice_input_n3")
            .assertTextContains("PADARIA DO JOAO")

        composeRule.onNodeWithTag("confirm_nubank_n3").performScrollTo().performClick()
        assertEquals("PADARIA DO JOAO", capturedInvoice)
    }

    @Test
    fun test04_manualInvoiceEdit_preservedAfterEditingDescription() {
        val item = makePendingItem(id = "n4", description = "FARMACIA X", invoiceNameSuggested = "FARMACIA X")
        var capturedDesc: String? = null
        var capturedInvoice: String? = null

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    onConfirm = { _, _, desc, invoice, _ ->
                        capturedDesc = desc
                        capturedInvoice = invoice
                    },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_invoice_input_n4")
            .performTextReplacement("DROGARIA DA PRACA")
        composeRule.onNodeWithTag("nubank_desc_input_n4")
            .performTextReplacement("Remedios do mes")

        composeRule.onNodeWithTag("nubank_invoice_input_n4")
            .assertTextContains("DROGARIA DA PRACA")
        composeRule.onNodeWithTag("nubank_desc_input_n4")
            .assertTextContains("Remedios do mes")

        composeRule.onNodeWithTag("confirm_nubank_n4").performScrollTo().performClick()
        assertEquals("Remedios do mes", capturedDesc)
        assertEquals("DROGARIA DA PRACA", capturedInvoice)
    }

    @Test
    fun test05_clearingInvoiceName_sendsExplicitEmptyStringNotNull() {
        val item = makePendingItem(id = "n5", invoiceNameSuggested = "MERCADO CENTRAL")
        var capturedInvoice: String? = "SENTINEL"

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    onConfirm = { _, _, _, customInvoice, _ -> capturedInvoice = customInvoice },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_invoice_input_n5")
            .performTextClearance()

        composeRule.onNodeWithTag("confirm_nubank_n5").performScrollTo().performClick()
        assertNotNull("Edição explícita apagada deve enviar string vazia e nunca null", capturedInvoice)
        assertEquals("", capturedInvoice)
    }

    @Test
    fun test06_switchingNotification_initializesNewSuggestionWithoutLeakingPreviousEdit() {
        val itemA = makePendingItem(id = "n6_a", invoiceNameSuggested = "LOJA ALFA")
        val itemB = makePendingItem(id = "n6_b", invoiceNameSuggested = "LOJA BETA")
        var listState by mutableStateOf(listOf(itemA))

        composeRule.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listState,
                    onConfirm = { _, _, _, _, _ -> },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_invoice_input_n6_a")
            .performTextReplacement("NOME EDITADO NA A")

        composeRule.runOnUiThread {
            listState = listOf(itemB)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nubank_invoice_input_n6_b")
            .assertIsDisplayed()
            .assertTextContains("LOJA BETA")
    }

    @Test
    fun test07_configurationChange_restoresManualDraftViaRememberSaveable() {
        val restorationTester = StateRestorationTester(composeRule)
        val item = makePendingItem(id = "n7", invoiceNameSuggested = "ORIGINAL PARSER")
        var capturedInvoice: String? = null

        restorationTester.setContent {
            MyApplicationTheme {
                NubankPendingReviewDialog(
                    pendingList = listOf(item),
                    onConfirm = { _, _, _, customInvoice, _ -> capturedInvoice = customInvoice },
                    onDiscard = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("nubank_invoice_input_n7")
            .performTextReplacement("RASCUNHO POS ROTACAO")

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag("nubank_invoice_input_n7")
            .assertTextContains("RASCUNHO POS ROTACAO")

        composeRule.onNodeWithTag("confirm_nubank_n7").performScrollTo().performClick()
        assertEquals("RASCUNHO POS ROTACAO", capturedInvoice)
    }
}
