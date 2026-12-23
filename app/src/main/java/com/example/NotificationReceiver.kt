package com.example

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.database.AppDatabase
import com.example.database.ExpenseReminder
import com.example.database.FinanceRepository
import com.example.database.ReminderTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val REMINDER_CHANNEL_ID = "payment_reminders_channel"

private val TRAILING_INSTALLMENT_PARENS_REGEX = Regex("""\s*\(\d{1,2}/\d{1,2}\)\s*$""")
private val TRAILING_INSTALLMENT_LABEL_REGEX = Regex(
    """\s*[-–—•]\s*parcela\s+\d{1,2}/\d{1,2}\s*$""",
    RegexOption.IGNORE_CASE
)

fun formatYearMonth(timeInMillis: Long): String {
    val cal = Calendar.getInstance().apply { this.timeInMillis = timeInMillis }
    val year = cal.get(Calendar.YEAR)
    val month = cal.get(Calendar.MONTH) + 1
    return String.format(Locale.US, "%04d-%02d", year, month)
}

fun parseYearMonth(yearMonth: String): Pair<Int, Int>? {
    if (yearMonth.length != 7 || yearMonth[4] != '-') return null
    val year = yearMonth.substring(0, 4).toIntOrNull() ?: return null
    val month = yearMonth.substring(5, 7).toIntOrNull() ?: return null
    if (month !in 1..12) return null
    return year to month
}

fun addMonthsToYearMonth(yearMonth: String, deltaMonths: Int): String {
    val (year, month) = parseYearMonth(yearMonth) ?: return yearMonth
    val cal = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month - 1)
        add(Calendar.MONTH, deltaMonths)
    }
    return String.format(
        Locale.US,
        "%04d-%02d",
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH) + 1
    )
}

fun computeTriggerMillisForMonth(
    yearMonth: String,
    day: Int,
    hour: Int,
    minute: Int
): Long? {
    val (year, monthOneBased) = parseYearMonth(yearMonth) ?: return null
    val safeDay = day.coerceIn(1, 31)
    val safeHour = hour.coerceIn(0, 23)
    val safeMinute = minute.coerceIn(0, 59)

    val cal = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, monthOneBased - 1)
        set(Calendar.HOUR_OF_DAY, safeHour)
        set(Calendar.MINUTE, safeMinute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
        set(Calendar.DAY_OF_MONTH, minOf(safeDay, maxDay))
    }
    return cal.timeInMillis
}

fun cleanExpenseTitleForNotification(rawDescription: String): String {
    val stripped = rawDescription
        .trim()
        .replace(TRAILING_INSTALLMENT_PARENS_REGEX, "")
        .replace(TRAILING_INSTALLMENT_LABEL_REGEX, "")
        .trim()
    return stripped.ifBlank { "Despesa" }
}

fun formatReminderCurrencyPtBr(amount: Double): String {
    return NumberFormat.getCurrencyInstance(Locale("pt", "BR"))
        .format(amount)
        .replace('\u00A0', ' ')
}

fun buildReminderNotificationText(
    context: Context,
    cleanTitle: String,
    amount: Double,
    currentInstallment: Int? = null,
    totalInstallments: Int? = null
): String {
    val formattedAmount = formatReminderCurrencyPtBr(amount)
    return if (currentInstallment != null && totalInstallments != null && totalInstallments > 0) {
        context.getString(
            R.string.reminder_notification_installment_body,
            cleanTitle,
            currentInstallment,
            totalInstallments,
            formattedAmount
        )
    } else {
        context.getString(
            R.string.reminder_notification_single_body,
            cleanTitle,
            formattedAmount
        )
    }
}

fun computeNextAlarmTriggerMillis(
    target: ReminderTarget,
    day: Int,
    hour: Int,
    minute: Int,
    afterTimeMillis: Long
): Long? {
    return when (target) {
        is ReminderTarget.InstallmentGroup -> {
            val distinctMonths = target.installments
                .map { it.month }
                .filter { parseYearMonth(it) != null }
                .distinct()
                .sorted()
            distinctMonths.firstNotNullOfOrNull { month ->
                computeTriggerMillisForMonth(month, day, hour, minute)
                    ?.takeIf { it > afterTimeMillis }
            }
        }

        is ReminderTarget.OneOff -> {
            val baseMonth = target.expense.month.takeIf { parseYearMonth(it) != null }
                ?: formatYearMonth(target.expense.date)
            val firstTry = computeTriggerMillisForMonth(baseMonth, day, hour, minute)
            if (firstTry != null && firstTry > afterTimeMillis) {
                firstTry
            } else {
                val nextMonth = addMonthsToYearMonth(baseMonth, 1)
                computeTriggerMillisForMonth(nextMonth, day, hour, minute)
                    ?.takeIf { it > afterTimeMillis }
            }
        }

        is ReminderTarget.Recurring -> {
            val currentYm = formatYearMonth(afterTimeMillis)
            val masterYm = target.masterExpense.month.takeIf { parseYearMonth(it) != null } ?: currentYm
            val startYm = maxOf(currentYm, masterYm)
            val firstTry = computeTriggerMillisForMonth(startYm, day, hour, minute)
            if (firstTry != null && firstTry > afterTimeMillis) {
                firstTry
            } else {
                val nextYm = addMonthsToYearMonth(startYm, 1)
                computeTriggerMillisForMonth(nextYm, day, hour, minute)
            }
        }
    }
}

