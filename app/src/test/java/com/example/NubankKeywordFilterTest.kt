package com.example

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.nubank.*
import com.example.ui.settings.NubankFilterSheet
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NubankKeywordFilterTest {
    @get:Rule val ui = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun captures(rules: NubankKeywordRules, text: String) = NubankKeywordFilter.decide(rules, text).captures

    @Before
    fun setUp() {
        context.getSharedPreferences(NubankNotificationListenerService.PREFS_NAME, 0).edit().clear().commit()
        context.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        NubankNotificationListenerService.resetStoreCacheForTests()
        NubankNotificationListenerService.setIntegrationEnabled(context, true)
    }

    @Test
    fun defaultRules_onlyAcceptPurchases() {
        val rules = NubankKeywordRules()
        assertTrue(captures(rules, "COMPRA aprovada de R$ 20,00"))
        assertTrue(captures(rules, "Suas compras de R$ 20,00"))
        assertFalse(captures(rules, "Sua fatura de R$ 900,00 fechou"))
        assertFalse(captures(rules, "Aproveite para comprar com R$ 50,00 de desconto"))
        assertFalse(captures(rules, "Você recebeu um Pix de R$ 10,00"))
    }

    @Test
    fun matching_ignoresAccentsAndCase_andIgnoreListWins() {
        val rules = NubankKeywordRules(captureWords = listOf("transferencia enviada", "compra"), ignoreWords = listOf("Promoção"))
        assertTrue(captures(rules, "Transferência  enviada: R$ 30,00"))
        assertFalse(captures(rules, "PROMOCAO na sua compra de R$ 30,00"))
        assertTrue(captures(rules.copy(captureWords = emptyList()), "Fatura de R$ 30,00"))
        assertTrue(captures(rules.copy(enabled = false), "PROMOCAO"))
    }

    @Test
    fun merchantName_dropsCardSuffix() {
        for (tail in listOf("para o cartão com final 1234", "para o cartao com final 1234", "com seu cartão final 1234")) {
            val parsed = NubankNotificationParser.parse("Compra aprovada", "Compra de R$ 85,90 APROVADA em PADARIA CENTRAL $tail")
            assertEquals("PADARIA CENTRAL", parsed.description)
        }
    }

    @Test
    fun addWord_trimsAndAvoidsRepetition() {
        assertEquals(listOf("compra", "pix enviado"), NubankKeywordFilter.addWord(listOf("compra"), "  Pix   Enviado "))
        assertEquals(listOf("débito"), NubankKeywordFilter.addWord(listOf("débito"), "DEBITO"))
        assertEquals(emptyList<String>(), NubankKeywordFilter.addWord(emptyList(), " a "))
    }

    @Test
    fun rules_persist_includingEmptyList() {
        assertEquals(NubankKeywordRules(), NubankKeywordFilter.load(context))
        val rules = NubankKeywordRules(false, emptyList(), listOf("oferta"))
        NubankKeywordFilter.save(context, rules)
        assertEquals(rules, NubankKeywordFilter.load(context))
    }

    @Test
    fun service_followsTheSavedWords() = runBlocking<Unit> {
        val service = Robolectric.buildService(NubankNotificationListenerService::class.java).create().get()
        val store = NubankNotificationListenerService.getStore(context)

        assertNull(service.processStatusBarNotification(sbn("Fatura fechada", "Sua fatura de R$ 900,00 fechou", 1)))
        assertNull(service.processStatusBarNotification(sbn("Pix enviado", "Você enviou um Pix de R$ 12,00 para Ana", 2)))
        assertTrue(store.getPendingList().isEmpty())

        assertTrue(
            service.processStatusBarNotification(sbn("Compra aprovada", "Compra de R$ 20,00 em CAFE", 3))
                is NubankPendingQueueStore.EnqueueOutcome.Added
        )
        NubankKeywordFilter.save(context, NubankKeywordRules(captureWords = listOf("pix enviado")))
        assertTrue(
            service.processStatusBarNotification(sbn("Pix enviado", "Você enviou um Pix de R$ 12,00 para Ana", 4))
                is NubankPendingQueueStore.EnqueueOutcome.Added
        )
        assertEquals(2, store.getPendingList().size)
    }

    @Test
    fun sheet_addsRemovesAndTestsWords() {
        var rules by mutableStateOf(NubankKeywordRules())
        ui.setContent { MyApplicationTheme { NubankFilterSheet(rules, { rules = it }, {}) } }

        ui.onNodeWithTag("nubank_capture_input").performScrollTo().performTextInput("Boleto pago")
        ui.onNodeWithTag("nubank_capture_add_btn").performScrollTo().performClick()
        ui.onNodeWithTag("nubank_capture_word_compra").performScrollTo().performClick()
        ui.onNodeWithTag("nubank_ignore_suggestion_oferta").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(listOf("boleto pago"), rules.captureWords)
            assertEquals(listOf("oferta"), rules.ignoreWords)
        }
        ui.onNodeWithTag("nubank_filter_test_input").performScrollTo().performTextInput("Compra de R$ 5,00")
        ui.onNodeWithTag("nubank_filter_test_result").performScrollTo().assertTextContains("ignorado", substring = true)
    }

    @Suppress("DEPRECATION")
    private fun sbn(title: String, text: String, id: Int): StatusBarNotification {
        val n = Notification.Builder(context, "c").setContentTitle(title).setContentText(text).build()
        val pkg = NubankNotificationParser.NUBANK_PACKAGE_NAME
        return StatusBarNotification(pkg, pkg, id, "t$id", 10123, 0, 0, n, Process.myUserHandle(), System.currentTimeMillis())
    }
}
