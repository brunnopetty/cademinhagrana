package com.example.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

val PtBrLocale: Locale = Locale("pt", "BR")

/**
 * Exact monetary conversion and PT-BR formatting utilities ("R$ 3.200,00")
 * backed by integer cents (Long) and BigDecimal to avoid IEEE-754 floating-point drift.
 */
object MoneyFormatter {

    private val symbols: DecimalFormatSymbols by lazy {
        DecimalFormatSymbols(PtBrLocale).apply {
            groupingSeparator = '.'
            decimalSeparator = ','
        }
    }

    private val decimalFormatTL = ThreadLocal.withInitial {
        DecimalFormat("#,##0.00", symbols)
    }

    fun doubleToCents(value: Double): Long {
        if (!value.isFinite()) return 0L
        return try {
            BigDecimal.valueOf(value)
                .movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        } catch (_: Exception) {
            Math.round(value * 100.0)
        }
    }

    fun centsToDouble(cents: Long): Double {
        return BigDecimal.valueOf(cents, 2).toDouble()
    }

    fun formatCents(
        cents: Long,
        hidden: Boolean = false,
        showPlusSign: Boolean = false
    ): String {
        val sign = when {
            cents < 0L -> "- "
            showPlusSign && cents > 0L -> "+ "
            else -> ""
        }
        if (hidden) {
            return "${sign}R$ •••••"
        }
        val absBigDecimal = BigDecimal.valueOf(abs(cents), 2)
        val formattedNumber = decimalFormatTL.get()?.format(absBigDecimal) ?: "0,00"
        return "${sign}R$ $formattedNumber"
    }

    fun formatDouble(
        amount: Double,
        hidden: Boolean = false,
        showPlusSign: Boolean = false
    ): String {
        return formatCents(
            cents = doubleToCents(amount),
            hidden = hidden,
            showPlusSign = showPlusSign
        )
    }

    fun formatPlainNumberFromCents(cents: Long): String {
        val absBigDecimal = BigDecimal.valueOf(abs(cents), 2)
        val formatted = decimalFormatTL.get()?.format(absBigDecimal) ?: "0,00"
        return if (cents < 0L) "-$formatted" else formatted
    }