suspend fun syncReminderScheduleForKey(
    context: Context,
    reminderKey: Long,
    showToast: Boolean = false,
    database: AppDatabase = AppDatabase.getDatabase(context.applicationContext),
    nowMillis: Long = System.currentTimeMillis()
): Boolean {
    val appContext = context.applicationContext
    val reminder = database.reminderDao().getReminderForExpense(reminderKey)
    if (reminder == null || !reminder.isEnabled) {
        cancelAlarm(appContext, reminderKey)
        return false
    }

    val repository = FinanceRepository(database)
    val target = repository.resolveReminderTarget(reminderKey)
    if (target == null) {
        database.reminderDao().deleteReminderForExpense(reminderKey)
        cancelAlarm(appContext, reminderKey)
        return false
    }

    val nextTriggerMillis = computeNextAlarmTriggerMillis(
        target = target,
        day = reminder.reminderDay,
        hour = reminder.reminderHour,
        minute = reminder.reminderMinute,
        afterTimeMillis = nowMillis
    )

    if (nextTriggerMillis == null) {
        database.reminderDao().deleteReminderForExpense(reminderKey)
        cancelAlarm(appContext, reminderKey)
        if (showToast) {
            postMainThreadToast(
                appContext,
                appContext.getString(R.string.reminder_expired_window_toast)
            )
        }
        return false
    }

    val previewTitle = when (target) {
        is ReminderTarget.InstallmentGroup -> cleanExpenseTitleForNotification(target.installments.first().description)
        is ReminderTarget.OneOff -> cleanExpenseTitleForNotification(target.expense.description)
        is ReminderTarget.Recurring -> cleanExpenseTitleForNotification(target.masterExpense.description)
    }

    scheduleAlarmAtMillis(
        context = appContext,
        expenseId = reminderKey,
        description = previewTitle,
        day = reminder.reminderDay,
        hour = reminder.reminderHour,
        minute = reminder.reminderMinute,
        triggerAtMillis = nextTriggerMillis,
        showToast = showToast
    )
    return true
}

suspend fun syncAllStoredReminders(
    context: Context,
    database: AppDatabase = AppDatabase.getDatabase(context.applicationContext),
    nowMillis: Long = System.currentTimeMillis()
) {
    val appContext = context.applicationContext
    val reminders = database.reminderDao().getAllReminders().first()
    for (reminder in reminders) {
        syncReminderScheduleForKey(
            context = appContext,
            reminderKey = reminder.expenseId,
            showToast = false,
            database = database,
            nowMillis = nowMillis
        )
    }
}

