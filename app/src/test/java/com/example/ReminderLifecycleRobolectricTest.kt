package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.Category
import com.example.database.Expense
import com.example.database.ExpenseReminder
import com.example.database.FinanceRepository
import com.example.database.canonicalReminderKey
import com.example.ui.theme.FinanceAppTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReminderLifecycleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: FinanceRepository
    private lateinit var alarmManager: AlarmManager
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = FinanceRepository(db)
        alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        db.close()
    }

    @Test
    fun `installment reminder shares canonical key fires with progress and expires after last installment`() = runBlocking {
        val catId = db.categoryDao().insertCategory(
            Category(name = "Eletrônicos", icon = "💻", color = "#FF65359C", type = "expense")
        )
        // Purchase on 2026-11-03 via pix_debit -> Parcela 1 in 2026-11, Parcela 2 in 2026-12
        val nov3Millis = computeTriggerMillisForMonth("2026-11", 3, 10, 0)!!
        val masterId = repository.insertExpense(
            description = "Notebook (1/2)",
            invoiceName = null,
            amount = 350.0,
            categoryId = catId,
            paymentMethod = "pix_debit",
            date = nov3Millis,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 2
        )
        repository.saveReminder(masterId, reminderDay = 10, reminderHour = 9, reminderMinute = 30)

        val installments = db.expenseDao().getInstallmentsByMasterId(masterId)
        assertEquals(2, installments.size)
        val parcela1 = installments[0]
        val parcela2 = installments[1]

        // Both installments resolve to the same shared canonical reminder key and load the shared reminder
        assertEquals(masterId, parcela1.canonicalReminderKey)
        assertEquals(masterId, parcela2.canonicalReminderKey)
        assertNotNull(repository.getReminderForExpenseGroup(parcela1))
        assertNotNull(repository.getReminderForExpenseGroup(parcela2))

        // Initial schedule on Nov 3 aligns to Nov 10, 2026 09:30
        val scheduledOk = syncReminderScheduleForKey(
            context = context,
            reminderKey = masterId,
            showToast = false,
            database = db,
            nowMillis = nov3Millis
        )
        assertTrue(scheduledOk)
        val expectedNov10 = computeTriggerMillisForMonth("2026-11", 10, 9, 30)!!
        assertEquals(expectedNov10, shadowOf(alarmManager).nextScheduledAlarm?.triggerAtTime)

        // 1) Fire Parcela 1/2 on 2026-11-10 09:30 -> notifies Parcela 1/2 + R$ 350,00 and schedules Dec 10, 2026
        handleTriggeredReminderAlarm(
            context = context,
            expenseId = masterId,
            database = db,
            nowMillis = expectedNov10
        )

        val firstNotif = shadowOf(notificationManager).getNotification(masterId.toInt())
        assertNotNull(firstNotif)
        val firstBody = firstNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals("Notebook — Parcela 1/2 • R$ 350,00 vence hoje.", firstBody)

        // Reminder stays active for Parcela 2/2 in December
        assertNotNull(repository.getReminderForExpense(masterId))
        val expectedDec10 = computeTriggerMillisForMonth("2026-12", 10, 9, 30)!!
        assertEquals(expectedDec10, shadowOf(alarmManager).nextScheduledAlarm?.triggerAtTime)

        // 2) Fire Parcela 2/2 (final installment!) on 2026-12-10 09:30 -> notifies Parcela 2/2 and expires!
        notificationManager.cancelAll()
        handleTriggeredReminderAlarm(
            context = context,
            expenseId = masterId,
            database = db,
            nowMillis = expectedDec10
        )

        val finalNotif = shadowOf(notificationManager).getNotification(masterId.toInt())
        assertNotNull(finalNotif)
        val finalBody = finalNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals("Notebook — Parcela 2/2 • R$ 350,00 vence hoje.", finalBody)

        // Reminder is automatically removed from Room and no further OS alarm remains
        assertNull(repository.getReminderForExpense(masterId))
        assertNull(shadowOf(alarmManager).nextScheduledAlarm)
    }

    @Test
    fun `credit card installment starting next month schedules first alarm on first installment month`() = runBlocking {
        val catId = db.categoryDao().insertCategory(
            Category(name = "Compras", icon = "🛍️", color = "#FFD81B60", type = "expense")
        )
        // Purchase on 2026-11-03 via credit_card -> Parcela 1 is allocated to 2026-12, Parcela 3 to 2027-02
        val nov3Millis = computeTriggerMillisForMonth("2026-11", 3, 10, 0)!!
        val masterId = repository.insertExpense(
            description = "Celular",
            invoiceName = null,
            amount = 299.90,
            categoryId = catId,
            paymentMethod = "credit_card",
            date = nov3Millis,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3
        )
        repository.saveReminder(masterId, reminderDay = 15, reminderHour = 8, reminderMinute = 0)

        val scheduled = syncReminderScheduleForKey(
            context = context,
            reminderKey = masterId,
            showToast = false,
            database = db,
            nowMillis = nov3Millis
        )
        assertTrue(scheduled)

        // Must schedule 2026-12-15 08:00 (not 2026-11-15)
        val expectedDec15 = computeTriggerMillisForMonth("2026-12", 15, 8, 0)!!
        assertEquals(expectedDec15, shadowOf(alarmManager).nextScheduledAlarm?.triggerAtTime)
        cancelAlarm(context, masterId)
    }

    @Test
    fun `one-off expense fires notification once and removes reminder without rescheduling`() = runBlocking {
        val catId = db.categoryDao().insertCategory(
            Category(name = "Contas", icon = "📄", color = "#FF7B1FA2", type = "expense")
        )
        val nov3Millis = computeTriggerMillisForMonth("2026-11", 3, 10, 0)!!
        val oneOffId = repository.insertExpense(
            description = "Boleto Condomínio",
            invoiceName = null,
            amount = 480.50,
            categoryId = catId,
            paymentMethod = "pix_debit",
            date = nov3Millis,
            isRecurring = false,
            isInstallment = false,
            totalInstallments = null
        )
        repository.saveReminder(oneOffId, reminderDay = 12, reminderHour = 9, reminderMinute = 0)
        assertTrue(syncReminderScheduleForKey(context, oneOffId, false, db, nov3Millis))

        val expectedNov12 = computeTriggerMillisForMonth("2026-11", 12, 9, 0)!!
        assertEquals(expectedNov12, shadowOf(alarmManager).nextScheduledAlarm?.triggerAtTime)

        handleTriggeredReminderAlarm(
            context = context,
            expenseId = oneOffId,
            database = db,
            nowMillis = expectedNov12
        )

        val notif = shadowOf(notificationManager).getNotification(oneOffId.toInt())
        assertNotNull(notif)
        val body = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals("Boleto Condomínio • R$ 480,50 vence hoje.", body)

        // One-off reminder must be deleted and not rescheduled
        assertNull(repository.getReminderForExpense(oneOffId))
        assertNull(shadowOf(alarmManager).nextScheduledAlarm)
    }

    @Test
    fun `recurring expense keeps reminder active and schedules next month continuously`() = runBlocking {
        val catId = db.categoryDao().insertCategory(
            Category(name = "Casa", icon = "🏠", color = "#FF00796B", type = "expense")
        )
        val nov3Millis = computeTriggerMillisForMonth("2026-11", 3, 10, 0)!!
        val recurringId = repository.insertExpense(
            description = "Internet Fibra",
            invoiceName = null,
            amount = 119.90,
            categoryId = catId,
            paymentMethod = "pix_debit",
            date = nov3Millis,
            isRecurring = true,
            isInstallment = false,
            totalInstallments = null
        )
        repository.saveReminder(recurringId, reminderDay = 20, reminderHour = 9, reminderMinute = 0)
        assertTrue(syncReminderScheduleForKey(context, recurringId, false, db, nov3Millis))

        val nov20 = computeTriggerMillisForMonth("2026-11", 20, 9, 0)!!
        handleTriggeredReminderAlarm(
            context = context,
            expenseId = recurringId,
            database = db,
            nowMillis = nov20
        )

        val notif = shadowOf(notificationManager).getNotification(recurringId.toInt())
        assertNotNull(notif)
        val body = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals("Internet Fibra • R$ 119,90 vence hoje.", body)

        // Recurring reminder stays stored and schedules Dec 20, 2026
        assertNotNull(repository.getReminderForExpense(recurringId))
        val expectedDec20 = computeTriggerMillisForMonth("2026-12", 20, 9, 0)!!
        assertEquals(expectedDec20, shadowOf(alarmManager).nextScheduledAlarm?.triggerAtTime)
        cancelAlarm(context, recurringId)
    }

    @Test
    fun `deleting single first installment preserves shared reminder for remaining siblings`() = runBlocking {
        val catId = db.categoryDao().insertCategory(
            Category(name = "Casa", icon = "🏠", color = "#FF00796B", type = "expense")
        )
        val nov3Millis = computeTriggerMillisForMonth("2026-11", 3, 10, 0)!!
        val masterId = repository.insertExpense(
            description = "Geladeira",
            invoiceName = null,
            amount = 420.0,
            categoryId = catId,
            paymentMethod = "pix_debit",
            date = nov3Millis,
            isRecurring = false,
            isInstallment = true,
            totalInstallments = 3
        )
        repository.saveReminder(masterId, reminderDay = 10, reminderHour = 9, reminderMinute = 0)

        val allBefore = db.expenseDao().getInstallmentsByMasterId(masterId)
        assertEquals(3, allBefore.size)
        val firstInstallment = allBefore.first { it.currentInstallment == 1 }

        // Delete ONLY installment #1 (whose id == masterId)
        val deleteFirstOutcome = repository.deleteExpenseWithReminderCleanup(firstInstallment.id)
        assertFalse(deleteFirstOutcome.cancelledReminderKeys.contains(masterId))
        assertEquals(masterId, deleteFirstOutcome.rescheduledReminderKey)
        assertNotNull(repository.getReminderForExpense(masterId))

        // Rescheduling now skips deleted 2026-11 and aligns directly to Parcela 2/3 in 2026-12!
        assertTrue(syncReminderScheduleForKey(context, masterId, false, db, nov3Millis))
        val expectedDec10 = computeTriggerMillisForMonth("2026-12", 10, 9, 0)!!
        assertEquals(expectedDec10, shadowOf(alarmManager).nextScheduledAlarm?.triggerAtTime)

        // Deleting the full installment plan cleans up the shared reminder
        repository.deleteFullInstallments(masterId)
        cancelAlarm(context, masterId)
        assertNull(repository.getReminderForExpense(masterId))
    }

    @Test
    fun `expense item card displays bell badge with configured day when reminder is active`() {
        val sampleInstallment = Expense(
            id = 42L,
            description = "Notebook Pro",
            amount = 350.0,
            categoryId = 1L,
            paymentMethod = "credit_card",
            date = 1730500000000L,
            month = "2026-12",
            isInstallment = true,
            currentInstallment = 2,
            totalInstallments = 6,
            masterExpenseId = 41L,
            creditCardName = "Nubank"
        )
        val reminder = ExpenseReminder(
            expenseId = 41L,
            reminderDay = 10,
            reminderHour = 9,
            reminderMinute = 0,
            isEnabled = true
        )

        composeRule.setContent {
            FinanceAppTheme(darkTheme = false) {
                ExpenseItemCard(
                    expense = sampleInstallment,
                    catColor = Color(0xFF65359C),
                    categoryName = "Eletrônicos",
                    categoryEmoji = "💻",
                    activeReminder = reminder,
                    onDelete = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Notebook Pro").assertIsDisplayed()
        composeRule.onNodeWithText("2/6").assertIsDisplayed()
        composeRule.onNodeWithTag("expense_reminder_badge_42", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Dia 10").assertIsDisplayed()
    }
}