    /**
     * Parses user-typed currency strings in flexible PT-BR or decimal formats:
     * - "R$ 3.200,50" -> 320050L
     * - "3200,50" -> 320050L
     * - "3200.50" -> 320050L
     * - "150" -> 15000L
     */
    fun parseFlexibleToCents(rawInput: String): Long? {
        val cleaned = rawInput
            .replace("R$", "", ignoreCase = true)
            .replace(" ", "")
            .trim()
        if (cleaned.isEmpty()) return null

        val normalized = when {
            cleaned.contains(',') && cleaned.contains('.') -> {
                val lastComma = cleaned.lastIndexOf(',')
                val lastDot = cleaned.lastIndexOf('.')
                if (lastComma > lastDot) {
                    cleaned.replace(".", "").replace(',', '.')
                } else {
                    cleaned.replace(",", "")
                }
            }
            cleaned.contains(',') -> cleaned.replace(',', '.')
            else -> cleaned
        }

        return try {
            val bd = BigDecimal(normalized)
            if (bd < BigDecimal.ZERO) return null
            // Regra explícita: rejeitar frações de centavos (mais de 2 casas decimais não-nulas) sem arredondamento silencioso
            if (bd.stripTrailingZeros().scale() > 2) {
                return null
            }
            bd.movePointRight(2)
                .setScale(0, RoundingMode.UNNECESSARY)
                .longValueExact()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses ATM-style digit input ("320000" -> 320000L -> "3.200,00").
     */
    fun digitsOnlyToCents(input: String, maxDigits: Int = 11): Long {
        val digits = input.filter { it.isDigit() }.take(maxDigits)
        if (digits.isEmpty()) return 0L
        return digits.toLongOrNull() ?: 0L
    }

    /**
     * Splits a total purchase amount in cents across [installmentCount] installments
     * without losing or inventing a single cent. Any remainder cents are added to the
     * earliest installments so `result.sum() == totalCents` is mathematically guaranteed.
     */
    fun splitTotalAcrossInstallments(totalCents: Long, installmentCount: Int): List<Long> {
        val safeCount = installmentCount.coerceAtLeast(1)
        if (totalCents <= 0L) return List(safeCount) { 0L }
        val base = totalCents / safeCount
        val remainder = (totalCents % safeCount).toInt()
        return List(safeCount) { index ->
            if (index < remainder) base + 1L else base
        }
    }
}

sealed interface InstallmentPreviewResult {
    data class Valid(
        val installmentCount: Int,
        val installmentTotalMode: Boolean,
        val inputCents: Long,
        val perInstallmentCents: List<Long>,
        val totalCents: Long,
        val firstInstallmentCents: Long,
        val regularInstallmentCents: Long,
        val remainderCount: Int
    ) : InstallmentPreviewResult

    data class Invalid(val reason: String) : InstallmentPreviewResult
}

object InstallmentPreviewCalculator {
    const val MIN_INSTALLMENTS = 2
    const val MAX_INSTALLMENTS = 48

    fun calculate(
        inputCents: Long?,
        installmentCount: Int?,
        installmentTotalMode: Boolean
    ): InstallmentPreviewResult {
        if (inputCents == null || inputCents <= 0L) {
            return InstallmentPreviewResult.Invalid("Informe um valor maior que zero para calcular as parcelas.")
        }
        if (installmentCount == null || installmentCount !in MIN_INSTALLMENTS..MAX_INSTALLMENTS) {
            return InstallmentPreviewResult.Invalid("Informe entre $MIN_INSTALLMENTS e $MAX_INSTALLMENTS parcelas.")
        }
        return if (installmentTotalMode) {
            val splits = MoneyFormatter.splitTotalAcrossInstallments(inputCents, installmentCount)
            val first = splits.first()
            val regular = splits.last()
            val remCount = splits.count { it > regular }
            InstallmentPreviewResult.Valid(
                installmentCount = installmentCount,
                installmentTotalMode = true,
                inputCents = inputCents,
                perInstallmentCents = splits,
                totalCents = inputCents,
                firstInstallmentCents = first,
                regularInstallmentCents = regular,
                remainderCount = remCount
            )
        } else {
            val total = try {
                Math.multiplyExact(inputCents, installmentCount.toLong())
            } catch (_: ArithmeticException) {
                return InstallmentPreviewResult.Invalid("O valor total excede o limite suportado.")
            }
            val splits = List(installmentCount) { inputCents }
            InstallmentPreviewResult.Valid(
                installmentCount = installmentCount,
                installmentTotalMode = false,
                inputCents = inputCents,
                perInstallmentCents = splits,
                totalCents = total,
                firstInstallmentCents = inputCents,
                regularInstallmentCents = inputCents,
                remainderCount = 0
            )
        }
    }
}


/**
 * Standardized PT-BR date formatting using DD-MM-AAAA ("dd-MM-yyyy") across the entire app.
 */
object PtBrDateUtils {

    fun allocatedMonth(
        timestamp: Long,
        paymentMethod: String,
        closingDay: Int? = null
    ): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = timestamp
        when (paymentMethod) {
            "credit_card" -> {
                if (closingDay != null && closingDay in 1..31) {
                    val purchaseDay = cal.get(Calendar.DAY_OF_MONTH)
                    if (purchaseDay >= closingDay) {
                        cal.add(Calendar.MONTH, 1)
                    }
                } else {
                    cal.add(Calendar.MONTH, 1)
                }
            }
            "poli", "mainha" -> {
                cal.add(Calendar.MONTH, 1)
            }
        }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        return String.format(Locale.US, "%04d-%02d", year, month)
    }


    private val ddMmYyyyFormatTL = ThreadLocal.withInitial {
        SimpleDateFormat("dd-MM-yyyy", PtBrLocale).apply { isLenient = false }
    }

    private val slashFallbackFormatTL = ThreadLocal.withInitial {
        SimpleDateFormat("dd/MM/yyyy", PtBrLocale).apply { isLenient = false }
    }

    private val dayOfWeekFormatTL = ThreadLocal.withInitial {
        SimpleDateFormat("EEEE", PtBrLocale)
    }

    private val dateTimeFormatTL = ThreadLocal.withInitial {
        SimpleDateFormat("dd-MM-yyyy 'às' HH:mm", PtBrLocale)
    }

    fun formatDdMmYyyy(timestamp: Long): String {
        return ddMmYyyyFormatTL.get()?.format(Date(timestamp)) ?: ""
    }

    fun formatDateTime(timestamp: Long): String {
        return dateTimeFormatTL.get()?.format(Date(timestamp)) ?: ""
    }

    fun parseDdMmYyyy(text: String): Long? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        return try {
            val parsed = if (clean.contains('/')) {
                slashFallbackFormatTL.get()?.parse(clean)
            } else {
                ddMmYyyyFormatTL.get()?.parse(clean)
            }
            parsed?.let { normalizeToNoon(it.time) }
        } catch (_: Exception) {
            null
        }
    }

