package com.example.database

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Handles complete RFC-4180 CSV export/import (with CsvImportAnalyzer duplicate prevention),
 * native Android A4 PDF Financial Reports, and mobile-optimized PNG Financial Reports (Monthly & Annual).
 */
class ReportExporter(
    private val context: Context,
    private val database: AppDatabase
) {
    private val csvAnalyzer = CsvImportAnalyzer(database)

    companion object {
        private const val DEFAULT_CACHE_MAX_AGE_MS = 3_600_000L // 1 hour

        /**
         * Purges temporary export/backup files older than [maxAgeMillis] inside cacheDir/backups
         * and leftover temp_restore_*.tmp files so sensitive financial snapshots do not linger on disk.
         */
        fun cleanupStaleExportCache(context: Context, maxAgeMillis: Long = DEFAULT_CACHE_MAX_AGE_MS): Int {
            var deleted = 0
            val now = System.currentTimeMillis()
            try {
                val backupDir = File(context.cacheDir, "backups")
                if (backupDir.exists()) {
                    backupDir.listFiles()?.forEach { file ->
                        if (file.isFile && (now - file.lastModified()) >= maxAgeMillis) {
                            if (file.delete()) deleted++
                        }
                    }
                }
                context.cacheDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.startsWith("temp_restore_") && (now - file.lastModified()) >= maxAgeMillis) {
                        if (file.delete()) deleted++
                    }
                }
            } catch (_: Exception) {
            }
            return deleted
        }
    }

    suspend fun exportCsv(
        outputStream: OutputStream,
        onlyMonth: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val categoriesById = database.categoryDao().getAllCategories().first().associateBy { it.id }
            val expenses = database.expenseDao().getAllExpenses().first()
                .let { list -> if (onlyMonth != null) list.filter { it.month == onlyMonth } else list }
                .sortedByDescending { it.date }
            val incomes = database.incomeDao().getAllIncomes().first()
                .let { list -> if (onlyMonth != null) list.filter { it.month == onlyMonth } else list }
                .sortedByDescending { it.date }

            outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(
                    "TIPO,DESCRICAO,NOME_FATURA,VALOR_REAIS,VALOR_CENTAVOS,CATEGORIA_ID,CATEGORIA_NOME,FORMA_PAGAMENTO,CARTAO,DATA_DD_MM_AAAA,TIMESTAMP,COMPETENCIA,PARCELA_ATUAL,TOTAL_PARCELAS,RECORRENTE,DIVIDIDO_COM,OBSERVACOES,ID_ORIGEM\n"
                )
                for (exp in expenses) {
                    val catName = categoriesById[exp.categoryId]?.name ?: "Outros"
                    val origin = exp.originId?.takeIf { it.isNotBlank() } ?: exp.syncUuid
                    val row = listOf(
                        "DESPESA",
                        csvEscape(exp.description),
                        csvEscape(exp.invoiceName.orEmpty()),
                        MoneyFormatter.centsToDouble(exp.effectiveCents).toString(),
                        exp.effectiveCents.toString(),
                        exp.categoryId.toString(),
                        csvEscape(catName),
                        csvEscape(exp.paymentMethod),
                        csvEscape(exp.creditCardName.orEmpty()),
                        PtBrDateUtils.formatDdMmYyyy(exp.date),
                        exp.date.toString(),
                        exp.month,
                        (exp.currentInstallment ?: "").toString(),
                        (exp.totalInstallments ?: "").toString(),
                        exp.isRecurring.toString(),
                        csvEscape(exp.splitWithPerson.orEmpty()),
                        csvEscape(exp.notes.orEmpty()),
                        csvEscape(origin)
                    ).joinToString(",")
                    writer.write(row)
                    writer.write("\n")
                }

                for (inc in incomes) {
                    val origin = inc.originId?.takeIf { it.isNotBlank() } ?: inc.syncUuid
                    val row = listOf(
                        "RECEITA",
                        csvEscape(inc.description),
                        "",
                        MoneyFormatter.centsToDouble(inc.effectiveCents).toString(),
                        inc.effectiveCents.toString(),
                        (inc.categoryId ?: 0L).toString(),
                        csvEscape(inc.category),
                        "receita",
                        "",
                        PtBrDateUtils.formatDdMmYyyy(inc.date),
                        inc.date.toString(),
                        inc.month,
                        "",
                        "",
                        inc.isRecurring.toString(),
                        "",
                        csvEscape(inc.notes.orEmpty()),
                        csvEscape(origin)
                    ).joinToString(",")
                    writer.write(row)
                    writer.write("\n")
                }
                writer.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun analyzeCsv(inputStream: InputStream): CsvImportAnalysis {
        return csvAnalyzer.analyze(inputStream)
    }

    suspend fun commitAnalyzedCsv(
        analysis: CsvImportAnalysis,
        importDuplicates: Boolean = false,
        selectedDuplicateRowNumbers: Set<Int> = emptySet()
    ): CsvImportCommitResult {
        return csvAnalyzer.commit(analysis, importDuplicates, selectedDuplicateRowNumbers)
    }

    /**
     * Programmatic CSV import that automatically skips duplicate records by default
     * so repeated imports of the same CSV file never duplicate history.
     */
    suspend fun importCsv(inputStream: InputStream, importDuplicates: Boolean = false): Int = withContext(Dispatchers.IO) {
        val analysis = csvAnalyzer.analyze(inputStream)
        val result = csvAnalyzer.commit(analysis, importDuplicates = importDuplicates)
        result.importedCount
    }

    /**
     * Generates a clean, printable A4 PDF Financial Report (Monthly or Annual) inside cacheDir/backups
     * and returns its shareable FileProvider Uri.
     */
    suspend fun createPdfFinancialReportUri(
        periodFilter: String, // "YYYY-MM" for monthly or "YYYY" for annual
        reportTitle: String
    ): Uri? = withContext(Dispatchers.IO) {
        cleanupStaleExportCache(context)
        try {
            val allExpenses = database.expenseDao().getAllExpenses().first()
            val allIncomes = database.incomeDao().getAllIncomes().first()
            val categoriesById = database.categoryDao().getAllCategories().first().associateBy { it.id }

            val expenses = allExpenses.filter { it.month.startsWith(periodFilter) }.sortedByDescending { it.date }
            val incomes = allIncomes.filter { it.month.startsWith(periodFilter) }.sortedByDescending { it.date }

            val totalIncCents = incomes.sumOf { it.effectiveCents }
            val totalExpCents = expenses.sumOf { it.effectiveCents }
            val netCents = totalIncCents - totalExpCents

            val byCategory = expenses.groupBy { it.categoryId }
                .map { (catId, list) -> (categoriesById[catId]?.name ?: "Outros") to list.sumOf { it.effectiveCents } }
                .sortedByDescending { it.second }
                .take(8)

            val outDir = File(context.cacheDir, "backups").apply { mkdirs() }
            val safeSlug = periodFilter.replace(Regex("[^0-9A-Za-z_-]"), "_")
            val pdfFile = File(outDir, "relatorio_financeiro_$safeSlug.pdf")

            val wroteViaSkia = tryWriteNativePdfDocument(
                pdfFile = pdfFile,
                reportTitle = reportTitle,
                totalIncCents = totalIncCents,
                totalExpCents = totalExpCents,
                netCents = netCents,
                incomeCount = incomes.size,
                expenseCount = expenses.size,
                byCategory = byCategory,
                expenses = expenses
            )
            if (!wroteViaSkia) {
                writeStandardPdf14Fallback(
                    pdfFile = pdfFile,
                    reportTitle = reportTitle,
                    totalIncCents = totalIncCents,
                    totalExpCents = totalExpCents,
                    netCents = netCents,
                    incomeCount = incomes.size,
                    expenseCount = expenses.size,
                    byCategory = byCategory,
                    expenses = expenses
                )
            }

            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
        } catch (e: Exception) {
            lastExportError = "${e::class.java.name}: ${e.message}"
            null
        }
    }

    internal var lastExportError: String? = null

    private fun tryWriteNativePdfDocument(
        pdfFile: File,
        reportTitle: String,
        totalIncCents: Long,
        totalExpCents: Long,
        netCents: Long,
        incomeCount: Int,
        expenseCount: Int,
        byCategory: List<Pair<String, Long>>,
        expenses: List<Expense>
    ): Boolean {
        val pdfDocument = PdfDocument()
        return try {
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = pdfDocument.startPage(pageInfo)
            val canvas: Canvas = page.canvas

            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#17151F")
                textSize = 20f
                isFakeBoldText = true
            }
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#5A546E")
                textSize = 11f
            }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#17151F")
                textSize = 12f
                isFakeBoldText = true
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#2A2636")
                textSize = 10.5f
            }
            val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#7654D6")
            }

            canvas.drawRect(0f, 0f, 595f, 8f, accentPaint)
            var y = 44f
            canvas.drawText("Cadê Minha Grana? 2.0 — $reportTitle", 36f, y, headerPaint)
            y += 18f
            canvas.drawText("Gerado em ${PtBrDateUtils.formatDateTime(System.currentTimeMillis())} • Valores em R$ (PT-BR)", 36f, y, subPaint)

            y += 28f
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F2EFFA") }
            canvas.drawRoundRect(36f, y, 559f, y + 66f, 10f, 10f, boxPaint)

            canvas.drawText("Receitas: ${MoneyFormatter.formatCents(totalIncCents)}", 52f, y + 26f, labelPaint)
            canvas.drawText("Despesas: ${MoneyFormatter.formatCents(totalExpCents)}", 230f, y + 26f, labelPaint)
            canvas.drawText("Resultado: ${MoneyFormatter.formatCents(netCents, showPlusSign = true)}", 405f, y + 26f, labelPaint)
            canvas.drawText("$incomeCount entradas • $expenseCount despesas registradas no período", 52f, y + 48f, subPaint)

            y += 92f
            canvas.drawText("Despesas por Categoria", 36f, y, labelPaint)
            y += 18f

            if (byCategory.isEmpty()) {
                canvas.drawText("Nenhuma despesa registrada neste período.", 36f, y, bodyPaint)
                y += 18f
            } else {
                for ((catName, cents) in byCategory) {
                    val pct = if (totalExpCents > 0L) ((cents * 100.0) / totalExpCents.toDouble()).toInt() else 0
                    canvas.drawText("• $catName", 42f, y, bodyPaint)
                    canvas.drawText("${MoneyFormatter.formatCents(cents)} ($pct%)", 410f, y, bodyPaint)
                    y += 16f
                }
            }

            y += 18f
            canvas.drawText("Principais Movimentações do Período", 36f, y, labelPaint)
            y += 18f

            for (exp in expenses.take(18)) {
                if (y > 790f) break
                val dateStr = PtBrDateUtils.formatDdMmYyyy(exp.date)
                val title = exp.description.take(36)
                canvas.drawText("$dateStr  •  $title", 42f, y, bodyPaint)
                canvas.drawText("- ${MoneyFormatter.formatCents(exp.effectiveCents)}", 430f, y, bodyPaint)
                y += 15f
            }

            canvas.drawText("Cadê Minha Grana? • Relatório Financeiro Local", 36f, 818f, subPaint)
            pdfDocument.finishPage(page)

            FileOutputStream(pdfFile).use { stream ->
                pdfDocument.writeTo(stream)
            }
            pdfFile.exists() && pdfFile.length() > 0L
        } catch (_: Exception) {
            false
        } finally {
            runCatching { pdfDocument.close() }
        }
    }

    private fun writeStandardPdf14Fallback(
        pdfFile: File,
        reportTitle: String,
        totalIncCents: Long,
        totalExpCents: Long,
        netCents: Long,
        incomeCount: Int,
        expenseCount: Int,
        byCategory: List<Pair<String, Long>>,
        expenses: List<Expense>
    ) {
        fun pdfEsc(raw: String): String {
            return raw
                .replace("—", "-")
                .replace("•", "-")
                .replace("\\", "\\\\")
                .replace("(", "\\(")
                .replace(")", "\\)")
        }

        val streamBuilder = StringBuilder()
        streamBuilder.append("BT\n")
        streamBuilder.append("/F2 16 Tf 36 792 Td (${pdfEsc("Cadê Minha Grana? 2.0 - $reportTitle")}) Tj\n")
        streamBuilder.append("/F1 10 Tf 0 -18 Td (${pdfEsc("Gerado em ${PtBrDateUtils.formatDateTime(System.currentTimeMillis())} - Valores em R$ (PT-BR)")}) Tj\n")
        streamBuilder.append("/F2 11 Tf 0 -24 Td (${pdfEsc("Receitas: ${MoneyFormatter.formatCents(totalIncCents)}   |   Despesas: ${MoneyFormatter.formatCents(totalExpCents)}   |   Resultado: ${MoneyFormatter.formatCents(netCents, showPlusSign = true)}")}) Tj\n")
        streamBuilder.append("/F1 10 Tf 0 -16 Td (${pdfEsc("$incomeCount entradas e $expenseCount despesas registradas no período")}) Tj\n")
        streamBuilder.append("/F2 12 Tf 0 -26 Td (${pdfEsc("Despesas por Categoria")}) Tj\n")

        if (byCategory.isEmpty()) {
            streamBuilder.append("/F1 10 Tf 0 -16 Td (Nenhuma despesa registrada neste periodo.) Tj\n")
        } else {
            for ((catName, cents) in byCategory) {
                val pct = if (totalExpCents > 0L) ((cents * 100.0) / totalExpCents.toDouble()).toInt() else 0
                streamBuilder.append("/F1 10 Tf 0 -15 Td (${pdfEsc("- $catName: ${MoneyFormatter.formatCents(cents)} ($pct%)")}) Tj\n")
            }
        }

        streamBuilder.append("/F2 12 Tf 0 -24 Td (${pdfEsc("Principais Movimentações do Período")}) Tj\n")
        for (exp in expenses.take(16)) {
            val line = "${PtBrDateUtils.formatDdMmYyyy(exp.date)} - ${exp.description.take(36)}: - ${MoneyFormatter.formatCents(exp.effectiveCents)}"
            streamBuilder.append("/F1 10 Tf 0 -14 Td (${pdfEsc(line)}) Tj\n")
        }
        streamBuilder.append("ET\n")

        val streamBytes = streamBuilder.toString().toByteArray(Charsets.ISO_8859_1)
        val out = java.io.ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))

        writeAscii("%PDF-1.4\n")
        val offsets = IntArray(7)

        offsets[1] = out.size()
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        offsets[2] = out.size()
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")

        offsets[3] = out.size()
        writeAscii("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R /F2 5 0 R >> >> /Contents 6 0 R >>\nendobj\n")

        offsets[4] = out.size()
        writeAscii("4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")

        offsets[5] = out.size()
        writeAscii("5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>\nendobj\n")

        offsets[6] = out.size()
        writeAscii("6 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n")
        out.write(streamBytes)
        writeAscii("endstream\nendobj\n")

        val xrefStart = out.size()
        writeAscii("xref\n0 7\n0000000000 65535 f \n")
        for (i in 1..6) {
            writeAscii(String.format(java.util.Locale.US, "%010d 00000 n \n", offsets[i]))
        }
        writeAscii("trailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")

        FileOutputStream(pdfFile).use { fos ->
            fos.write(out.toByteArray())
            fos.flush()
        }
    }

    /**
     * Generates a high-resolution (1080px wide), mobile-vertical PNG Financial Report (Monthly or Annual)
     * with PT-BR currency formatting, summary cards, Income vs Expense comparison bars, category breakdown bars,
     * and top transactions, returning a FileProvider Uri ready for instant mobile sharing.
     */
    suspend fun createPngFinancialReportUri(
        periodFilter: String, // "YYYY-MM" for monthly or "YYYY" for annual
        reportTitle: String
    ): Uri? = withContext(Dispatchers.IO) {
        cleanupStaleExportCache(context)
        var bitmap: Bitmap? = null
        try {
            val allExpenses = database.expenseDao().getAllExpenses().first()
            val allIncomes = database.incomeDao().getAllIncomes().first()
            val categoriesById = database.categoryDao().getAllCategories().first().associateBy { it.id }

            val expenses = allExpenses.filter { it.month.startsWith(periodFilter) }.sortedByDescending { it.date }
            val incomes = allIncomes.filter { it.month.startsWith(periodFilter) }.sortedByDescending { it.date }

            val totalIncCents = incomes.sumOf { it.effectiveCents }
            val totalExpCents = expenses.sumOf { it.effectiveCents }
            val netCents = totalIncCents - totalExpCents
            val savingsPct = if (totalIncCents > 0L) {
                (((netCents.toDouble()) / totalIncCents.toDouble()) * 100.0).roundToInt()
            } else 0

            val byCategory = expenses.groupBy { it.categoryId }
                .map { (catId, list) ->
                    val cat = categoriesById[catId]
                    Triple(
                        cat?.name ?: "Outros",
                        cat?.color ?: "#7654D6",
                        list.sumOf { it.effectiveCents }
                    )
                }
                .sortedByDescending { it.third }
                .take(7)

            val topExpenses = expenses.take(8)

            val width = 1080
            val catSectionRows = max(1, byCategory.size)
            val txSectionRows = max(1, topExpenses.size)
            val dynamicHeight = 960 + (catSectionRows * 92) + (txSectionRows * 74) + 140

            val bmp = Bitmap.createBitmap(width, dynamicHeight, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            val canvas = Canvas(bmp)

            // Background
            canvas.drawColor(Color.parseColor("#F7F5FC"))

            // Top executive header banner
            val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1D192B") }
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), 270f), 0f, 0f, bannerPaint)
            val accentStripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#7654D6") }
            canvas.drawRect(0f, 0f, width.toFloat(), 14f, accentStripePaint)

            val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D0BCFF")
                textSize = 28f
                isFakeBoldText = true
            }
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 44f
                isFakeBoldText = true
            }
            val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#CAC4D0")
                textSize = 24f
            }

            canvas.drawText("CADÊ MINHA GRANA? 2.0", 56f, 84f, brandPaint)
            canvas.drawText(ellipsizeText(reportTitle, titlePaint, width - 112f), 56f, 152f, titlePaint)
            canvas.drawText(
                "Emitido em ${PtBrDateUtils.formatDateTime(System.currentTimeMillis())} • ${incomes.size} receitas • ${expenses.size} despesas",
                56f,
                206f,
                metaPaint
            )

            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#E5E0F2")
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            val sectionTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1D192B")
                textSize = 32f
                isFakeBoldText = true
            }
            val cardLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#5A546E")
                textSize = 24f
                isFakeBoldText = true
            }
            val bodyBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1D192B")
                textSize = 26f
                isFakeBoldText = true
            }
            val bodyMutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#5A546E")
                textSize = 23f
            }

            // 1. Net Balance Hero Card + Income/Expense Cards
            var y = 304f
            val heroRect = RectF(48f, y, width - 48f, y + 184f)
            canvas.drawRoundRect(heroRect, 32f, 32f, cardPaint)
            canvas.drawRoundRect(heroRect, 32f, 32f, borderPaint)

            canvas.drawText("SALDO LÍQUIDO DO PERÍODO", 84f, y + 56f, cardLabelPaint)
            val netValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (netCents >= 0L) Color.parseColor("#118D57") else Color.parseColor("#D9383A")
                textSize = 54f
                isFakeBoldText = true
            }
            canvas.drawText(
                ellipsizeText(MoneyFormatter.formatCents(netCents, showPlusSign = netCents > 0L), netValuePaint, width - 380f),
                84f,
                y + 132f,
                netValuePaint
            )
            if (totalIncCents > 0L) {
                val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (savingsPct >= 0) Color.parseColor("#E3F7EC") else Color.parseColor("#FDE8E8")
                }
                val badgeFg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (savingsPct >= 0) Color.parseColor("#118D57") else Color.parseColor("#D9383A")
                    textSize = 24f
                    isFakeBoldText = true
                    textAlign = Paint.Align.RIGHT
                }
                val pillRect = RectF(width - 330f, y + 84f, width - 80f, y + 144f)
                canvas.drawRoundRect(pillRect, 30f, 30f, badgeBg)
                canvas.drawText("Economia: $savingsPct%", width - 104f, y + 123f, badgeFg)
            }

            y += 208f
            val halfCardW = (width - 96f - 24f) / 2f
            val incRect = RectF(48f, y, 48f + halfCardW, y + 150f)
            val expRect = RectF(48f + halfCardW + 24f, y, width - 48f, y + 150f)
            canvas.drawRoundRect(incRect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(incRect, 28f, 28f, borderPaint)
            canvas.drawRoundRect(expRect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(expRect, 28f, 28f, borderPaint)

            val incValPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#118D57")
                textSize = 36f
                isFakeBoldText = true
            }
            val expValPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D9383A")
                textSize = 36f
                isFakeBoldText = true
            }
            canvas.drawText("Receitas", incRect.left + 32f, incRect.top + 52f, cardLabelPaint)
            canvas.drawText(
                ellipsizeText(MoneyFormatter.formatCents(totalIncCents), incValPaint, halfCardW - 64f),
                incRect.left + 32f,
                incRect.top + 112f,
                incValPaint
            )
            canvas.drawText("Despesas", expRect.left + 32f, expRect.top + 52f, cardLabelPaint)
            canvas.drawText(
                ellipsizeText(MoneyFormatter.formatCents(totalExpCents), expValPaint, halfCardW - 64f),
                expRect.left + 32f,
                expRect.top + 112f,
                expValPaint
            )

            // 2. Visual Comparison Bar (Receitas vs Despesas)
            y += 178f
            val compRect = RectF(48f, y, width - 48f, y + 210f)
            canvas.drawRoundRect(compRect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(compRect, 28f, 28f, borderPaint)
            canvas.drawText("Comparativo Visual (Receitas x Despesas)", 80f, y + 54f, sectionTitlePaint)

            val maxFlow = max(1L, max(totalIncCents, totalExpCents))
            val barTrackLeft = 240f
            val barTrackRight = width - 84f
            val barTrackWidth = barTrackRight - barTrackLeft
            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EFEBF7") }
            val greenBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#118D57") }
            val redBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D9383A") }

            canvas.drawText("Entradas", 80f, y + 114f, bodyMutedPaint)
            canvas.drawRoundRect(RectF(barTrackLeft, y + 90f, barTrackRight, y + 120f), 15f, 15f, trackPaint)
            val incFill = ((totalIncCents.toFloat() / maxFlow.toFloat()) * barTrackWidth).coerceIn(0f, barTrackWidth)
            if (incFill > 2f) {
                canvas.drawRoundRect(RectF(barTrackLeft, y + 90f, barTrackLeft + incFill, y + 120f), 15f, 15f, greenBarPaint)
            }

            canvas.drawText("Saídas", 80f, y + 170f, bodyMutedPaint)
            canvas.drawRoundRect(RectF(barTrackLeft, y + 146f, barTrackRight, y + 176f), 15f, 15f, trackPaint)
            val expFill = ((totalExpCents.toFloat() / maxFlow.toFloat()) * barTrackWidth).coerceIn(0f, barTrackWidth)
            if (expFill > 2f) {
                canvas.drawRoundRect(RectF(barTrackLeft, y + 146f, barTrackLeft + expFill, y + 176f), 15f, 15f, redBarPaint)
            }

            // 3. Despesas por Categoria (Horizontal Bars)
            y += 238f
            val catCardHeight = 96f + (catSectionRows * 92f)
            val catRect = RectF(48f, y, width - 48f, y + catCardHeight)
            canvas.drawRoundRect(catRect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(catRect, 28f, 28f, borderPaint)
            canvas.drawText("Despesas por Categoria", 80f, y + 56f, sectionTitlePaint)

            var catY = y + 106f
            val rightAlignedPaint = Paint(bodyBoldPaint).apply { textAlign = Paint.Align.RIGHT }
            if (byCategory.isEmpty()) {
                canvas.drawText("Nenhuma despesa registrada neste período.", 80f, catY + 18f, bodyMutedPaint)
            } else {
                for ((catName, colorHex, cents) in byCategory) {
                    val share = if (totalExpCents > 0L) (cents.toFloat() / totalExpCents.toFloat()).coerceIn(0f, 1f) else 0f
                    val pct = (share * 100f).roundToInt()
                    val valueStr = "${MoneyFormatter.formatCents(cents)} ($pct%)"
                    val valueWidth = rightAlignedPaint.measureText(valueStr)

                    canvas.drawText(
                        ellipsizeText(catName, bodyBoldPaint, (width - 180f - valueWidth).coerceAtLeast(220f)),
                        80f,
                        catY,
                        bodyBoldPaint
                    )
                    canvas.drawText(valueStr, width - 80f, catY, rightAlignedPaint)

                    val barTop = catY + 16f
                    val fullW = width - 160f
                    canvas.drawRoundRect(RectF(80f, barTop, 80f + fullW, barTop + 20f), 10f, 10f, trackPaint)
                    val catPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = parseSafeColor(colorHex) }
                    val fillW = (share * fullW).coerceAtLeast(if (cents > 0L) 16f else 0f)
                    if (fillW > 0f) {
                        canvas.drawRoundRect(RectF(80f, barTop, 80f + fillW, barTop + 20f), 10f, 10f, catPaint)
                    }
                    catY += 92f
                }
            }

            // 4. Principais Movimentações do Período
            y += catCardHeight + 28f
            val txCardHeight = 96f + (txSectionRows * 74f)
            val txRect = RectF(48f, y, width - 48f, y + txCardHeight)
            canvas.drawRoundRect(txRect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(txRect, 28f, 28f, borderPaint)
            canvas.drawText("Principais Despesas do Período", 80f, y + 56f, sectionTitlePaint)

            var txY = y + 112f
            val txRightPaint = Paint(bodyBoldPaint).apply {
                color = Color.parseColor("#D9383A")
                textAlign = Paint.Align.RIGHT
            }
            if (topExpenses.isEmpty()) {
                canvas.drawText("Sem despesas lançadas no período selecionado.", 80f, txY, bodyMutedPaint)
            } else {
                for (exp in topExpenses) {
                    val valText = "- ${MoneyFormatter.formatCents(exp.effectiveCents)}"
                    val valW = txRightPaint.measureText(valText)
                    val leftLabel = "${PtBrDateUtils.formatDdMmYyyy(exp.date)}  •  ${exp.description}"
                    canvas.drawText(
                        ellipsizeText(leftLabel, bodyMutedPaint, (width - 190f - valW).coerceAtLeast(240f)),
                        80f,
                        txY,
                        bodyMutedPaint
                    )
                    canvas.drawText(valText, width - 80f, txY, txRightPaint)
                    txY += 74f
                }
            }

            // Footer
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#7A738E")
                textSize = 22f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(
                "Cadê Minha Grana? 2.0 • Relatório Financeiro Offline-First",
                width / 2f,
                dynamicHeight - 36f,
                footerPaint
            )

            val outDir = File(context.cacheDir, "backups").apply { mkdirs() }
            val safeSlug = periodFilter.replace(Regex("[^0-9A-Za-z_-]"), "_")
            val pngFile = File(outDir, "relatorio_financeiro_$safeSlug.png")
            FileOutputStream(pngFile).use { stream ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, stream)
                stream.flush()
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pngFile)
        } catch (_: Exception) {
            null
        } finally {
            bitmap?.recycle()
        }
    }

    private fun ellipsizeText(text: String, paint: Paint, maxWidthPx: Float): String {
        if (paint.measureText(text) <= maxWidthPx) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidthPx) {
            end--
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }

    private fun parseSafeColor(hex: String): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            Color.parseColor("#7654D6")
        }
    }

    private fun csvEscape(raw: String): String {
        val escaped = raw.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    internal fun parseCsvLine(line: String): List<String> = CsvImportAnalyzer.parseCsvLine(line)
}
