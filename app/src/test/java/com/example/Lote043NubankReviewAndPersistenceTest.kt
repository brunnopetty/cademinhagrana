package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.FinanceViewModel
import com.example.nubank.NubankNotificationListenerService
import com.example.nubank.NubankNotificationParser
import com.example.nubank.NubankPendingQueueStore
import com.example.nubank.PendingBankNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Suíte de testes automatizados do Lote 0.4.3:
 * - 6.1 Parser (extração segura de estabelecimento, cortes de sufixos, fallback por título e rejeição de genéricos)
 * - 6.3 Integração real ViewModel + Room (FinanceViewModel.confirmNubankMovement -> Room Expense.invoiceName + Fila Criptografada)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote043NubankReviewAndPersistenceTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var store: NubankPendingQueueStore
    private var testCatId: Long = 1L

    @Before
    fun setup() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        db = AppDatabase.getDatabase(context)
        store = NubankNotificationListenerService.getStore(context)

        clearAllState()

        testCatId = db.categoryDao().insertCategory(
            Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense")
        )
    }

    @After
    fun teardown() = runBlocking {
        clearAllState()
    }

    private suspend fun clearAllState() {
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.categoryDao().deleteAllCategories()

        val existing = store.getPendingList()
        for (item in existing) {
            store.remove(item.id)
        }
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) qFile.delete()
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) kFile.delete()
    }

    private suspend fun confirmAndAwait(
        vm: FinanceViewModel,
        item: PendingBankNotification,
        customCents: Long? = null,
        customDescription: String? = null,
        customInvoiceName: String? = null,
        customPaymentMethod: String? = null,
        categoryId: Long? = testCatId
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        vm.confirmNubankMovement(
            pendingItem = item,
            customCents = customCents,
            customDescription = customDescription,
            customInvoiceName = customInvoiceName,
            customPaymentMethod = customPaymentMethod,
            categoryId = categoryId
        ) { success ->
            deferred.complete(success)
        }

        val deadline = System.currentTimeMillis() + 5_000L
        while (!deferred.isCompleted && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            delay(20)
        }
        assertTrue("Timeout aguardando confirmNubankMovement()", deferred.isCompleted)
        return deferred.await()
    }

    // =========================================================================
    // 6.1 TESTES DO PARSER DE ESTABELECIMENTO NUBANK
    // =========================================================================

    @Test
    fun parser01_stopsBeforeFinancialSuffix_noValorDe() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra aprovada em PADARIA CENTRAL no valor de R$ 25,00",
            notificationKey = "p_01"
        )
        assertEquals("PADARIA CENTRAL", parsed.invoiceNameSuggested)
        assertEquals("PADARIA CENTRAL", parsed.description)
        assertEquals(2500L, parsed.amountCents)
    }

    @Test
    fun parser02_stopsBeforeTemporalSuffix_asHora() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra aprovada em FARMÁCIA X às 14:30",
            notificationKey = "p_02"
        )
        assertEquals("FARMÁCIA X", parsed.invoiceNameSuggested)
    }

    @Test
    fun parser03_debitPurchase_extractsRealMerchantNotDebito() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra no débito",
            text = "Compra aprovada no débito na PADARIA REAL",
            notificationKey = "p_03"
        )
        assertEquals("PADARIA REAL", parsed.invoiceNameSuggested)
        assertEquals("pix_debit", parsed.paymentMethodSuggested)
    }

    @Test
    fun parser04_creditPurchase_extractsDirectMerchant() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra aprovada no SUPERMERCADO EXTRA",
            notificationKey = "p_04"
        )
        assertEquals("SUPERMERCADO EXTRA", parsed.invoiceNameSuggested)
    }

    @Test
    fun parser05_rejectsGenericTermsAndReturnsNull() {
        val genericTexts = listOf(
            "Compra aprovada no aplicativo",
            "Compra aprovada na internet",
            "Compra aprovada no estabelecimento",
            "Compra aprovada",
            "Compra realizada",
            "Cartão de crédito",
            "Compra no Nubank",
            "Pagamento realizado"
        )

        for ((idx, text) in genericTexts.withIndex()) {
            val merchant = NubankNotificationParser.extractMerchant(
                title = "Compra aprovada",
                text = text
            )
            assertNull("Texto genérico #$idx ('$text') não deve gerar estabelecimento", merchant)
        }
    }

    @Test
    fun parser06_titleFallback_whenTextHasOnlyAmount() {
        val fromTitlePreposition = NubankNotificationParser.extractMerchant(
            title = "Compra aprovada em PADARIA CENTRAL",
            text = "Valor R$ 50,00"
        )
        assertEquals("PADARIA CENTRAL", fromTitlePreposition)

        val fromStandaloneTitle = NubankNotificationParser.extractMerchant(
            title = "PADARIA CENTRAL",
            text = "Valor R$ 50,00"
        )
        assertEquals("PADARIA CENTRAL", fromStandaloneTitle)

        val fromGenericTitle = NubankNotificationParser.extractMerchant(
            title = "Compra aprovada",
            text = "Valor R$ 50,00"
        )
        assertNull(fromGenericTitle)
    }

    @Test
    fun parser07_preservesRealCommercialNamesWithCommonWords() {
        val casaDoPao = NubankNotificationParser.extractMerchant(
            title = "Compra aprovada",
            text = "Compra aprovada na Casa do Pão"
        )
        assertEquals("Casa do Pão", casaDoPao)

        val mercadoBomValor = NubankNotificationParser.extractMerchant(
            title = "Compra aprovada",
            text = "Compra aprovada no Mercado Bom Valor"
        )
        assertEquals("Mercado Bom Valor", mercadoBomValor)
    }

    // =========================================================================
    // 6.3 TESTES DE INTEGRAÇÃO REAL VIEWMODEL + ROOM (LOTE 0.4.3)
    // =========================================================================

    @Test
    fun integration01_quickConfirmWithoutEdit_persistsParserSuggestionInRoom() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 142,50 aprovada no SUPERMERCADO EXTRA",
            notificationKey = "int_01"
        )
        val item = store.enqueue(parsed)
        val vm = FinanceViewModel(app)

        val ok = confirmAndAwait(
            vm = vm,
            item = item,
            customInvoiceName = null // Usuário não editou
        )
        assertTrue(ok)

        val saved = db.expenseDao().getExpenseByOriginId("nubank_${item.id}")
        assertNotNull(saved)
        assertEquals("SUPERMERCADO EXTRA", saved!!.invoiceName)
        assertEquals("SUPERMERCADO EXTRA", saved.description)
        assertEquals(14250L, saved.amountCents)

        val updatedItem = store.getPendingList().first { it.id == item.id }
        assertTrue(updatedItem.isConfirmed)
        assertEquals(saved.id, updatedItem.confirmedExpenseId)
    }

    @Test
    fun integration02_manualEdit_persistsManualInvoiceNameInsteadOfSuggestion() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 75,00 aprovada no SUPERMERCADO EXTRA",
            notificationKey = "int_02"
        )
        val item = store.enqueue(parsed)
        val vm = FinanceViewModel(app)

        val ok = confirmAndAwait(
            vm = vm,
            item = item,
            customInvoiceName = "NOME MANUAL"
        )
        assertTrue(ok)

        val saved = db.expenseDao().getExpenseByOriginId("nubank_${item.id}")
        assertNotNull(saved)
        assertEquals("NOME MANUAL", saved!!.invoiceName)
    }

    @Test
    fun integration03_explicitClear_persistsNullInRoomAndDoesNotRevertToSuggestion() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 60,00 aprovada no SUPERMERCADO EXTRA",
            notificationKey = "int_03"
        )
        val item = store.enqueue(parsed)
        assertEquals("SUPERMERCADO EXTRA", item.parsedMovement.invoiceNameSuggested)

        val vm = FinanceViewModel(app)

        // String vazia "" representa campo explicitamente apagado pelo usuário
        val ok = confirmAndAwait(
            vm = vm,
            item = item,
            customInvoiceName = ""
        )
        assertTrue(ok)

        val saved = db.expenseDao().getExpenseByOriginId("nubank_${item.id}")
        assertNotNull(saved)
        assertNull(
            "Campo apagado pelo usuário ('') deve gravar null no Room e nunca voltar para invoiceNameSuggested",
            saved!!.invoiceName
        )
    }

    @Test
    fun integration04_absentSuggestionWithoutEdit_persistsNullWithoutInventingName() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 49,90 aprovada no aplicativo",
            notificationKey = "int_04"
        )
        assertNull(parsed.invoiceNameSuggested)
        val item = store.enqueue(parsed)

        val vm = FinanceViewModel(app)
        val ok = confirmAndAwait(
            vm = vm,
            item = item,
            customInvoiceName = null
        )
        assertTrue(ok)

        val saved = db.expenseDao().getExpenseByOriginId("nubank_${item.id}")
        assertNotNull(saved)
        assertNull(saved!!.invoiceName)
    }

    @Test
    fun integration05_absentSuggestionWithManualInput_persistsUserTypedName() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 33,00 aprovada no estabelecimento",
            notificationKey = "int_05"
        )
        assertNull(parsed.invoiceNameSuggested)
        val item = store.enqueue(parsed)

        val vm = FinanceViewModel(app)
        val ok = confirmAndAwait(
            vm = vm,
            item = item,
            customInvoiceName = "PADARIA NOVA"
        )
        assertTrue(ok)

        val saved = db.expenseDao().getExpenseByOriginId("nubank_${item.id}")
        assertNotNull(saved)
        assertEquals("PADARIA NOVA", saved!!.invoiceName)
    }

    @Test
    fun integration06_duplicateConfirmation_idempotencyPreventsSecondRoomRecord() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 110,00 em LIVRARIA CULTURA",
            notificationKey = "int_06"
        )
        val item = store.enqueue(parsed)
        val vm = FinanceViewModel(app)

        assertTrue(confirmAndAwait(vm = vm, item = item, customInvoiceName = "LIVRARIA CULTURA"))
        // Segunda chamada mesmo passando a instância ainda marcada como não confirmada
        assertTrue(confirmAndAwait(vm = vm, item = item, customInvoiceName = "LIVRARIA DUPLICADA"))

        val allExpenses = db.expenseDao().getAllExpenses().first()
        val matching = allExpenses.filter { it.originId == "nubank_${item.id}" }
        assertEquals(1, matching.size)
        assertEquals("LIVRARIA CULTURA", matching.first().invoiceName)
    }

    @Test
    fun integration07_encryptedQueueRestart_restoresSuggestionAndConfirmsToRoom() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 88,00 no POSTO IPIRANGA",
            notificationKey = "int_07"
        )
        val enqueued = store.enqueue(parsed)
        assertEquals("POSTO IPIRANGA", enqueued.parsedMovement.invoiceNameSuggested)

        // Simula reinício do app recarregando a fila criptografada do disco AES-256-GCM
        val reopenedStore = NubankPendingQueueStore(context)
        val restored = reopenedStore.getPendingList().firstOrNull { it.id == enqueued.id }
        assertNotNull(restored)
        assertEquals("POSTO IPIRANGA", restored!!.parsedMovement.invoiceNameSuggested)

        val vm = FinanceViewModel(app)
        val ok = confirmAndAwait(vm = vm, item = restored, customInvoiceName = null)
        assertTrue(ok)

        val saved = db.expenseDao().getExpenseByOriginId("nubank_${enqueued.id}")
        assertNotNull(saved)
        assertEquals("POSTO IPIRANGA", saved!!.invoiceName)
    }
}