    fun normalizeToNoon(timestamp: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = timestamp
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun startOfDayMillis(timestamp: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = timestamp
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun endOfDayMillis(timestamp: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = timestamp
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }
        return cal.timeInMillis
    }

    fun formatDayGroupHeader(timestamp: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val targetStart = startOfDayMillis(timestamp)
        val todayStart = startOfDayMillis(nowMillis)
        val diffDays = ((targetStart - todayStart) / 86_400_000L).toInt()
        val dateStr = formatDdMmYyyy(timestamp)
        return when (diffDays) {
            0 -> "Hoje • $dateStr"
            -1 -> "Ontem • $dateStr"
            1 -> "Amanhã • $dateStr"
            else -> {
                val weekday = (dayOfWeekFormatTL.get()?.format(Date(timestamp)) ?: "")
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(PtBrLocale) else it.toString() }
                if (weekday.isNotBlank()) "$weekday • $dateStr" else dateStr
            }
        }
    }

    private val monthAbbreviations = listOf(
        "jan", "fev", "mar", "abr", "mai", "jun", "jul", "ago", "set", "out", "nov", "dez"
    )

    /** "12 dez" — com o ano apenas quando não é o ano corrente. */
    fun formatDayMonthShort(timestamp: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val year = cal.get(Calendar.YEAR)
        val currentYear = Calendar.getInstance().apply { timeInMillis = nowMillis }.get(Calendar.YEAR)
        val base = "${cal.get(Calendar.DAY_OF_MONTH)} ${monthAbbreviations[cal.get(Calendar.MONTH)]}"
        return if (year == currentYear) base else "$base $year"
    }

    /** "Segunda", "Sábado" — sem o sufixo "-feira". */
    fun formatWeekday(timestamp: Long): String =
        (dayOfWeekFormatTL.get()?.format(Date(timestamp)) ?: "")
            .substringBefore("-feira")
            .replaceFirstChar { it.titlecase(PtBrLocale) }

    /** "Hoje", "Ontem", "Amanhã" ou a data curta. */
    fun formatFriendlyDay(timestamp: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val day = startOfDayMillis(timestamp)
        fun shifted(days: Int) = Calendar.getInstance().apply {
            timeInMillis = startOfDayMillis(nowMillis)
            add(Calendar.DAY_OF_MONTH, days)
        }.timeInMillis
        return when (day) {
            shifted(0) -> "Hoje"
            shifted(-1) -> "Ontem"
            shifted(1) -> "Amanhã"
            else -> formatDayMonthShort(timestamp, nowMillis)
        }
    }

