package com.example.database

import com.example.domain.PtBrDateUtils
import java.util.Calendar
import java.util.Locale

enum class RecurringRuleKind {
    EXPENSE,
    INCOME
}

data class RecurringOccurrenceHistoryItem(
    val entityId: Long,
    val syncUuid: String,
    val description: String,
    val amountCents: Long,
    val dateMillis: Long,
    val month: String,
    val isMaster: Boolean,
    val isOnlyThisOverride: Boolean
)

data class RecurringRuleOverview(
    val masterId: Long,
    val masterSyncUuid: String,
    val kind: RecurringRuleKind,
    val status: RecurrenceRuleStatus,
    val description: String,
    val amountCents: Long,
    val frequency: String,
    val startDateMillis: Long,
    val startMonth: String,
    val nextExpectedDateMillis: Long?,
    val nextExpectedMonth: String?,
    val categoryId: Long?,
    val paymentMethod: String?,
    val creditCardName: String?,
    val resumeMinDateMillis: Long?,
    val expectedMasterToken: ExpectedRevisionToken,
    val templateExpense: Expense? = null,
    val templateIncome: Income? = null,
    val masterExpense: Expense? = null,
    val masterIncome: Income? = null,
    val occurrences: List<RecurringOccurrenceHistoryItem> = emptyList()
)

object RecurrenceScheduleCalculator {
    private val YEAR_MONTH_REGEX = Regex("^\\d{4}-(0[1-9]|1[0-2])$")

    fun yearMonthFromMillis(millis: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = millis }
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun formatFrequencyLabelPtBr(frequency: String): String {
        return when (frequency.trim().lowercase(Locale.ROOT)) {
            "weekly", "semanal" -> "Semanal"
            "biweekly", "quinzenal" -> "Quinzenal"
            "yearly", "anual" -> "Anual"
            else -> "Mensal"
        }
    }

    fun buildSafeDateInMonth(year: Int, monthZeroBased: Int, desiredDay: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
            set(Calendar.DAY_OF_MONTH, minOf(desiredDay.coerceAtLeast(1), maxDay))
        }
        return cal.timeInMillis
    }

    fun computeRecurringDatesForMonth(
        masterDateMillis: Long,
        masterMonth: String,
        targetMonth: String,
        frequency: String
    ): List<Long> {
        if (!YEAR_MONTH_REGEX.matches(targetMonth)) return emptyList()
        val targetYear = targetMonth.substring(0, 4).toIntOrNull() ?: return emptyList()
        val targetMonthZeroBased = (targetMonth.substring(5, 7).toIntOrNull() ?: return emptyList()) - 1
        val masterCal = Calendar.getInstance().apply { timeInMillis = masterDateMillis }
        val originalDay = masterCal.get(Calendar.DAY_OF_MONTH)

        return when (frequency.trim().lowercase(Locale.ROOT)) {
            "yearly", "anual" -> {
                val masterMonthPart = masterMonth.takeIf { it.length == 7 }?.substring(5, 7)
                if (masterMonthPart != null && masterMonthPart != targetMonth.substring(5, 7)) {
                    emptyList()
                } else {
                    listOf(buildSafeDateInMonth(targetYear, targetMonthZeroBased, originalDay))
                }
            }
            "weekly", "semanal", "biweekly", "quinzenal" -> {
                val lower = frequency.trim().lowercase(Locale.ROOT)
                val stepDays = if (lower.startsWith("w") || lower.startsWith("s")) 7 else 14
                val monthStart = Calendar.getInstance().apply {
                    set(targetYear, targetMonthZeroBased, 1, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                val monthEnd = Calendar.getInstance().apply {
                    set(targetYear, targetMonthZeroBased, 1, 23, 59, 59)
                    set(Calendar.MILLISECOND, 999)
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                }.timeInMillis

                val iterCal = Calendar.getInstance().apply {
                    timeInMillis = masterDateMillis
                    set(Calendar.HOUR_OF_DAY, 12)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (iterCal.timeInMillis < monthStart) {
                    val diffDays = ((monthStart - iterCal.timeInMillis) / 86_400_000L).toInt()
                    val jumps = (diffDays / stepDays).coerceAtLeast(0)
                    iterCal.add(Calendar.DAY_OF_YEAR, jumps * stepDays)
                    while (iterCal.timeInMillis < monthStart) {
                        iterCal.add(Calendar.DAY_OF_YEAR, stepDays)
                    }
                }
                val results = mutableListOf<Long>()
                while (iterCal.timeInMillis <= monthEnd) {
                    if (iterCal.timeInMillis >= monthStart) {
                        results.add(iterCal.timeInMillis)
                    }
                    iterCal.add(Calendar.DAY_OF_YEAR, stepDays)
                }
                results
            }
            else -> {
                listOf(buildSafeDateInMonth(targetYear, targetMonthZeroBased, originalDay))
            }
        }
    }

    /**
     * Single predictable rule for the next future occurrence:
     * - Starts scanning months strictly AFTER [masterMonth] and >= [referenceNowMillis]'s month.
     * - Skips any month already materialized in [materializedMonths] (matching spawnRecurringsForMonth).
     * - Ignores any candidate date earlier than maxOf(startOfDay(referenceNowMillis), resumeMinDateMillis).
     */
    fun computeNextRecurringOccurrence(
        masterMonth: String,
        templateDateMillis: Long,
        templateMonth: String,
        frequency: String,
        materializedMonths: Set<String>,
        resumeMinDateMillis: Long? = null,
        referenceNowMillis: Long = System.currentTimeMillis()
    ): Pair<Long, String>? {
        if (!YEAR_MONTH_REGEX.matches(masterMonth)) return null
        val todayStart = PtBrDateUtils.startOfDayMillis(referenceNowMillis)
        val floorDayStart = maxOf(todayStart, resumeMinDateMillis ?: 0L)
        val earliestSpawnMonth = PtBrDateUtils.shiftYearMonth(masterMonth, 1)
        val floorMonth = yearMonthFromMillis(floorDayStart)
        var cursorMonth = if (earliestSpawnMonth >= floorMonth) earliestSpawnMonth else floorMonth

        repeat(24) {
            if (cursorMonth !in materializedMonths) {
                val candidates = computeRecurringDatesForMonth(
                    masterDateMillis = templateDateMillis,
                    masterMonth = templateMonth,
                    targetMonth = cursorMonth,
                    frequency = frequency
                )
                val firstEligible = candidates.firstOrNull { occMillis ->
                    PtBrDateUtils.startOfDayMillis(occMillis) >= floorDayStart
                }
                if (firstEligible != null) {
                    return firstEligible to cursorMonth
                }
            }
            cursorMonth = PtBrDateUtils.shiftYearMonth(cursorMonth, 1)
        }
        return null
    }
}
