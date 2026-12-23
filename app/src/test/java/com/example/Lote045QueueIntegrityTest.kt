package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.nubank.NubankNotificationListenerService
import com.example.nubank.NubankNotificationParser
import com.example.nubank.NubankPendingQueueStore
import com.example.nubank.PendingPurchaseNotifier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Suíte obrigatória Lote 0.4.5 — Integridade da fila criptografada Nubank,
 * preservação contra corrupção/falha de chave AES e consistência de markConfirmed().
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote045QueueIntegrityTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var store: NubankPendingQueueStore
    private lateinit var notificationManager: NotificationManager
    private var testCatId: Long = 1L

    @Before
    fun setup() = runBlocking<Unit> {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        NubankNotificationListenerService.setIntegrationEnabled(context, true)
        PendingPurchaseNotifier.setOwnAlertsEnabled(context, true)
        NubankNotificationListenerService.resetStoreCacheForTests()

        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()

        db = AppDatabase.getDatabase(context)
        clearFiles()

        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.categoryDao().deleteAllCategories()

        testCatId = db.categoryDao().insertCategory(
            Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense")
        )
        store = NubankNotificationListenerService.getStore(context)
        ShadowLog.reset()
    }

    @After
    fun teardown() = runBlocking<Unit> {
        store.forceWriteFailureForTests = false
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.categoryDao().deleteAllCategories()
        NubankNotificationListenerService.resetStoreCacheForTests()
        clearFiles()
        notificationManager.cancelAll()
    }

    private fun clearFiles() {
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) {
            qFile.setWritable(true)
            qFile.setReadable(true)
            if (qFile.isDirectory) qFile.deleteRecursively() else qFile.delete()
        }
        val tmpFile = File(context.filesDir, "nubank_pending_queue_v1.tmp")
        if (tmpFile.exists()) {
            tmpFile.setWritable(true)
            tmpFile.delete()
        }
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) {
            kFile.setWritable(true)
            kFile.setReadable(true)
            if (kFile.isDirectory) kFile.deleteRecursively() else kFile.delete()
        }
    }

    private fun buildNubankSbn(
        title: String,
        text: String,
        id: Int = 501,
        keyTag: String = "sbn_045_$id",
        postTimeMillis: Long = 1763100000000L
    ): StatusBarNotification {
        val notification = Notification.Builder(context, "nubank_source")
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification_pending)
            .build()
        return StatusBarNotification(
            NubankNotificationParser.NUBANK_PACKAGE_NAME,
            NubankNotificationParser.NUBANK_PACKAGE_NAME,
            id,
            keyTag,
            10001,
            100,
            0,
            notification,
            Process.myUserHandle(),
            postTimeMillis
        )
    }

    private suspend fun confirmAndAwait(vm: FinanceViewModel, item: com.example.nubank.PendingBankNotification): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        vm.confirmNubankMovement(
            pendingItem = item,
            categoryId = testCatId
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

    @Test
    fun test01_trulyEmptyQueue_operatesNormallyWithHealthyEmptyState() = runBlocking<Unit> {
        assertTrue(store.integrityState.value is NubankPendingQueueStore.QueueIntegrityState.HealthyEmpty)
        assertEquals(0, store.getPendingList().size)

        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 42,00 aprovada no crédito em CAFÉ BRASIL",
            notificationKey = "lote045_t1"
        )
        val outcome = store.enqueueWithOutcome(parsed)
        assertTrue(outcome is NubankPendingQueueStore.EnqueueOutcome.Added)
        assertEquals(1, store.getPendingList().size)
        assertTrue(store.integrityState.value is NubankPendingQueueStore.QueueIntegrityState.HealthyLoaded)
    }

    @Test
    fun test02_corruptedQueueFile_preservesOriginalBytesAndSignalsRecoveryRequired() = runBlocking<Unit> {
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        val corruptedPayload = "corrupted-encrypted-payload-lote045-must-remain-intact-1234567890".toByteArray()
        qFile.writeBytes(corruptedPayload)
        File(context.filesDir, "nubank_queue.key").writeBytes(ByteArray(32) { 0x1A })

        NubankNotificationListenerService.resetStoreCacheForTests()
        ShadowLog.reset()
        val reopened = NubankNotificationListenerService.getStore(context)

        val state = reopened.integrityState.value
        assertTrue("Estado deve indicar recuperação necessária", state is NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired)
        val recovery = state as NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired
        assertEquals(NubankPendingQueueStore.QueueFailureReason.DECRYPTION_FAILED, recovery.reason)
        assertTrue(recovery.originalFilePreserved)
        assertEquals(0, reopened.getPendingList().size)

        assertTrue("Arquivo corrompido original deve permanecer no disco", qFile.exists())
        assertArrayEquals("Conteúdo original corrompido não pode ser alterado", corruptedPayload, qFile.readBytes())

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertTrue("Deve registrar falha estrutural em log", logs.contains("Falha ao ler fila criptografada"))
    }

    @Test
    fun test03_corruptedQueueFile_followedByNewNotification_doesNotOverwriteOriginal() = runBlocking<Unit> {
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        val corruptedPayload = "encrypted-ciphertext-with-pending-data-preserved-045".toByteArray()
        qFile.writeBytes(corruptedPayload)
        File(context.filesDir, "nubank_queue.key").writeBytes(ByteArray(32) { 0x2B })

        NubankNotificationListenerService.resetStoreCacheForTests()
        val reopened = NubankNotificationListenerService.getStore(context)
        assertTrue(reopened.integrityState.value is NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired)

        // Simula chegada de nova notificação Nubank pelo serviço e pelo store direto
        val service = Robolectric.buildService(NubankNotificationListenerService::class.java).create().get()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 119,90 aprovada no crédito em MERCADO NOVA VIDA",
            id = 503
        )
        val serviceOutcome = service.processStatusBarNotification(sbn)
        assertTrue(serviceOutcome is NubankPendingQueueStore.EnqueueOutcome.PersistenceFailed)
        assertEquals(
            "queue_recovery_required",
            (serviceOutcome as NubankPendingQueueStore.EnqueueOutcome.PersistenceFailed).reason
        )

        val directParsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 55,00 aprovada em PADARIA SOL",
            notificationKey = "lote045_t3_direct"
        )
        val directOutcome = reopened.enqueueWithOutcome(directParsed)
        assertTrue(directOutcome is NubankPendingQueueStore.EnqueueOutcome.PersistenceFailed)

        assertTrue("Arquivo original deve continuar existindo", qFile.exists())
        assertArrayEquals("Nova notificação não pode sobrescrever arquivo corrompido", corruptedPayload, qFile.readBytes())
        assertTrue(reopened.integrityState.value is NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired)
        assertEquals(0, Shadows.shadowOf(notificationManager).allNotifications.size)

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertFalse("Logs não devem expor nome de estabelecimento", logs.contains("MERCADO NOVA VIDA"))
        assertFalse("Logs não devem expor valores", logs.contains("119,90"))
    }

    @Test
    fun test04_missingOrCorruptedAesKey_reportsErrorWithoutFalseEmptyQueueAndShowsUiWarning() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 88,00 aprovada no crédito em LIVRARIA CENTRAL",
            notificationKey = "lote045_t4"
        )
        assertTrue(store.enqueueWithOutcome(parsed) is NubankPendingQueueStore.EnqueueOutcome.Added)

        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        val kFile = File(context.filesDir, "nubank_queue.key")
        val originalEncryptedBytes = qFile.readBytes()
        assertTrue(kFile.exists())

        // Caso A: Chave AES ausente
        assertTrue(kFile.delete())
        NubankNotificationListenerService.resetStoreCacheForTests()
        val missingKeyStore = NubankNotificationListenerService.getStore(context)
        val missingState = missingKeyStore.integrityState.value
        assertTrue(missingState is NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired)
        assertEquals(
            NubankPendingQueueStore.QueueFailureReason.KEY_MISSING,
            (missingState as NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired).reason
        )
        assertFalse("Leitura não deve recriar chave falsa quando arquivo de fila já existe", kFile.exists())
        assertArrayEquals("Arquivo criptografado deve permanecer intacto", originalEncryptedBytes, qFile.readBytes())

        // Caso B: Chave AES corrompida (tamanho inválido)
        kFile.writeBytes("badkey".toByteArray())
        NubankNotificationListenerService.resetStoreCacheForTests()
        val badKeyStore = NubankNotificationListenerService.getStore(context)
        val badKeyState = badKeyStore.integrityState.value
        assertTrue(badKeyState is NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired)
        assertEquals(
            NubankPendingQueueStore.QueueFailureReason.KEY_CORRUPTED,
            (badKeyState as NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired).reason
        )
        assertArrayEquals("Arquivo criptografado deve permanecer intacto com chave corrompida", originalEncryptedBytes, qFile.readBytes())

        // Verifica comunicação clara na UI (sem declarar fila vazia)
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                composeRule.onAllNodesWithTag("home_nubank_recovery_banner", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("home_nubank_recovery_banner", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun test05_markConfirmedWriteFailure_doesNotFalselyConfirmInMemoryState() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 73,40 aprovada no crédito em RESTAURANTE PORTO",
            notificationKey = "lote045_t5"
        )
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        assertTrue(qFile.exists())
        val bytesBefore = qFile.readBytes()

        // Simula falha real de persistência em disco
        store.forceWriteFailureForTests = true

        val directResult = store.markConfirmed(item.id, 999L, null)
        assertTrue("Falha de gravação deve retornar Failed", directResult is NubankPendingQueueStore.QueueMutationResult.Failed)
        assertEquals(
            NubankPendingQueueStore.QueueFailureReason.WRITE_FAILED,
            (directResult as NubankPendingQueueStore.QueueMutationResult.Failed).reason
        )
        assertFalse(
            "Estado em memória NÃO pode ficar confirmado se persistência falhou",
            store.getPendingList().first { it.id == item.id }.isConfirmed
        )
        assertEquals(NubankPendingQueueStore.QueueFailureReason.WRITE_FAILED, store.lastWriteFailure.value)
        assertArrayEquals("Arquivo em disco não pode ser alterado em falha de escrita", bytesBefore, qFile.readBytes())

        // Verifica também que discard() não marca em memória quando gravação falha
        val discardResult = store.discard(item.id)
        assertTrue(discardResult is NubankPendingQueueStore.QueueMutationResult.Failed)
        assertFalse(
            "Estado em memória NÃO pode ficar descartado se persistência falhou",
            store.getPendingList().first { it.id == item.id }.isDiscarded
        )

        store.forceWriteFailureForTests = false
    }

    @Test
    fun test06_writeFailure_doesNotCancelOwnNotification() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 150,00 aprovada no crédito em FARMACIA UNIAO",
            notificationKey = "lote045_t6"
        )
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val notifId = PendingPurchaseNotifier.notificationIdFor(item.id)
        PendingPurchaseNotifier.notifyPendingMovement(context, item, activePendingCount = 1)
        assertNotNull("Notificação própria deve estar ativa inicialmente", Shadows.shadowOf(notificationManager).getNotification(notifId))

        store.forceWriteFailureForTests = true

        val vm = FinanceViewModel(app)
        val confirmSuccess = confirmAndAwait(vm, item)
        assertFalse("Confirmação deve reportar falha quando fila não puder persistir", confirmSuccess)

        // Notificação própria NÃO pode ter sido cancelada
        assertNotNull(
            "Notificação própria deve permanecer ativa após falha de persistência da fila",
            Shadows.shadowOf(notificationManager).getNotification(notifId)
        )
        assertFalse(vm.nubankPendingList.value.first { it.id == item.id }.isConfirmed)

        // Tentar descartar com falha de escrita também preserva a notificação
        vm.discardNubankMovement(item)
        ShadowLooper.idleMainLooper()
        delay(100)
        assertNotNull(
            "Notificação própria deve permanecer ativa se descarte falhar ao persistir",
            Shadows.shadowOf(notificationManager).getNotification(notifId)
        )

        store.forceWriteFailureForTests = false
    }

    @Test
    fun test07_reconciliationRetryAfterTemporaryWriteFailure_persistsAndCancelsNotificationWithoutDuplicates() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 210,00 aprovada no crédito em SUPERMERCADO REAL",
            notificationKey = "lote045_t7"
        )
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val notifId = PendingPurchaseNotifier.notificationIdFor(item.id)
        PendingPurchaseNotifier.notifyPendingMovement(context, item, activePendingCount = 1)

        store.forceWriteFailureForTests = true

        val vm = FinanceViewModel(app)
        val firstConfirm = confirmAndAwait(vm, item)
        assertFalse(firstConfirm)

        // Room preservou o lançamento financeiro gravado com originId determinístico
        val expensesDuringFailure = db.expenseDao().getAllExpenses().first()
        assertEquals(1, expensesDuringFailure.size)
        assertEquals("nubank_${item.id}", expensesDuringFailure.first().originId)
        assertNotNull("Notificação ainda deve estar ativa antes da recuperação", Shadows.shadowOf(notificationManager).getNotification(notifId))
        assertFalse(store.getPendingList().first { it.id == item.id }.isConfirmed)

        // Falha temporária resolvida -> nova tentativa de reconciliação
        store.forceWriteFailureForTests = false
        vm.reconcileNubankQueueWithRoom()
        ShadowLooper.idleMainLooper()

        assertTrue(
            "Item deve ser marcado como confirmado após nova tentativa com sucesso",
            store.getPendingList().first { it.id == item.id }.isConfirmed
        )
        assertNull(
            "Notificação própria deve ser cancelada somente após persistência bem-sucedida",
            Shadows.shadowOf(notificationManager).getNotification(notifId)
        )

        // Reabre do disco para confirmar persistência real
        NubankNotificationListenerService.resetStoreCacheForTests()
        val reopened = NubankNotificationListenerService.getStore(context)
        assertTrue(reopened.getPendingList().first { it.id == item.id }.isConfirmed)
        assertEquals(1, db.expenseDao().getAllExpenses().first().size)
    }

    @Test
    fun test08_itemAlreadyInRoom_neverCreatesDuplicateMovementsAcrossRetries() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 95,00 aprovada no crédito em POSTO ESTRELA",
            notificationKey = "lote045_t8"
        )
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val notifId = PendingPurchaseNotifier.notificationIdFor(item.id)
        PendingPurchaseNotifier.notifyPendingMovement(context, item, activePendingCount = 1)

        val repo = FinanceRepository(db)
        val existingExpId = repo.insertExpenseDirectCents(
            description = "POSTO ESTRELA",
            invoiceName = "POSTO ESTRELA",
            amountCents = 9500L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = 1763100000000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = "nubank_${item.id}"
        )

        store.forceWriteFailureForTests = true

        val vm = FinanceViewModel(app)
        assertFalse(confirmAndAwait(vm, item))
        assertEquals(1, db.expenseDao().getAllExpenses().first().size)
        assertNotNull(Shadows.shadowOf(notificationManager).getNotification(notifId))

        // Restaura gravação e tenta novamente confirmar + reconciliar
        store.forceWriteFailureForTests = false
        assertTrue(confirmAndAwait(vm, item))
        vm.reconcileNubankQueueWithRoom()

        val allExpenses = db.expenseDao().getAllExpenses().first()
        assertEquals("Não deve duplicar movimentação já existente no Room", 1, allExpenses.size)
        assertEquals(existingExpId, allExpenses.first().id)
        assertEquals(0, db.incomeDao().getAllIncomes().first().size)
        assertTrue(store.getPendingList().first { it.id == item.id }.isConfirmed)
        assertNull(Shadows.shadowOf(notificationManager).getNotification(notifId))
    }

    @Test
    fun test09_validQueueAfterRestart_preservesPendingItems() = runBlocking<Unit> {
        val p1 = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 34,90 aprovada no crédito em PADARIA AURORA",
            notificationKey = "lote045_t9_1"
        )
        val p2 = NubankNotificationParser.parse(
            title = "Compra no débito",
            text = "Compra no débito de R$ 62,00 em SACOLAO VERDE",
            notificationKey = "lote045_t9_2"
        )
        val item1 = (store.enqueueWithOutcome(p1) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val item2 = (store.enqueueWithOutcome(p2) as NubankPendingQueueStore.EnqueueOutcome.Added).item

        NubankNotificationListenerService.resetStoreCacheForTests()
        val reopened = NubankNotificationListenerService.getStore(context)
        val state = reopened.integrityState.value
        assertTrue(state is NubankPendingQueueStore.QueueIntegrityState.HealthyLoaded)
        assertEquals(2, (state as NubankPendingQueueStore.QueueIntegrityState.HealthyLoaded).itemCount)

        val vm = FinanceViewModel(app)
        vm.reconcileNubankQueueWithRoom()
        ShadowLooper.idleMainLooper()

        val restored = reopened.getPendingList()
        assertEquals(2, restored.size)
        assertTrue(restored.any { it.id == item1.id && !it.isConfirmed && it.parsedMovement.amountCents == 3490L })
        assertTrue(restored.any { it.id == item2.id && !it.isConfirmed && it.parsedMovement.amountCents == 6200L })
    }
}