    fun currentYearMonth(nowMillis: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun shiftYearMonth(yearMonth: String, deltaMonths: Int): String {
        if (yearMonth.length != 7 || yearMonth[4] != '-') return yearMonth
        val year = yearMonth.substring(0, 4).toIntOrNull() ?: return yearMonth
        val month = yearMonth.substring(5, 7).toIntOrNull() ?: return yearMonth
        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            add(Calendar.MONTH, deltaMonths)
        }
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun yearMonthFromMillis(timestamp: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun diffMonths(fromYearMonth: String, toYearMonth: String): Int {
        if (fromYearMonth.length != 7 || toYearMonth.length != 7) return 0
        val fromY = fromYearMonth.substring(0, 4).toIntOrNull() ?: return 0
        val fromM = fromYearMonth.substring(5, 7).toIntOrNull() ?: return 0
        val toY = toYearMonth.substring(0, 4).toIntOrNull() ?: return 0
        val toM = toYearMonth.substring(5, 7).toIntOrNull() ?: return 0
        return (toY - fromY) * 12 + (toM - fromM)
    }

    fun formatMonthYearLong(yearMonth: String): String {
        if (yearMonth.length != 7) return yearMonth
        val parts = yearMonth.split("-")
        if (parts.size != 2) return yearMonth
        val monthName = monthFullName(parts[1])
        return "$monthName ${parts[0]}"
    }

    fun formatMonthYearShort(yearMonth: String): String {
        if (yearMonth.length != 7) return yearMonth
        val parts = yearMonth.split("-")
        if (parts.size != 2) return yearMonth
        val shortMonth = monthShortName(parts[1])
        return "$shortMonth/${parts[0].takeLast(2)}"
    }

    fun monthFullName(twoDigitMonth: String): String = when (twoDigitMonth) {
        "01" -> "Janeiro"
        "02" -> "Fevereiro"
        "03" -> "Março"
        "04" -> "Abril"
        "05" -> "Maio"
        "06" -> "Junho"
        "07" -> "Julho"
        "08" -> "Agosto"
        "09" -> "Setembro"
        "10" -> "Outubro"
        "11" -> "Novembro"
        "12" -> "Dezembro"
        else -> twoDigitMonth
    }

    fun monthShortName(twoDigitMonth: String): String = when (twoDigitMonth) {
        "01" -> "Jan"
        "02" -> "Fev"
        "03" -> "Mar"
        "04" -> "Abr"
        "05" -> "Mai"
        "06" -> "Jun"
        "07" -> "Jul"
        "08" -> "Ago"
        "09" -> "Set"
        "10" -> "Out"
        "11" -> "Nov"
        "12" -> "Dez"
        else -> twoDigitMonth
    }

    fun formatShortDayMonth(timestamp: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val monthShort = monthShortName(String.format(Locale.US, "%02d", cal.get(Calendar.MONTH) + 1))
        return String.format(Locale.getDefault(), "%02d %s", day, monthShort)
    }

    fun formatExtratoDayHeader(timestamp: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val targetStart = startOfDayMillis(timestamp)
        val todayStart = startOfDayMillis(nowMillis)
        val diffDays = ((targetStart - todayStart) / 86_400_000L).toInt()
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val monthShort = monthShortName(String.format(Locale.US, "%02d", cal.get(Calendar.MONTH) + 1)).uppercase(PtBrLocale)
        val shortDate = String.format(Locale.getDefault(), "%02d %s", day, monthShort)
        return when (diffDays) {
            0 -> "HOJE — $shortDate"
            -1 -> "ONTEM — $shortDate"
            else -> {
                val weekday = (dayOfWeekFormatTL.get()?.format(Date(timestamp)) ?: "")
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(PtBrLocale) else it.toString() }
                if (weekday.isNotBlank()) "$shortDate — $weekday" else shortDate
            }
        }
    }
}
