package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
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
import java.util.UUID

/**
 * Suíte obrigatória Lote 0.4.4 — Notificações próprias de compras pendentes e abertura direta da revisão.
 * Cobre publicação, deduplicação, navegação (1º plano, 2º plano, processo encerrado, já tratada),
 * permissões/canal idempotente e privacidade (tela bloqueada + logs).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Lote044PendingNotificationTest {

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

        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()

        db = AppDatabase.getDatabase(context)
        store = NubankNotificationListenerService.getStore(context)

        clearAllState()

        testCatId = db.categoryDao().insertCategory(
            Category(name = "Alimentação", icon = "🍔", color = "#FF5722", type = "expense")
        )
        ShadowLog.reset()
    }

    @After
    fun teardown() = runBlocking<Unit> {
        clearAllState()
        notificationManager.cancelAll()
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
        if (qFile.isDirectory) qFile.deleteRecursively()
        if (qFile.exists()) qFile.delete()
        val kFile = File(context.filesDir, "nubank_queue.key")
        if (kFile.exists()) kFile.delete()
    }

    private fun buildNubankSbn(
        title: String,
        text: String,
        bigText: String? = null,
        pkg: String = NubankNotificationParser.NUBANK_PACKAGE_NAME,
        id: Int = 101,
        keyTag: String = "sbn_$id",
        postTimeMillis: Long = 1763000000000L
    ): StatusBarNotification {
        val builder = Notification.Builder(context, "nubank_source")
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification_pending)
        if (bigText != null) {
            builder.style = Notification.BigTextStyle().bigText(bigText)
        }
        val notification = builder.build()
        return StatusBarNotification(
            pkg,
            pkg,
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

    private fun createListenerService(): NubankNotificationListenerService {
        return Robolectric.buildService(NubankNotificationListenerService::class.java)
            .create()
            .get()
            .also { it.onListenerConnected() }
    }

    private suspend fun confirmAndAwait(
        vm: FinanceViewModel,
        item: com.example.nubank.PendingBankNotification
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        vm.confirmNubankMovement(
            pendingItem = item,
            categoryId = testCatId
        ) { success -> deferred.complete(success) }
        val deadline = System.currentTimeMillis() + 5_000L
        while (!deferred.isCompleted && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            delay(20)
        }
        assertTrue(deferred.isCompleted)
        return deferred.await()
    }

    private fun waitForComposeIdleAndTag(tag: String, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()
            if (composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
                return
            }
            Thread.sleep(25)
        }
        composeRule.waitForIdle()
    }

    // =========================================================================
    // PUBLICAÇÃO (1..5)
    // =========================================================================

    @Test
    fun test01_newPendingPersisted_publishesOwnNotificationWithoutAutoWritingRoom() = runBlocking<Unit> {
        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 85,90 aprovada no débito em Restaurante Central",
            keyTag = "pub_01"
        )

        val outcome = service.processStatusBarNotification(sbn)
        assertTrue(outcome is NubankPendingQueueStore.EnqueueOutcome.Added)
        val item = (outcome as NubankPendingQueueStore.EnqueueOutcome.Added).item

        val shadowNm = Shadows.shadowOf(notificationManager)
        val posted = shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(item.id))
        assertNotNull("Notificação própria deve ser publicada após persistência na fila", posted)
        assertEquals(PendingPurchaseNotifier.CHANNEL_ID, posted!!.channelId)

        // Regra absoluta: nunca grava despesa automaticamente no Room
        assertEquals(0, db.expenseDao().getAllExpenses().first().size)
        assertEquals(0, db.incomeDao().getAllIncomes().first().size)
    }

    @Test
    fun test02_notificationDisplaysFormattedAmount() = runBlocking<Unit> {
        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 85,90 aprovada no débito em Restaurante Central",
            keyTag = "pub_02"
        )
        val outcome = service.processStatusBarNotification(sbn) as NubankPendingQueueStore.EnqueueOutcome.Added
        val notif = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(outcome.item.id))!!

        assertEquals("Nova compra aguardando revisão", notif.extras.getString(Notification.EXTRA_TITLE))
        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Valor deve aparecer formatado na notificação", text.contains("R$ 85,90"))
    }

    @Test
    fun test03_recognizedMerchantDisplayedCorrectly_withoutGenericNoise() = runBlocking<Unit> {
        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 85,90 aprovada no débito em Restaurante Central",
            keyTag = "pub_03"
        )
        val outcome = service.processStatusBarNotification(sbn) as NubankPendingQueueStore.EnqueueOutcome.Added
        val notif = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(outcome.item.id))!!

        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val bigText = notif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        assertTrue(text.contains("Restaurante Central"))
        assertTrue(text.contains("Débito"))
        assertTrue(bigText.contains("R$ 85,90"))
        assertTrue(bigText.contains("Débito · Restaurante Central"))
        assertFalse(text.contains("Compra aprovada"))
        assertFalse(text.contains("Nubank"))
    }

    @Test
    fun test04_unknownMerchant_isNotInvented() = runBlocking<Unit> {
        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 42,00 aprovada no cartão virtual",
            keyTag = "pub_04"
        )
        val outcome = service.processStatusBarNotification(sbn) as NubankPendingQueueStore.EnqueueOutcome.Added
        val notif = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(outcome.item.id))!!

        val title = notif.extras.getString(Notification.EXTRA_TITLE).orEmpty()
        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals("Nova movimentação aguardando revisão", title)
        assertTrue(text.contains("R$ 42,00"))
        assertFalse(text.lowercase().contains("cartão virtual"))
        assertFalse(text.lowercase().contains("compra aprovada"))
        assertFalse(text.lowercase().contains("nubank"))
    }

    @Test
    fun test05_unknownPaymentMethod_notShownAsCreditOrDebit() = runBlocking<Unit> {
        // Aviso genérico só entra na fila com o filtro por palavras desligado
        com.example.nubank.NubankKeywordFilter.save(context, com.example.nubank.NubankKeywordRules(enabled = false))
        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Movimentação bancária",
            text = "Operação de R$ 30,00 finalizada com sucesso",
            keyTag = "pub_05"
        )
        val outcome = service.processStatusBarNotification(sbn) as NubankPendingQueueStore.EnqueueOutcome.Added
        assertNull(outcome.item.parsedMovement.paymentMethodSuggested)

        val notif = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(outcome.item.id))!!
        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(text.contains("R$ 30,00"))
        assertFalse("Não deve assumir Crédito quando desconhecido", text.contains("Crédito"))
        assertFalse("Não deve assumir Débito quando desconhecido", text.contains("Débito"))
    }

    @Test
    fun test05b_persistenceFailure_neverPublishesNotification() = runBlocking<Unit> {
        // Simula falha de gravação em disco bloqueando o arquivo da fila com um diretório
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.exists()) qFile.delete()
        assertTrue(qFile.mkdirs())

        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 50,00 em Padaria Central",
            keyTag = "pub_fail"
        )
        val outcome = service.processStatusBarNotification(sbn)
        assertTrue(outcome is NubankPendingQueueStore.EnqueueOutcome.PersistenceFailed)

        val shadowNm = Shadows.shadowOf(notificationManager)
        assertEquals("Sem persistência, nenhuma notificação deve ser publicada", 0, shadowNm.allNotifications.size)
        assertEquals(0, db.expenseDao().getAllExpenses().first().size)
    }

    // =========================================================================
    // DEDUPLICAÇÃO E CONTROLE (6..11)
    // =========================================================================

    @Test
    fun test06_duplicateNubankNotification_doesNotCreateNewAlert() = runBlocking<Unit> {
        val service = createListenerService()
        val sbn = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 60,00 no Mercado Central",
            id = 201,
            keyTag = "dup_same"
        )

        val firstOutcome = service.processStatusBarNotification(sbn)
        val secondOutcome = service.processStatusBarNotification(sbn)

        assertTrue(firstOutcome is NubankPendingQueueStore.EnqueueOutcome.Added)
        assertTrue(secondOutcome is NubankPendingQueueStore.EnqueueOutcome.DuplicateIgnored)
        assertEquals(1, store.getPendingList().size)
        assertEquals(1, Shadows.shadowOf(notificationManager).allNotifications.size)
    }

    @Test
    fun test07_updatingSamePendingItem_reusesSameNotificationIdWithOnlyAlertOnce() = runBlocking<Unit> {
        val service = createListenerService()
        val sbnInitial = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 75,00",
            id = 202,
            keyTag = "upd_same"
        )
        val sbnExpanded = buildNubankSbn(
            title = "Compra aprovada",
            text = "Compra de R$ 75,00",
            bigText = "Compra de R$ 75,00 aprovada em Farmácia Popular",
            id = 202,
            keyTag = "upd_same"
        )

        val first = service.processStatusBarNotification(sbnInitial) as NubankPendingQueueStore.EnqueueOutcome.Added
        val second = service.processStatusBarNotification(sbnExpanded) as NubankPendingQueueStore.EnqueueOutcome.Updated

        assertEquals("Atualização do mesmo item deve preservar o UUID", first.item.id, second.item.id)
        assertEquals(1, store.getPendingList().size)

        val shadowNm = Shadows.shadowOf(notificationManager)
        assertEquals(1, shadowNm.allNotifications.size)
        val notif = shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(first.item.id))!!
        assertTrue(notif.extras.getCharSequence(Notification.EXTRA_TEXT)!!.toString().contains("Farmácia Popular"))
        assertTrue(
            "Atualização não deve disparar novo alerta sonoro/vibratório",
            (notif.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0
        )
    }

    @Test
    fun test08_differentPendingItems_produceDistinctNotificationIdsAndGroupSummary() = runBlocking<Unit> {
        val service = createListenerService()
        val outA = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 20,00 em Café Alfa", id = 301, keyTag = "k_a")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added
        val outB = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 35,00 em Livraria Beta", id = 302, keyTag = "k_b")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        val idA = PendingPurchaseNotifier.notificationIdFor(outA.item.id)
        val idB = PendingPurchaseNotifier.notificationIdFor(outB.item.id)
        assertNotEquals(idA, idB)

        val shadowNm = Shadows.shadowOf(notificationManager)
        assertNotNull(shadowNm.getNotification(idA))
        assertNotNull(shadowNm.getNotification(idB))
        assertNotNull(
            "Com 2+ pendências deve existir resumo agrupado",
            shadowNm.getNotification(PendingPurchaseNotifier.GROUP_SUMMARY_ID)
        )
    }

    @Test
    fun test09_eachNotificationOpensItsExactPendingIdWithImmutablePendingIntent() = runBlocking<Unit> {
        val service = createListenerService()
        val outA = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 20,00 em Café Alfa", id = 303, keyTag = "k_p1")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added
        val outB = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 35,00 em Livraria Beta", id = 304, keyTag = "k_p2")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        val shadowNm = Shadows.shadowOf(notificationManager)
        val notifA = shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(outA.item.id))!!
        val notifB = shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(outB.item.id))!!

        val piA = Shadows.shadowOf(notifA.contentIntent)
        val piB = Shadows.shadowOf(notifB.contentIntent)

        assertTrue("PendingIntent deve ser imutável", piA.isImmutable)
        assertTrue("PendingIntent deve ser imutável", piB.isImmutable)
        assertNotEquals(piA.requestCode, piB.requestCode)
        assertEquals(outA.item.id, piA.savedIntent.getStringExtra(PendingPurchaseNotifier.EXTRA_PENDING_ID))
        assertEquals(outB.item.id, piB.savedIntent.getStringExtra(PendingPurchaseNotifier.EXTRA_PENDING_ID))
    }

    @Test
    fun test10_confirmationRemovesCorrespondingNotificationOnly() = runBlocking<Unit> {
        val service = createListenerService()
        val outA = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 20,00 em Café Alfa", id = 305, keyTag = "k_c1")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added
        val outB = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 35,00 em Livraria Beta", id = 306, keyTag = "k_c2")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        val vm = FinanceViewModel(app)
        assertTrue(confirmAndAwait(vm, outA.item))

        val shadowNm = Shadows.shadowOf(notificationManager)
        assertNull(
            "Notificação do item confirmado deve ser removida",
            shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(outA.item.id))
        )
        assertNotNull(
            "Notificação de outro item pendente deve permanecer visível",
            shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(outB.item.id))
        )
        assertNull(
            "Com apenas 1 pendência restante, resumo agrupado é removido",
            shadowNm.getNotification(PendingPurchaseNotifier.GROUP_SUMMARY_ID)
        )
    }

    @Test
    fun test11_discardRemovesCorrespondingNotification() = runBlocking<Unit> {
        val service = createListenerService()
        val out = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 99,00 em Loja Teste", id = 307, keyTag = "k_d1")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        val vm = FinanceViewModel(app)
        vm.discardNubankMovement(out.item)
        val deadline = System.currentTimeMillis() + 3_000L
        while (store.getPendingList().any { it.id == out.item.id && !it.isDiscarded } && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            delay(20)
        }

        val shadowNm = Shadows.shadowOf(notificationManager)
        assertNull(shadowNm.getNotification(PendingPurchaseNotifier.notificationIdFor(out.item.id)))
    }

    // =========================================================================
    // NAVEGAÇÃO E ABERTURA DIRETA (12..17)
    // =========================================================================

    @Test
    fun test12_tapNotification_foreground_opensSpecificPendingItemDirectly() = runBlocking<Unit> {
        val parsedA = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 20,00 em LOJA ALFA", notificationKey = "nav_a")
        val parsedB = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 85,90 em RESTAURANTE CENTRAL", notificationKey = "nav_b")
        val itemA = (store.enqueueWithOutcome(parsedA) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val itemB = (store.enqueueWithOutcome(parsedB) as NubankPendingQueueStore.EnqueueOutcome.Added).item

        PendingPurchaseNotifier.notifyPendingMovement(context, itemB, activePendingCount = 2)
        val notifB = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(itemB.id))!!
        val savedIntent = Shadows.shadowOf(notifB.contentIntent).savedIntent

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            waitForComposeIdleAndTag("home_lazy_column")
            controller.get().dispatchNewIntentForTest(savedIntent)
            waitForComposeIdleAndTag("nubank_pending_review_dialog")
            waitForComposeIdleAndTag("nubank_card_${itemB.id}")

            assertTrue(
                "Diálogo de revisão deve abrir no 1º plano",
                composeRule.onAllNodesWithTag("nubank_pending_review_dialog").fetchSemanticsNodes().isNotEmpty()
            )
            composeRule.onNodeWithTag("nubank_card_${itemB.id}").assertIsDisplayed()
            composeRule.onNodeWithTag("nubank_invoice_input_${itemB.id}")
                .assertTextContains("RESTAURANTE CENTRAL")
            // Focado diretamente no item B, sem exibir o card A antes de "Ver todas"
            assertTrue(composeRule.onAllNodesWithTag("nubank_card_${itemA.id}").fetchSemanticsNodes().isEmpty())
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun test13_tapNotification_background_routesViaOnNewIntentToTargetItem() = runBlocking<Unit> {
        val parsedA = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 20,00 em LOJA ALFA", notificationKey = "bg_a")
        val parsedB = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 44,00 em PADARIA SUL", notificationKey = "bg_b")
        store.enqueueWithOutcome(parsedA)
        val itemB = (store.enqueueWithOutcome(parsedB) as NubankPendingQueueStore.EnqueueOutcome.Added).item

        val intentB = PendingPurchaseNotifier.buildReviewIntent(context, itemB.id)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            waitForComposeIdleAndTag("home_lazy_column")
            controller.pause().stop()
            controller.restart().start()
            controller.get().dispatchNewIntentForTest(intentB)
            controller.resume().visible()
            controller.get().window.decorView.visibility = android.view.View.VISIBLE
            waitForComposeIdleAndTag("nubank_pending_review_dialog")
            waitForComposeIdleAndTag("nubank_card_${itemB.id}")

            composeRule.onNodeWithTag("nubank_card_${itemB.id}").assertIsDisplayed()
            composeRule.onNodeWithTag("nubank_invoice_input_${itemB.id}")
                .assertTextContains("PADARIA SUL")
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun test14_tapNotification_coldStart_loadsEncryptedQueueAndOpensTargetItem() = runBlocking<Unit> {
        val parsedA = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 15,00 em BANCA JORNAL", notificationKey = "cold_a")
        val parsedB = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 199,90 em FARMACIA CENTRAL", notificationKey = "cold_b")
        val itemA = (store.enqueueWithOutcome(parsedA) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val itemB = (store.enqueueWithOutcome(parsedB) as NubankPendingQueueStore.EnqueueOutcome.Added).item

        PendingPurchaseNotifier.notifyPendingMovement(context, itemB, activePendingCount = 2)
        val notifB = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(itemB.id))!!
        val launchIntent = Shadows.shadowOf(notifB.contentIntent).savedIntent

        ActivityScenario.launch<MainActivity>(launchIntent).use {
            waitForComposeIdleAndTag("nubank_card_${itemB.id}")

            composeRule.onNodeWithTag("nubank_card_${itemB.id}").assertIsDisplayed()
            composeRule.onNodeWithTag("nubank_invoice_input_${itemB.id}")
                .assertTextContains("FARMACIA CENTRAL")
            assertTrue(composeRule.onAllNodesWithTag("nubank_card_${itemA.id}").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun test15_tapNotification_afterAlreadyConfirmed_handlesGracefullyWithoutDuplicate() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 55,00 em MERCADO BOM", notificationKey = "conf_tap")
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val launchIntent = PendingPurchaseNotifier.buildReviewIntent(context, item.id)

        val vm = FinanceViewModel(app)
        assertTrue(confirmAndAwait(vm, item))
        val countBefore = db.expenseDao().getAllExpenses().first().size
        assertEquals(1, countBefore)

        ActivityScenario.launch<MainActivity>(launchIntent).use {
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()

            // Não abre o card já confirmado nem duplica lançamento no Room
            assertTrue(composeRule.onAllNodesWithTag("nubank_card_${item.id}").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("home_lazy_column").fetchSemanticsNodes().isNotEmpty())
        }
        assertEquals(1, db.expenseDao().getAllExpenses().first().size)
    }

    @Test
    fun test16_tapNotification_afterAlreadyDiscarded_handlesGracefullyWithoutRecreating() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 40,00 em LOJA X", notificationKey = "disc_tap")
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val launchIntent = PendingPurchaseNotifier.buildReviewIntent(context, item.id)
        store.discard(item.id)

        ActivityScenario.launch<MainActivity>(launchIntent).use {
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()

            assertTrue(composeRule.onAllNodesWithTag("nubank_card_${item.id}").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("home_lazy_column").fetchSemanticsNodes().isNotEmpty())
        }
        assertTrue(store.getPendingList().first { it.id == item.id }.isDiscarded)
        assertEquals(0, db.expenseDao().getAllExpenses().first().size)
    }

    @Test
    fun test17_queueRestoreOnRestart_doesNotRepublishOldNotifications() = runBlocking<Unit> {
        val parsed = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 30,00 em PADARIA", notificationKey = "rest_01")
        store.enqueueWithOutcome(parsed)
        notificationManager.cancelAll()

        // Simula reinício do app recarregando fila e ViewModel
        val reopenedStore = NubankPendingQueueStore(context)
        assertEquals(1, reopenedStore.getPendingList().size)
        FinanceViewModel(app)
        ShadowLooper.idleMainLooper()

        assertEquals(
            "Restauração da fila após reinício não deve republicar avisos antigos",
            0,
            Shadows.shadowOf(notificationManager).allNotifications.size
        )
    }

    @Test
    fun test17b_forgedExternalIntent_isRejected() {
        val forged = Intent(context, MainActivity::class.java).apply {
            action = PendingPurchaseNotifier.ACTION_REVIEW_PENDING_NUBANK
            putExtra(PendingPurchaseNotifier.EXTRA_PENDING_ID, UUID.randomUUID().toString())
            putExtra(PendingPurchaseNotifier.EXTRA_INTERNAL_TOKEN, "token-forjado-externo")
        }
        assertNull(
            "Intent externo sem token interno válido deve ser rejeitado",
            PendingPurchaseNotifier.extractValidatedDeepLink(context, forged)
        )

        val invalidUuid = PendingPurchaseNotifier.buildReviewIntent(context, "../hack").apply {
            putExtra(PendingPurchaseNotifier.EXTRA_PENDING_ID, "../hack")
        }
        assertNull(
            "Identificador malformado não UUID deve ser rejeitado",
            PendingPurchaseNotifier.extractValidatedDeepLink(context, invalidUuid)
        )
    }

    // =========================================================================
    // PERMISSÕES E CANAL (18..21)
    // =========================================================================

    @Test
    fun test18_permissionGranted_publishesNotification() = runBlocking<Unit> {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val service = createListenerService()
        val outcome = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 19,90 em PADARIA", keyTag = "perm_ok")
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        assertNotNull(
            Shadows.shadowOf(notificationManager).getNotification(PendingPurchaseNotifier.notificationIdFor(outcome.item.id))
        )
    }

    @Test
    fun test19_permissionDenied_queueContinuesCapturingWithoutThrowing() = runBlocking<Unit> {
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val service = createListenerService()
        val outcome = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 120,00 em MERCADO SOL", keyTag = "perm_denied")
        )

        assertTrue(outcome is NubankPendingQueueStore.EnqueueOutcome.Added)
        assertEquals(1, store.getPendingList().size)
        assertEquals("MERCADO SOL", store.getPendingList().first().parsedMovement.invoiceNameSuggested)
        assertEquals(0, Shadows.shadowOf(notificationManager).allNotifications.size)
        assertTrue(NubankNotificationListenerService.isIntegrationEnabled(context))
    }

    @Test
    fun test20_userDisablesOwnAlerts_captureContinuesNormally() = runBlocking<Unit> {
        PendingPurchaseNotifier.setOwnAlertsEnabled(context, false)
        val service = createListenerService()
        val outcome = service.processStatusBarNotification(
            buildNubankSbn("Compra aprovada", "Compra de R$ 48,00 em FARMACIA VIDA", keyTag = "alerts_off")
        )

        assertTrue(outcome is NubankPendingQueueStore.EnqueueOutcome.Added)
        assertEquals(1, store.getPendingList().size)
        assertEquals(0, Shadows.shadowOf(notificationManager).allNotifications.size)
        assertTrue(NubankNotificationListenerService.isIntegrationEnabled(context))
    }

    @Test
    fun test21_notificationChannelCreatedIdempotently() {
        PendingPurchaseNotifier.ensureChannelExists(context)
        PendingPurchaseNotifier.ensureChannelExists(context)

        val shadowNm = Shadows.shadowOf(notificationManager)
        val channels = shadowNm.notificationChannels
            .map { it as android.app.NotificationChannel }
            .filter { it.id == PendingPurchaseNotifier.CHANNEL_ID }

        assertEquals("Canal deve ser criado de forma idempotente", 1, channels.size)
        assertEquals("Compras aguardando revisão", channels.first().name.toString())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channels.first().importance)
        assertEquals(Notification.VISIBILITY_PRIVATE, channels.first().lockscreenVisibility)
    }

    // =========================================================================
    // PRIVACIDADE (22..23)
    // =========================================================================

    @Test
    fun test22_publicNotificationVersion_doesNotRevealAmountOrMerchant() = runBlocking<Unit> {
        val service = createListenerService()
        val outcome = service.processStatusBarNotification(
            buildNubankSbn(
                title = "Compra aprovada",
                text = "Compra de R$ 85,90 aprovada no débito em Restaurante Central",
                keyTag = "priv_01"
            )
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        val notif = Shadows.shadowOf(notificationManager)
            .getNotification(PendingPurchaseNotifier.notificationIdFor(outcome.item.id))!!

        assertEquals(Notification.VISIBILITY_PRIVATE, notif.visibility)
        val publicNotif = notif.publicVersion
        assertNotNull("Deve fornecer publicVersion genérica para tela bloqueada", publicNotif)

        val pubTitle = publicNotif!!.extras.getString(Notification.EXTRA_TITLE).orEmpty()
        val pubText = publicNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals("Cadê Minha Grana?", pubTitle)
        assertFalse(pubText.contains("85,90"))
        assertFalse(pubText.contains("Restaurante Central"))
        assertFalse(pubText.contains("Débito"))
        assertFalse(pubText.contains("Crédito"))
    }

    @Test
    fun test23_logsDoNotExposeRawFinancialContent() = runBlocking<Unit> {
        ShadowLog.reset()
        val service = createListenerService()
        val outcome = service.processStatusBarNotification(
            buildNubankSbn(
                title = "Compra aprovada",
                text = "Compra de R$ 85,90 aprovada no débito em Restaurante Central",
                keyTag = "priv_logs"
            )
        ) as NubankPendingQueueStore.EnqueueOutcome.Added

        val vm = FinanceViewModel(app)
        assertTrue(confirmAndAwait(vm, outcome.item))

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertFalse("Logs não podem expor valor financeiro", logs.contains("85,90"))
        assertFalse("Logs não podem expor centavos", logs.contains("8590"))
        assertFalse("Logs não podem expor estabelecimento", logs.contains("Restaurante Central"))
        assertFalse("Logs não podem expor conteúdo bruto da notificação", logs.contains("Compra aprovada"))
    }

    // =========================================================================
    // INICIALIZAÇÃO & RECONCILIAÇÃO NUBANK x ROOM (24..27)
    // =========================================================================

    @Test
    fun test24_reconcileNubankQueue_emptyQueue_succeedsWithoutErrorsOrWrites() = runBlocking<Unit> {
        ShadowLog.reset()
        NubankNotificationListenerService.resetStoreCacheForTests()

        val vm = FinanceViewModel(app)
        vm.reconcileNubankQueueWithRoom()
        ShadowLooper.idleMainLooper()
        store = NubankNotificationListenerService.getStore(context)

        assertEquals(0, store.getPendingList().size)
        assertEquals(0, db.expenseDao().getAllExpenses().first().size)
        assertEquals(0, db.incomeDao().getAllIncomes().first().size)

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertFalse("Não deve ocorrer NPE nem erro na reconciliação", logs.contains("Erro na reconciliação Nubank x Room"))
    }

    @Test
    fun test25_reconcileNubankQueue_persistedQueue_preservesUnconfirmedItems() = runBlocking<Unit> {
        ShadowLog.reset()
        val parsed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 64,50 aprovada no crédito em LIVRARIA CULTURA",
            notificationKey = "reconcile_persisted_1"
        )
        val item = (store.enqueueWithOutcome(parsed) as NubankPendingQueueStore.EnqueueOutcome.Added).item

        // Simula reinício do app recarregando o store criptografado do disco durante init() do FinanceViewModel
        NubankNotificationListenerService.resetStoreCacheForTests()
        val vm = FinanceViewModel(app)
        vm.reconcileNubankQueueWithRoom()
        ShadowLooper.idleMainLooper()
        store = NubankNotificationListenerService.getStore(context)

        val restored = store.getPendingList()
        assertEquals(1, restored.size)
        assertEquals(item.id, restored.first().id)
        assertFalse("Item persistido não presente no Room deve continuar pendente", restored.first().isConfirmed)
        assertEquals(0, db.expenseDao().getAllExpenses().first().size)

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertFalse(logs.contains("Erro na reconciliação Nubank x Room"))
    }

    @Test
    fun test26_reconcileNubankQueue_alreadyConfirmedAndOrphanedRoom_reconcilesIdempotently() = runBlocking<Unit> {
        ShadowLog.reset()
        val repo = FinanceRepository(db)

        // 1) Item já marcado como confirmado tanto no Room quanto na fila
        val parsedConfirmed = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 30,00 em PADARIA A",
            notificationKey = "rec_conf_1"
        )
        val itemConfirmed = (store.enqueueWithOutcome(parsedConfirmed) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        val expConfirmedId = repo.insertExpenseDirectCents(
            description = "PADARIA A",
            invoiceName = "PADARIA A",
            amountCents = 3000L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = 1763000000000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = "nubank_${itemConfirmed.id}"
        )
        store.markConfirmed(itemConfirmed.id, expConfirmedId, null)

        // 2) Item salvo no Room após interrupção antes de atualizar a fila criptografada
        val parsedOrphan = NubankNotificationParser.parse(
            title = "Compra aprovada",
            text = "Compra de R$ 72,00 em MERCADO B",
            notificationKey = "rec_orphan_2"
        )
        val itemOrphan = (store.enqueueWithOutcome(parsedOrphan) as NubankPendingQueueStore.EnqueueOutcome.Added).item
        PendingPurchaseNotifier.notifyPendingMovement(context, itemOrphan, activePendingCount = 1)
        val expOrphanId = repo.insertExpenseDirectCents(
            description = "MERCADO B",
            invoiceName = "MERCADO B",
            amountCents = 7200L,
            categoryId = testCatId,
            paymentMethod = "credit_card",
            date = 1763000000000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = "nubank_${itemOrphan.id}"
        )

        NubankNotificationListenerService.resetStoreCacheForTests()
        val vm = FinanceViewModel(app)
        vm.reconcileNubankQueueWithRoom()
        ShadowLooper.idleMainLooper()
        store = NubankNotificationListenerService.getStore(context)

        val listAfter = store.getPendingList()
        assertTrue(listAfter.first { it.id == itemConfirmed.id }.isConfirmed)
        val reconciledOrphan = listAfter.first { it.id == itemOrphan.id }
        assertTrue("Item já inserido no Room deve ser marcado como confirmado na reconciliação", reconciledOrphan.isConfirmed)
        assertEquals(expOrphanId, reconciledOrphan.confirmedExpenseId)
        assertNull(
            "Notificação própria do item reconciliado deve ser cancelada",
            Shadows.shadowOf(notificationManager).getNotification(PendingPurchaseNotifier.notificationIdFor(itemOrphan.id))
        )
        assertEquals(2, db.expenseDao().getAllExpenses().first().size)

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertFalse(logs.contains("Erro na reconciliação Nubank x Room"))
    }

    @Test
    fun test27_reconcileNubankQueue_readFailure_recoversGracefullyPreservingRoomData() = runBlocking<Unit> {
        ShadowLog.reset()
        val repo = FinanceRepository(db)
        val existingExpId = repo.insertExpenseDirectCents(
            description = "Despesa Existente",
            invoiceName = null,
            amountCents = 15000L,
            categoryId = testCatId,
            paymentMethod = "pix_debit",
            date = 1763000000000L,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null,
            originId = "manual_keep_1"
        )

        // Simula falha de leitura (arquivo criptografado corrompido / ilegível) na reinicialização
        val qFile = File(context.filesDir, "nubank_pending_queue_v1.enc")
        if (qFile.isDirectory) qFile.deleteRecursively()
        qFile.writeBytes("corrupted-ciphertext-unable-to-decrypt".toByteArray())

        NubankNotificationListenerService.resetStoreCacheForTests()
        val vm = FinanceViewModel(app)
        vm.reconcileNubankQueueWithRoom()
        ShadowLooper.idleMainLooper()
        store = NubankNotificationListenerService.getStore(context)

        assertEquals(0, store.getPendingList().size)
        val allExpenses = db.expenseDao().getAllExpenses().first()
        assertEquals(1, allExpenses.size)
        assertEquals(existingExpId, allExpenses.first().id)

        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        assertFalse("Falha de leitura na fila não deve quebrar reconciliação nem gerar NPE", logs.contains("Erro na reconciliação Nubank x Room"))
    }
}
