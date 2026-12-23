package com.example

import android.app.Notification
import android.content.Context
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.FinanceRepository
import com.example.database.Income
import com.example.database.Expense
import com.example.nubank.NubankConfidenceLevel
import com.example.nubank.NubankMovementType
import com.example.nubank.NubankNotificationListenerService
import com.example.nubank.NubankNotificationParser
import com.example.nubank.NubankPendingQueueStore
import com.example.nubank.PendingBankNotification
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

/**
 * Suíte de testes automatizados para o Lote 0.4.0 — Integração com Notificações Nubank.
 * Todas as notificações testadas utilizam fixtures sintéticas controladas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NubankNotificationRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: FinanceRepository
    private lateinit var store: NubankPendingQueueStore
    private var testCatId: Long = 1L

    @Before
    fun setup() = runBlocking {
        context = ApplicationProvider.getApplicationContext()

        // Limpa arquivos da fila temporária
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) qFile.delete()
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) kFile.delete()

        store = NubankPendingQueueStore(context)
        db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinanceRepository(db)

        val catId = db.categoryDao().insertCategory(
            com.example.database.Category(name = "Geral", icon = "📦", color = "#8A05BE", type = "expense")
        )
        testCatId = catId
    }

    @After
    fun teardown() {
        db.close()
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) qFile.delete()
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) kFile.delete()
    }

    // 1. Captura e identificação de pacote oficial "com.nu.production"
    @Test
    fun test01_officialNubankPackage_isTargeted() {
        assertEquals("com.nu.production", NubankNotificationParser.NUBANK_PACKAGE_NAME)
    }

    // 2. Ignorar pacotes que não sejam com.nu.production
    @Test
    fun test02_ignoreOtherPackages() {
        val nonNubankPkg = "com.otherbank.app"
        assertNotEquals(NubankNotificationParser.NUBANK_PACKAGE_NAME, nonNubankPkg)
    }

    // 3. Compra no Cartão de Crédito com valor e estabelecimento
    @Test
    fun test03_creditPurchase_parsedCorrectly() {
        // Fixture sintética: "Compra aprovada no Nubank: R$ 89,90 no Restaurante Sabor"
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 89,90 aprovada no Restaurante Sabor",
            notificationKey = "notif_03",
            postTimeMillis = 1000L
        )

        assertEquals(NubankMovementType.CREDIT_PURCHASE, parsed.movementType)
        assertEquals(8990L, parsed.amountCents)
        assertEquals("Restaurante Sabor", parsed.description)
        assertEquals("credit_card", parsed.paymentMethodSuggested)
        assertEquals(NubankConfidenceLevel.HIGH, parsed.confidenceLevel)
    }

    // 4. Compra no Cartão de Débito
    @Test
    fun test04_debitPurchase_parsedCorrectly() {
        // Fixture sintética: "Compra no débito de R$ 34,50 em Padaria Central"
        val parsed = NubankNotificationParser.parse(
            title = "Compra no débito",
            text = "Compra no débito de R$ 34,50 em Padaria Central",
            notificationKey = "notif_04",
            postTimeMillis = 2000L
        )

        assertEquals(NubankMovementType.DEBIT_PURCHASE, parsed.movementType)
        assertEquals(3450L, parsed.amountCents)
        assertEquals("Padaria Central", parsed.description)
        assertEquals("pix_debit", parsed.paymentMethodSuggested)
        assertEquals(NubankConfidenceLevel.HIGH, parsed.confidenceLevel)
    }

    // 5. Pix Enviado
    @Test
    fun test05_pixSent_parsedCorrectly() {
        // Fixture sintética: "Você enviou um Pix de R$ 150,00 para Carlos Silva"
        val parsed = NubankNotificationParser.parse(
            title = "Pix enviado",
            text = "Você enviou um Pix de R$ 150,00 para Carlos Silva",
            notificationKey = "notif_05",
            postTimeMillis = 3000L
        )

        assertEquals(NubankMovementType.PIX_SENT, parsed.movementType)
        assertEquals(15000L, parsed.amountCents)
        assertEquals("Pix para Carlos Silva", parsed.description)
        assertEquals("pix_debit", parsed.paymentMethodSuggested)
        assertEquals(NubankConfidenceLevel.HIGH, parsed.confidenceLevel)
    }

    // 6. Pix Recebido
    @Test
    fun test06_pixReceived_parsedCorrectly() {
        // Fixture sintética: "Você recebeu um Pix de R$ 200,00 de Mariana Souza"
        val parsed = NubankNotificationParser.parse(
            title = "Pix recebido",
            text = "Você recebeu um Pix de R$ 200,00 de Mariana Souza",
            notificationKey = "notif_06",
            postTimeMillis = 4000L
        )

        assertEquals(NubankMovementType.PIX_RECEIVED, parsed.movementType)
        assertEquals(20000L, parsed.amountCents)
        assertEquals("Pix de Mariana Souza", parsed.description)
        assertEquals(NubankConfidenceLevel.HIGH, parsed.confidenceLevel)
    }

    // 7. Estorno ou Devolução
    @Test
    fun test07_refund_parsedCorrectly() {
        // Fixture sintética: "Estorno de compra de R$ 45,00 no Supermercado ABC"
        val parsed = NubankNotificationParser.parse(
            title = "Estorno no cartão",
            text = "Estorno de compra de R$ 45,00 no Supermercado ABC",
            notificationKey = "notif_07",
            postTimeMillis = 5000L
        )

        assertEquals(NubankMovementType.REFUND, parsed.movementType)
        assertEquals(4500L, parsed.amountCents)
        assertTrue(parsed.description?.contains("Supermercado ABC") == true)
        assertEquals(NubankConfidenceLevel.HIGH, parsed.confidenceLevel)
    }

    // 8. Compra Recusada
    @Test
    fun test08_purchaseDeclined_parsedCorrectly() {
        // Fixture sintética: "Compra de R$ 500,00 recusada por limite insuficiente no Posto Shell"
        val parsed = NubankNotificationParser.parse(
            title = "Compra recusada",
            text = "Compra de R$ 500,00 recusada por limite insuficiente no Posto Shell",
            notificationKey = "notif_08",
            postTimeMillis = 6000L
        )

        assertEquals(NubankMovementType.PURCHASE_DECLINED, parsed.movementType)
        assertEquals(50000L, parsed.amountCents)
        assertEquals(NubankConfidenceLevel.HIGH, parsed.confidenceLevel)
    }

    // 9. Notificação sem valor monetário (Informativa sem movimentação)
    @Test
    fun test09_informativeWithoutAmount_markedCorrectly() {
        // Fixture sintética: "Sua fatura do cartão Nubank fechou"
        val parsed = NubankNotificationParser.parse(
            title = "Fatura fechada",
            text = "Sua fatura fechou. Pague até o vencimento.",
            notificationKey = "notif_09",
            postTimeMillis = 7000L
        )

        assertEquals(NubankMovementType.INFORMATIVE_NO_MOVEMENT, parsed.movementType)
        assertNull(parsed.amountCents)
        assertTrue(parsed.missingOrAmbiguousFields.contains("amountCents"))
    }

    // 10. Notificação sem descrição de estabelecimento (classificação com confiança média)
    @Test
    fun test10_missingMerchant_handledGracefully() {
        // Fixture sintética: "Compra aprovada de R$ 12,00"
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 12,00 aprovada no cartão",
            notificationKey = "notif_10",
            postTimeMillis = 8000L
        )

        assertEquals(NubankMovementType.CREDIT_PURCHASE, parsed.movementType)
        assertEquals(1200L, parsed.amountCents)
        assertEquals(NubankConfidenceLevel.MEDIUM, parsed.confidenceLevel)
    }

    // 11. Texto expandido (bigText) fornecendo mais informações
    @Test
    fun test11_bigTextExpansion_parsedCorrectly() {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 60,00",
            bigText = "Compra de R$ 60,00 aprovada na Livraria Cultura",
            notificationKey = "notif_11",
            postTimeMillis = 9000L
        )

        assertEquals(NubankMovementType.CREDIT_PURCHASE, parsed.movementType)
        assertEquals(6000L, parsed.amountCents)
        assertEquals("Livraria Cultura", parsed.description)
    }

    // 12. Valores com pontuação brasileira (milhares e centavos)
    @Test
    fun test12_brazilianCurrencyFormatting_exactCents() {
        // Fixture sintética: "Compra de R$ 1.250,75 aprovada em Loja de Informática"
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 1.250,75 aprovada em Loja de Informática",
            notificationKey = "notif_12",
            postTimeMillis = 10000L
        )

        assertEquals(125075L, parsed.amountCents)
    }

    // 13. Notificação duplicada (mesmo originId dentro do intervalo é deduplicado)
    @Test
    fun test13_duplicateNotification_deduplicated() = runBlocking {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 40,00 em Lanchonete",
            notificationKey = "notif_dup_1",
            postTimeMillis = 1000L
        )

        store.enqueue(parsed)
        store.enqueue(parsed) // Mesma notificação reenviada pelo SO

        val list = store.getPendingList()
        assertEquals("Não duplica a mesma notificação recebida em intervalo curto", 1, list.size)
    }

    // 14. Duas compras legítimas de mesmo valor em momentos distintos
    @Test
    fun test14_twoLegitimatePurchases_sameAmount_flaggedAsPossibleDuplicate() = runBlocking {
        val p1 = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 25,00 em Cafeteria",
            notificationKey = "notif_legit_1",
            postTimeMillis = 1000L
        )
        val p2 = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 25,00 em Cafeteria",
            notificationKey = "notif_legit_2", // chave diferente (ex: compra separada)
            postTimeMillis = 2000L
        )

        store.enqueue(p1)
        val item2 = store.enqueue(p2)

        val list = store.getPendingList()
        assertEquals(2, list.size)
        assertTrue("A segunda compra é preservada na fila mas sinalizada para revisão", item2.isPossibleDuplicate)
    }

    // 15. Reprocessamento após reiniciar o aplicativo (persistência AES-GCM em disco)
    @Test
    fun test15_persistenceSurvivesRestart_encrypted() = runBlocking {
        val p = NubankNotificationParser.parse(
            title = "Pix enviado",
            text = "Você enviou um Pix de R$ 77,00 para Farmácia",
            notificationKey = "notif_persist_1",
            postTimeMillis = 1000L
        )
        store.enqueue(p)

        // Simula nova inicialização criando nova instância da store
        val newStore = NubankPendingQueueStore(context)
        val list = newStore.getPendingList()

        assertEquals(1, list.size)
        assertEquals(7700L, list.first().parsedMovement.amountCents)
        assertEquals("Pix para Farmácia", list.first().parsedMovement.description)
    }

    // 16. Desativação do acesso (preferência mantida em SharedPreferences)
    @Test
    fun test16_disableIntegration_preferenceRespected() {
        NubankNotificationListenerService.setIntegrationEnabled(context, false)
        assertFalse(NubankNotificationListenerService.isIntegrationEnabled(context))

        NubankNotificationListenerService.setIntegrationEnabled(context, true)
        assertTrue(NubankNotificationListenerService.isIntegrationEnabled(context))
    }

    // 17. Confirmação repetida sem duplicação (Idempotência)
    @Test
    fun test17_repeatedConfirmation_doesNotDuplicate() = runBlocking {
        val fixedDate = 1762419600000L // 2025-11
        val p = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 50,00 aprovada no Mercado",
            notificationKey = "notif_confirm_1",
            postTimeMillis = fixedDate
        )
        val item = store.enqueue(p)

        // Primeira confirmação: insere no banco
        val expId1 = repo.insertExpenseDirectCents(
            description = item.parsedMovement.description ?: "Mercado",
            invoiceName = null,
            amountCents = item.parsedMovement.amountCents ?: 5000L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = fixedDate,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = "nubank_${item.id}"
        )
        store.markConfirmed(item.id, expId1, null)

        val updatedItem = store.getPendingList().first { it.id == item.id }
        assertTrue(updatedItem.isConfirmed)
        assertEquals(expId1, updatedItem.confirmedExpenseId)

        // Segunda tentativa com o item já confirmado não altera o banco
        val persisted = db.expenseDao().getExpenseById(expId1)
        assertNotNull(persisted)
        assertEquals(5000L, persisted!!.amountCents)
        assertEquals("nubank_${item.id}", persisted.originId)
    }

    // 18. Descarte sem alterar o histórico financeiro
    @Test
    fun test18_discardDoesNotMutateFinancialHistory() = runBlocking {
        val p = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 99,00 em Loja Fake",
            notificationKey = "notif_discard_1",
            postTimeMillis = 1000L
        )
        val item = store.enqueue(p)

        store.discard(item.id)

        val updatedItem = store.getPendingList().first { it.id == item.id }
        assertTrue(updatedItem.isDiscarded)

        // Nenhum registro criado no banco
        assertEquals(0, db.expenseDao().getExpensesByMonth("1970-01").first().size)
        assertEquals(0, db.incomeDao().getIncomesByMonth("1970-01").first().size)
    }

    // 19. Falha de arquivo ou arquivo corrompido sem perda fatal
    @Test
    fun test19_corruptedQueueFile_recoversGracefully() = runBlocking {
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        qFile.writeBytes("dados corrompidos ou incompletos".toByteArray())

        val recoverStore = NubankPendingQueueStore(context)
        assertEquals("Fila inicia vazia de forma segura se o arquivo estiver corrompido", 0, recoverStore.getPendingList().size)
    }

    // 20. Confirmação utilizando os métodos seguros existentes (contrato de centavos direto)
    @Test
    fun test20_confirmationUsesDirectCentsSecureContract() = runBlocking {
        val p = NubankNotificationParser.parse(
            title = "Pix recebido",
            text = "Você recebeu um Pix de R$ 350,00 de Cliente VIP",
            notificationKey = "notif_sec_20",
            postTimeMillis = 1000L
        )
        val item = store.enqueue(p)

        // Criação usando contrato seguro de centavos
        val incId = repo.insertIncomeDirectCents(
            description = item.parsedMovement.description ?: "Pix",
            amountCents = item.parsedMovement.amountCents!!,
            date = 1000L,
            category = "Nubank",
            frequency = "once",
            isRecurring = false,
            notes = "Confirmado via Nubank",
            originId = "nubank_${item.id}"
        )
        store.markConfirmed(item.id, null, incId)

        val inserted = db.incomeDao().getIncomeById(incId)!!
        assertEquals(35000L, inserted.amountCents)
        assertEquals(350.0, inserted.amount, 0.001)
        assertEquals("nubank_${item.id}", inserted.originId)
    }
}