suspend fun handleTriggeredReminderAlarm(
    context: Context,
    expenseId: Long,
    fallbackDescription: String? = null,
    fallbackDay: Int = -1,
    fallbackHour: Int = 9,
    fallbackMinute: Int = 0,
    database: AppDatabase = AppDatabase.getDatabase(context.applicationContext),
    nowMillis: Long = System.currentTimeMillis()
) {
    val appContext = context.applicationContext
    val storedReminder = database.reminderDao().getReminderForExpense(expenseId)
    if (storedReminder != null && !storedReminder.isEnabled) {
        cancelAlarm(appContext, expenseId)
        return
    }

    val repository = FinanceRepository(database)
    val target = repository.resolveReminderTarget(expenseId)
    if (target == null) {
        database.reminderDao().deleteReminderForExpense(expenseId)
        cancelAlarm(appContext, expenseId)
        return
    }

    val effectiveDay = storedReminder?.reminderDay ?: fallbackDay.takeIf { it in 1..31 } ?: 1
    val effectiveHour = storedReminder?.reminderHour ?: fallbackHour.coerceIn(0, 23)
    val effectiveMinute = storedReminder?.reminderMinute ?: fallbackMinute.coerceIn(0, 59)
    val currentYm = formatYearMonth(nowMillis)

    when (target) {
        is ReminderTarget.InstallmentGroup -> {
            val activeInstallment = target.installments.find { it.month == currentYm }
                ?: target.installments.lastOrNull { it.month <= currentYm }
                ?: target.installments.first()

            val cleanTitle = cleanExpenseTitleForNotification(
                activeInstallment.description.ifBlank { fallbackDescription ?: "Despesa" }
            )
            val totalInst = activeInstallment.totalInstallments ?: target.installments.size
            val currentInst = activeInstallment.currentInstallment
                ?: (target.installments.indexOf(activeInstallment) + 1)

            val bodyText = buildReminderNotificationText(
                context = appContext,
                cleanTitle = cleanTitle,
                amount = activeInstallment.amount,
                currentInstallment = currentInst,
                totalInstallments = totalInst
            )
            postPaymentReminderNotification(appContext, expenseId, bodyText)

            val hasFutureInstallment = target.installments.any { it.month > activeInstallment.month }
            if (!hasFutureInstallment) {
                database.reminderDao().deleteReminderForExpense(expenseId)
                cancelAlarm(appContext, expenseId)
            } else {
                val firedSlotMillis = computeTriggerMillisForMonth(
                    activeInstallment.month,
                    effectiveDay,
                    effectiveHour,
                    effectiveMinute
                ) ?: nowMillis
                val referenceAfterMillis = maxOf(nowMillis, firedSlotMillis) + 1_000L
                val nextTrigger = computeNextAlarmTriggerMillis(
                    target = target,
                    day = effectiveDay,
                    hour = effectiveHour,
                    minute = effectiveMinute,
                    afterTimeMillis = referenceAfterMillis
                )
                if (nextTrigger != null) {
                    scheduleAlarmAtMillis(
                        context = appContext,
                        expenseId = expenseId,
                        description = cleanTitle,
                        day = effectiveDay,
                        hour = effectiveHour,
                        minute = effectiveMinute,
                        triggerAtMillis = nextTrigger,
                        showToast = false
                    )
                } else {
                    database.reminderDao().deleteReminderForExpense(expenseId)
                    cancelAlarm(appContext, expenseId)
                }
            }
        }

        is ReminderTarget.OneOff -> {
            val cleanTitle = cleanExpenseTitleForNotification(
                target.expense.description.ifBlank { fallbackDescription ?: "Despesa" }
            )
            val bodyText = buildReminderNotificationText(
                context = appContext,
                cleanTitle = cleanTitle,
                amount = target.expense.amount
            )
            postPaymentReminderNotification(appContext, expenseId, bodyText)

            // One-off expense fires once and expires automatically
            database.reminderDao().deleteReminderForExpense(expenseId)
            cancelAlarm(appContext, expenseId)
        }

        is ReminderTarget.Recurring -> {
            val currentInstance = target.instancesByMonth[currentYm] ?: target.masterExpense
            val cleanTitle = cleanExpenseTitleForNotification(
                currentInstance.description.ifBlank { fallbackDescription ?: "Despesa" }
            )
            val bodyText = buildReminderNotificationText(
                context = appContext,
                cleanTitle = cleanTitle,
                amount = currentInstance.amount
            )
            postPaymentReminderNotification(appContext, expenseId, bodyText)

            val firedSlotMillis = computeTriggerMillisForMonth(
                currentYm,
                effectiveDay,
                effectiveHour,
                effectiveMinute
            ) ?: nowMillis
            val referenceAfterMillis = maxOf(nowMillis, firedSlotMillis) + 1_000L
            val nextTrigger = computeNextAlarmTriggerMillis(
                target = target,
                day = effectiveDay,
                hour = effectiveHour,
                minute = effectiveMinute,
                afterTimeMillis = referenceAfterMillis
            )
            if (nextTrigger != null) {
                scheduleAlarmAtMillis(
                    context = appContext,
                    expenseId = expenseId,
                    description = cleanTitle,
                    day = effectiveDay,
                    hour = effectiveHour,
                    minute = effectiveMinute,
                    triggerAtMillis = nextTrigger,
                    showToast = false
                )
            }
        }
    }
}

fun postPaymentReminderNotification(
    context: Context,
    expenseId: Long,
    bodyText: String
) {
    val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
            REMINDER_CHANNEL_ID,
            "Lembretes de Pagamento",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            this.description = "Notificações para pagar suas contas, parcelas e boletos"
        }
        notificationManager.createNotificationChannel(channel)
    }

    val launchIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
    }
    val pendingIntent = PendingIntent.getActivity(
        context,
        expenseId.toInt(),
        launchIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val largeIconBitmap = try {
        val drawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
        if (drawable != null) {
            if (drawable is BitmapDrawable) {
                drawable.bitmap
            } else {
                val bitmap = Bitmap.createBitmap(
                    drawable.intrinsicWidth.coerceAtLeast(1),
                    drawable.intrinsicHeight.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888
                )
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bitmap
            }
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

    val titleText = context.getString(R.string.reminder_notification_title)
    val notificationBuilder = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification_pending)
        .setContentTitle(titleText)
        .setContentText(bodyText)
        .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)

    if (largeIconBitmap != null) {
        notificationBuilder.setLargeIcon(largeIconBitmap)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Log.w("NotificationReceiver", "POST_NOTIFICATIONS not granted; skipping reminder notification")
            return
        }
    }

    try {
        notificationManager.notify(expenseId.toInt(), notificationBuilder.build())
    } catch (e: Exception) {
        Log.e("NotificationReceiver", "Failed posting payment reminder notification", e)
    }
}

