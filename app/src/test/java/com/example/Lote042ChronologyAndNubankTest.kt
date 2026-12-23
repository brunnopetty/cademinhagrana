package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Expense
import com.example.database.FinanceRepository
import com.example.database.UnifiedTransactionItem
import com.example.database.originalDate
import com.example.domain.PtBrDateUtils
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankNotificationParser
import com.example.nubank.NubankPendingQueueStore
import com.example.ui.transactions.TransactionsScreenOrganizer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar

/**
 * Suíte de testes automatizados para o Lote 0.4.2:
 * 1. Cronologia de compras parceladas baseada na data original de aquisição (originalDate).
 * 2. Posicionamento correto de parcelas com data futura no extrato histórico.
 * 3. Preservação da competência contábil, fatura e valor sem duplicações.
 * 4. Extração e preenchimento automático do nome do estabelecimento comercial em "Nome na fatura" via Nubank.
 * 5. Rejeição de frases genéricas e identificação de formas de pagamento sem suposições arbitrárias.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote042ChronologyAndNubankTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: FinanceRepository
    private lateinit var store: NubankPendingQueueStore
    private var testCatId: Long = 1L

    @Before
    fun setup() = runBlocking {
        context = ApplicationProvider.getApplicationContext()

        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) qFile.delete()
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) kFile.delete()

        store = NubankPendingQueueStore(context)
        db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinanceRepository(db)

        testCatId = db.categoryDao().insertCategory(
            com.example.database.Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense")
        )
    }

    @After
    fun teardown() {
        db.close()
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) qFile.delete()
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) kFile.delete()
    }

    private fun makeDateMillis(year: Int, monthIndex0: Int, day: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(year, monthIndex0, day, 12, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    // 1. Compra parcelada realizada em 30/10 com parcela em 30/11 é ordenada abaixo de compras avulsas de 05/11 e 08/11
    @Test
    fun test01_installmentChronology_orderedByOriginalPurchaseDate() {
        val dateOct30 = makeDateMillis(2026, Calendar.OCTOBER, 30)
        val dateNov05 = makeDateMillis(2026, Calendar.NOVEMBER, 5)
        val dateNov08 = makeDateMillis(2026, Calendar.NOVEMBER, 8)
        val dateNov30 = makeDateMillis(2026, Calendar.NOVEMBER, 30) // data da parcela 2

        // Despesa parcelada: Parcela 2 de 3, com data de vencimento/fatura em 30/11/2026,
        // mas compra realizada originalmente em 30/10/2026.
        val installment2 = Expense(
            id = 100L,
            description = "Smartphone Parcelado (2/3)",
            amount = 300.0,
            amountCents = 30000L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = dateNov30,
            month = "2026-11",
            isInstallment = true,
            currentInstallment = 2,
            totalInstallments = 3,
            isFixed = false
        )

        // Compras avulsas em Novembro
        val expenseNov05 = Expense(
            id = 101L,
            description = "Padaria Central",
            amount = 25.0,
            amountCents = 2500L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = dateNov05,
            month = "2026-11",
            isInstallment = false,
            isFixed = false
        )

        val expenseNov08 = Expense(
            id = 102L,
            description = "Supermercado Moderno",
            amount = 180.0,
            amountCents = 18000L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = dateNov08,
            month = "2026-11",
            isInstallment = false,
            isFixed = false
        )

        val items = listOf(
            UnifiedTransactionItem.ExpenseEntry(installment2),
            UnifiedTransactionItem.ExpenseEntry(expenseNov05),
            UnifiedTransactionItem.ExpenseEntry(expenseNov08)
        )

        val organized = TransactionsScreenOrganizer.organize(items)

        // Ordem esperada:
        // 1. 08/Nov (102L)
        // 2. 05/Nov (101L)
        // 3. 30/Out (100L - data original da compra parcelada, e NÃO 30/Nov!)
        val sortedList = organized.sortedNonFixed
        assertEquals(3, sortedList.size)
        assertEquals("Supermercado Moderno (08 Nov)", 102L, (sortedList[0] as UnifiedTransactionItem.ExpenseEntry).expense.id)
        assertEquals("Padaria Central (05 Nov)", 101L, (sortedList[1] as UnifiedTransactionItem.ExpenseEntry).expense.id)
        assertEquals("Smartphone Parcelado (originalmente 30 Out)", 100L, (sortedList[2] as UnifiedTransactionItem.ExpenseEntry).expense.id)

        // Agrupamento por dia:
        // Deve existir o grupo do dia 30/Out para a compra parcelada, e não dia 30/Nov
        val dayHeaders = organized.nonFixedGroupedByDay.map { it.first }
        val expectedDayOct30 = PtBrDateUtils.startOfDayMillis(dateOct30)
        assertTrue("Deve agrupar no dia 30/Out", dayHeaders.contains(expectedDayOct30))
    }

    // 2. Preservação estrita da competência contábil e do valor financeiro do mês
    @Test
    fun test02_installmentCompetenceAndAmountPreserved() = runBlocking {
        val dateOct10 = makeDateMillis(2026, Calendar.OCTOBER, 10)
        val dateNov10 = makeDateMillis(2026, Calendar.NOVEMBER, 10)

        val expId = repo.insertExpenseDirectCents(
            description = "Geladeira",
            invoiceName = "ELETRO SHOW",
            amountCents = 25000L, // R$ 250,00
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = dateOct10,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 10,
            creditCardId = null,
            creditCardName = "Nubank"
        )

        val parcel1 = db.expenseDao().getExpenseById(expId)!!
        assertEquals("2026-11", parcel1.month)
        assertEquals(25000L, parcel1.amountCents)
        assertEquals(dateOct10, parcel1.date)
        assertEquals("ELETRO SHOW", parcel1.invoiceName)

        // Verifica parcela 2 (alocada na competência "2026-12" mantendo date = 10/Nov,
        // mas originalDate (data da compra) aponta para 10/Outubro).
        val decExpenses = db.expenseDao().getExpensesByMonth("2026-12").first()
        val parcel2 = decExpenses.first { it.masterExpenseId == expId && it.currentInstallment == 2 }
        assertEquals("2026-12", parcel2.month)
        assertEquals(dateNov10, parcel2.date)
        assertEquals(
            PtBrDateUtils.startOfDayMillis(dateOct10),
            PtBrDateUtils.startOfDayMillis(parcel2.originalDate)
        )

        // Verifica cálculo do resumo de pagamento sem duplicação
        val summary = TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = decExpenses,
            selectedMethods = setOf("credit_card"),
            configs = emptyList()
        )
        assertEquals(25000L, summary.totalExpenseCents)
        assertEquals(1, summary.count)
    }

    // 3. Notificação Nubank extrai corretamente o estabelecimento e sugere em invoiceNameSuggested
    @Test
    fun test03_nubankExtractsMerchantToInvoiceNameSuggested() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 142,50 aprovada no SUPERMERCADO EXTRA",
            notificationKey = "key_notif_01"
        )

        assertEquals(NubankMovementType.CREDIT_PURCHASE, parsed.movementType)
        assertEquals(14250L, parsed.amountCents)
        assertEquals("SUPERMERCADO EXTRA", parsed.description)
        assertEquals("SUPERMERCADO EXTRA", parsed.invoiceNameSuggested)
        assertEquals("credit_card", parsed.paymentMethodSuggested)
    }

    // 4. Notificação com preposição "em" e caracteres com traço/número
    @Test
    fun test04_nubankExtractsComplexMerchantName() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 55,00 em DROGARIA SAO PAULO - FILIAL 12",
            notificationKey = "key_notif_02"
        )

        assertEquals("DROGARIA SAO PAULO - FILIAL 12", parsed.invoiceNameSuggested)
        assertEquals("DROGARIA SAO PAULO - FILIAL 12", parsed.description)
    }

    // 5. Rejeição de termos genéricos no extractMerchant
    @Test
    fun test05_rejectsGenericTermsAsMerchant() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 99,00 aprovada no cartão virtual",
            notificationKey = "key_notif_03"
        )

        // "cartão virtual" é termo genérico proibido
        assertNull(parsed.invoiceNameSuggested)
        assertEquals("Compra no Cartão", parsed.description)
    }

    // 6. Cenário J: notificação não reconhecida não presume cartão de crédito arbitrariamente
    @Test
    fun test06_unrecognizedNotification_doesNotDefaultToCreditCard() {
        val parsed = NubankNotificationParser.parse(
            title = "Movimentação estranha",
            text = "Operação de R$ 30,00 finalizada com sucesso",
            notificationKey = "key_notif_04"
        )

        assertNull("paymentMethodSuggested deve ser nulo para não forçar cartão de crédito", parsed.paymentMethodSuggested)
    }

    // 7. Compra Débito Nubank sugere "pix_debit" e preenche invoiceNameSuggested
    @Test
    fun test07_debitPurchase_suggestsDebitAndInvoiceName() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra no débito",
            text = "Compra de R$ 22,50 aprovada no débito na PADARIA REAL",
            notificationKey = "key_notif_05"
        )

        assertEquals(NubankMovementType.DEBIT_PURCHASE, parsed.movementType)
        assertEquals(2250L, parsed.amountCents)
        assertEquals("pix_debit", parsed.paymentMethodSuggested)
        assertEquals("PADARIA REAL", parsed.invoiceNameSuggested)
    }

    // 8. Fila encriptada salva e carrega invoiceNameSuggested com integridade
    @Test
    fun test08_encryptedQueuePreservesInvoiceNameSuggested() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 88,00 no POSTO IPIRANGA",
            notificationKey = "key_notif_06"
        )
        val enqueued = store.enqueue(parsed)
        assertEquals("POSTO IPIRANGA", enqueued.parsedMovement.invoiceNameSuggested)

        // Reabre store a partir do arquivo criptografado gravado em disco
        val newStore = NubankPendingQueueStore(context)
        val list = newStore.getPendingList()
        val restored = list.find { it.id == enqueued.id }

        assertNotNull(restored)
        assertEquals("POSTO IPIRANGA", restored!!.parsedMovement.invoiceNameSuggested)
    }

    // 9. Confirmação persiste invoiceName no Room v10 sem alterações de esquema
    @Test
    fun test09_confirmationPersistsInvoiceNameToRoom() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 150,00 no MERCADO MUNICIPAL",
            notificationKey = "key_notif_07"
        )
        val item = store.enqueue(parsed)

        // Persistência direta em Room
        val expId = repo.insertExpenseDirectCents(
            description = item.parsedMovement.description ?: "Despesa",
            invoiceName = item.parsedMovement.invoiceNameSuggested,
            amountCents = item.parsedMovement.amountCents ?: 15000L,
            categoryId = testCatId,
            paymentMethod = item.parsedMovement.paymentMethodSuggested ?: "credit_card",
            date = System.currentTimeMillis(),
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = "nubank_${item.id}"
        )

        val inserted = db.expenseDao().getExpenseById(expId)!!
        assertEquals("MERCADO MUNICIPAL", inserted.invoiceName)
        assertEquals("MERCADO MUNICIPAL", inserted.description)
        assertEquals(15000L, inserted.amountCents)
        assertEquals("nubank_${item.id}", inserted.originId)
    }
}
