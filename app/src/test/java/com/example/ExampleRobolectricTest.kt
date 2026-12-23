package com.example

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.DatabaseBackupManager
import com.example.database.Expense
import com.example.database.GoogleDriveBackupManager
import com.example.database.GoogleDriveBackupState
import com.example.database.Income
import com.example.utils.CrashDiagnostics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Cadê Minha Grana?", appName)
  }

  @Test
  fun `launch main activity successfully without crash`() {
    composeTestRule.waitForIdle()
    assertNotNull(composeTestRule.activity)
  }

  @Test
  fun `json backup payload and restore round trip preserves room entities`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val sourceDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    val targetDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
      .allowMainThreadQueries()
      .build()

    try {
      val catId = sourceDb.categoryDao().insertCategory(
        Category(name = "Mercado", icon = "ShoppingCart", color = "#FF4CAF50", type = "expense")
      )
      val cardId = sourceDb.creditCardDao().insertCreditCard(
        CreditCard(name = "Nubank", color = "#FF8A05BE")
      )
      sourceDb.expenseDao().insertExpense(
        Expense(
          description = "Compras da semana",
          amount = 245.90,
          categoryId = catId,
          paymentMethod = "credit_card",
          date = 1730500000000L,
          month = "2026-11",
          creditCardId = cardId,
          creditCardName = "Nubank"
        )
      )
      sourceDb.incomeDao().insertIncome(
        Income(
          description = "Salário Mensal",
          amount = 5200.00,
          date = 1730500000000L,
          month = "2026-11",
          category = "salary",
          frequency = "monthly"
        )
      )

      val exporter = DatabaseBackupManager(context, sourceDb)
      val (jsonPayload, counts) = exporter.buildJsonBackupPayload()
      assertEquals(1, counts.first)
      assertEquals(1, counts.second)
      assertEquals(1, counts.third)
      assertTrue(jsonPayload.contains("Compras da semana"))
      assertTrue(jsonPayload.contains("Salário Mensal"))

      val importer = DatabaseBackupManager(context, targetDb)
      val restoreResult = importer.importFromJsonText(jsonPayload, replaceExisting = true)
      assertTrue(restoreResult.success)
      assertEquals(1, restoreResult.expensesCount)
      assertEquals(1, restoreResult.incomesCount)

      val restoredExpenses = targetDb.expenseDao().getAllExpenses().first()
      val restoredIncomes = targetDb.incomeDao().getAllIncomes().first()
      assertEquals(1, restoredExpenses.size)
      assertEquals("Compras da semana", restoredExpenses.first().description)
      assertEquals(245.90, restoredExpenses.first().amount, 0.001)
      assertEquals(1, restoredIncomes.size)
      assertEquals("Salário Mensal", restoredIncomes.first().description)
    } finally {
      sourceDb.close()
      targetDb.close()
    }
  }

  @Test
  fun `google drive backup state persists and disconnects cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    GoogleDriveBackupState.disconnect(context)
    assertFalse(GoogleDriveBackupState.isConnected.value)

    GoogleDriveBackupState.markConnected(context, "teste@exemplo.com", enableAutoByDefault = true)
    GoogleDriveBackupState.setBackupFrequency(context, GoogleDriveBackupState.FREQ_WEEKLY)
    GoogleDriveBackupState.recordBackupSuccess(context, "Último backup automático: 02/11/2026 às 10:30")

    GoogleDriveBackupState.syncFromPrefs(context)
    assertTrue(GoogleDriveBackupState.isConnected.value)
    assertEquals("teste@exemplo.com", GoogleDriveBackupState.connectedEmail.value)
    assertTrue(GoogleDriveBackupState.isAutoBackupEnabled.value)
    assertEquals(GoogleDriveBackupState.FREQ_WEEKLY, GoogleDriveBackupState.backupFrequency.value)
    assertEquals("Último backup automático: 02/11/2026 às 10:30", GoogleDriveBackupState.lastBackupInfo.value)

    GoogleDriveBackupState.disconnect(context)
    assertFalse(GoogleDriveBackupState.isConnected.value)
    assertFalse(GoogleDriveBackupState.isAutoBackupEnabled.value)
    assertNull(GoogleDriveBackupState.connectedEmail.value)
  }

  @Test
  fun `drive multipart body formats valid media type and payload`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val manager = GoogleDriveBackupManager(context, db)
      val body = manager.buildMultipartRelatedBody(
        folderId = "folder_123",
        jsonPayload = """{"schema_version":1,"expenses":[]}"""
      )

      val mediaType = body.contentType()
      assertNotNull(mediaType)
      assertEquals("multipart", mediaType!!.type)
      assertEquals("related", mediaType.subtype)
      val boundaryParam = mediaType.parameter("boundary")
      assertNotNull(boundaryParam)
      assertFalse(boundaryParam!!.contains("="))

      val buffer = Buffer()
      body.writeTo(buffer)
      val serialized = buffer.readUtf8()
      assertTrue(serialized.startsWith("--$boundaryParam\r\n"))
      assertTrue(serialized.contains(GoogleDriveBackupManager.AUTO_BACKUP_FILE_NAME))
      assertTrue(serialized.contains("folder_123"))
      assertTrue(serialized.contains("""{"schema_version":1,"expenses":[]}"""))
      assertTrue(serialized.endsWith("--$boundaryParam--\r\n"))
    } finally {
      db.close()
    }
  }

  @Test
  fun `crash diagnostics preserves history after acknowledge and copies to clipboard`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      CrashDiagnostics.clearAllDiagnostics(context)
      assertNull(CrashDiagnostics.getPendingCrash(context))
      assertNull(CrashDiagnostics.getSavedDiagnosticHistory(context))

      val sampleError = IllegalArgumentException("Key \"1\" was already used")
      val report = CrashDiagnostics.buildDiagnosticReport(
        context = context,
        title = "ERRO FATAL DE TESTE",
        source = "MainThread",
        throwable = sampleError
      )
      context.getSharedPreferences("expenses_prefs", Context.MODE_PRIVATE)
        .edit()
        .putString(CrashDiagnostics.KEY_PENDING_CRASH, report)
        .commit()

      assertNotNull(CrashDiagnostics.getPendingCrash(context))

      // Dismissing startup crash screen must clear pending flag while keeping history available in Ajustes
      CrashDiagnostics.acknowledgePendingCrash(context)
      assertNull(CrashDiagnostics.getPendingCrash(context))
      val historyAfterAck = CrashDiagnostics.getSavedDiagnosticHistory(context)
      assertNotNull(historyAfterAck)
      assertTrue(historyAfterAck!!.contains("IllegalArgumentException"))

      // Non-fatal warnings also append cleanly and copy to clipboard without throwing
      CrashDiagnostics.recordNonFatal(context, "UnitTestSource", IllegalStateException("Aviso controlado"))
      val combinedHistory = CrashDiagnostics.getSavedDiagnosticHistory(context)
      assertNotNull(combinedHistory)
      assertTrue(combinedHistory!!.contains("Aviso controlado"))

      val copied = CrashDiagnostics.copyToClipboard(context, "Diagnóstico Teste", combinedHistory)
      assertTrue(copied)
      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      assertEquals(combinedHistory, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    } finally {
      CrashDiagnostics.clearAllDiagnostics(context)
    }
  }

  @Test
  fun `ajustes screen renders colliding recurring expense and income ids and opens diagnostics`() {
    val activity = composeTestRule.activity
    val db = AppDatabase.getDatabase(activity)
    try {
      runBlocking {
        val catId = db.categoryDao().insertCategory(
          Category(name = "Moradia Teste", icon = "Home", color = "#FF2196F3", type = "expense")
        )
        // Colliding primary keys (id = 1L in both tables) previously crashed ConfigurationsScreen LazyColumn
        db.expenseDao().insertExpense(
          Expense(
            id = 1L,
            description = "Aluguel Recorrente Teste",
            amount = 1800.0,
            categoryId = catId,
            paymentMethod = "pix_debit",
            date = 1730500000000L,
            month = "2026-11",
            isRecurring = true,
            originalRecurringExpenseId = null
          )
        )
        db.incomeDao().insertIncome(
          Income(
            id = 1L,
            description = "Salário Recorrente Teste",
            amount = 5200.0,
            date = 1730500000000L,
            month = "2026-11",
            category = "salary",
            frequency = "monthly",
            isRecurring = true,
            originalRecurringIncomeId = null
          )
        )
      }

      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("nav_tab_ajustes").performClick()
      composeTestRule.waitForIdle()

      // Scroll down to Diagnostics card, forcing LazyColumn to compose recurring expenses, recurring incomes, and diagnostics
      composeTestRule.onNodeWithTag("configurations_lazy_column")
        .performScrollToNode(hasTestTag("diagnostics_settings_card"))
        // A barra flutuante cobre o fim da lista: rola um pouco mais para liberar os botões do cartão
        .performTouchInput { swipeUp() }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("diagnostics_settings_card").assertIsDisplayed()
      composeTestRule.onNodeWithTag("open_diagnostics_dialog_btn").performClick()
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("diagnostics_detail_dialog").assertIsDisplayed()
      composeTestRule.onNodeWithText("Central de Diagnóstico").assertIsDisplayed()
    } finally {
      runBlocking {
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
      }
      CrashDiagnostics.clearAllDiagnostics(activity)
    }
  }
}