class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.d("NotificationReceiver", "Alarm received!")
        val expenseId = intent.getLongExtra("expense_id", -1L)
        if (expenseId == -1L) return

        val fallbackDescription = intent.getStringExtra("description")
        val fallbackDay = intent.getIntExtra("reminder_day", -1)
        val fallbackHour = intent.getIntExtra("reminder_hour", 9)
        val fallbackMinute = intent.getIntExtra("reminder_minute", 0)

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                handleTriggeredReminderAlarm(
                    context = appContext,
                    expenseId = expenseId,
                    fallbackDescription = fallbackDescription,
                    fallbackDay = fallbackDay,
                    fallbackHour = fallbackHour,
                    fallbackMinute = fallbackMinute
                )
            } catch (e: Exception) {
                Log.e("NotificationReceiver", "Error handling triggered reminder alarm", e)
            } finally {
                try {
                    pendingResult?.finish()
                } catch (_: Exception) {
                }
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Log.d("BootReceiver", "Device rebooted or package replaced, syncing active reminders...")
            val pendingResult = goAsync()
            val appContext = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    syncAllStoredReminders(appContext)
                } catch (e: Exception) {
                    Log.e("BootReceiver", "Error rescheduling on boot or package replace", e)
                } finally {
                    try {
                        pendingResult?.finish()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}

fun scheduleAlarmAtMillis(
    context: Context,
    expenseId: Long,
    description: String,
    day: Int,
    hour: Int,
    minute: Int,
    triggerAtMillis: Long,
    showToast: Boolean = false
) {
    try {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val safeDay = day.coerceIn(1, 31)
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)

        val intent = Intent(appContext, NotificationReceiver::class.java).apply {
            putExtra("expense_id", expenseId)
            putExtra("description", description)
            putExtra("reminder_day", safeDay)
            putExtra("reminder_hour", safeHour)
            putExtra("reminder_minute", safeMinute)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            expenseId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            } else {
                alarmManager.setExact(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
        } catch (se: SecurityException) {
            Log.w("AlarmScheduler", "Exact alarm permission revoked; falling back to inexact alarm", se)
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent
            )
        }
        Log.d("AlarmScheduler", "Alarm scheduled for expenseId=$expenseId at millis=$triggerAtMillis")

        if (showToast) {
            val sdf = SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale("pt", "BR"))
            val formattedTime = sdf.format(Date(triggerAtMillis))
            postMainThreadToast(
                appContext,
                appContext.getString(R.string.reminder_scheduled_toast_format, formattedTime)
            )
        }
    } catch (e: Exception) {
        Log.e("AlarmScheduler", "Failed scheduling alarm for expense $expenseId", e)
    }
}

fun scheduleMonthlyAlarm(
    context: Context,
    expenseId: Long,
    description: String,
    day: Int,
    hour: Int,
    minute: Int,
    showToast: Boolean = false
) {
    val safeDay = day.coerceIn(1, 31)
    val safeHour = hour.coerceIn(0, 23)
    val safeMinute = minute.coerceIn(0, 59)
    val nowMillis = System.currentTimeMillis()
    val currentYm = formatYearMonth(nowMillis)
    val thisMonthMillis = computeTriggerMillisForMonth(currentYm, safeDay, safeHour, safeMinute)
    val nextTriggerMillis = if (thisMonthMillis != null && thisMonthMillis > nowMillis) {
        thisMonthMillis
    } else {
        computeTriggerMillisForMonth(addMonthsToYearMonth(currentYm, 1), safeDay, safeHour, safeMinute)
            ?: return
    }
    scheduleAlarmAtMillis(
        context = context,
        expenseId = expenseId,
        description = description,
        day = safeDay,
        hour = safeHour,
        minute = safeMinute,
        triggerAtMillis = nextTriggerMillis,
        showToast = showToast
    )
}

fun cancelAlarm(context: Context, expenseId: Long) {
    try {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(appContext, NotificationReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            expenseId.toInt(),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
            Log.d("AlarmScheduler", "Alarm cancelled for expense $expenseId")
        }
    } catch (e: Exception) {
        Log.w("AlarmScheduler", "Failed cancelling alarm for expense $expenseId", e)
    }
}

private fun postMainThreadToast(appContext: Context, message: String) {
    Handler(Looper.getMainLooper()).post {
        try {
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
        }
    }
}
