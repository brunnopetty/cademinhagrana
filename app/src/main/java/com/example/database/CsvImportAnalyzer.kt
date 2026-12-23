package com.example.database

import androidx.room.withTransaction
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.domain.PtBrLocale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

enum class CsvDuplicateReason(val labelPtBr: String) {
    ORIGIN_ID_MATCH("Mesmo identificador de origem"),
    CONTENT_HASH_MATCH("Registro idêntico já importado"),
    SIMILAR_EXISTING_TRANSACTION("Mesma descrição, valor, data e pagamento")
}

sealed class CsvParsedRecord {
    abstract val rowNumber: Int
    abstract val description: String
    abstract val amountCents: Long
    abstract val dateMillis: Long
    abstract val month: String
    abstract val paymentLabel: String
    abstract val originId: String?
    abstract val importContentHash: String
    abstract val duplicateReason: CsvDuplicateReason?

    val isDuplicateCandidate: Boolean
        get() = duplicateReason != null

    data class ExpenseRow(
        override val rowNumber: Int,
        val expense: Expense,
        override val paymentLabel: String,
        override val duplicateReason: CsvDuplicateReason?
    ) : CsvParsedRecord() {
        override val description: String get() = expense.description
        override val amountCents: Long get() = expense.effectiveCents
        override val dateMillis: Long get() = expense.date
        override val month: String get() = expense.month
        override val originId: String? get() = expense.originId
        override val importContentHash: String get() = expense.importContentHash.orEmpty()
    }

    data class IncomeRow(
        override val rowNumber: Int,
        val income: Income,
        override val paymentLabel: String,
        override val duplicateReason: CsvDuplicateReason?
    ) : CsvParsedRecord() {
        override val description: String get() = income.description
        override val amountCents: Long get() = income.effectiveCents
        override val dateMillis: Long get() = income.date
        override val month: String get() = income.month
        override val originId: String? get() = income.originId
        override val importContentHash: String get() = income.importContentHash.orEmpty()
    }
}

data class CsvInvalidRow(
    val rowNumber: Int,
    val rawLine: String,
    val errorMessage: String
)

data class CsvImportAnalysis(
    val allRecords: List<CsvParsedRecord>,
    val uniqueRecords: List<CsvParsedRecord>,
    val duplicateCandidates: List<CsvParsedRecord>,
    val invalidRows: List<CsvInvalidRow> = emptyList()
) {
    val totalParsedCount: Int get() = allRecords.size
    val hasDuplicates: Boolean get() = duplicateCandidates.isNotEmpty()
    val hasInvalidRows: Boolean get() = invalidRows.isNotEmpty()
}

data class CsvImportCommitResult(
    val importedCount: Int,
    val skippedDuplicatesCount: Int
)

/**
 * Safe, deterministic CSV import analyzer & deduplicator.
 * - Uses originId (when available), SHA-256 content hash with within-file occurrence index
 *   (so two legitimate identical purchases in the same CSV file remain distinct on first import
 *   yet are both detected on re-import), and composite transaction matching.
 * - Never deletes existing database rows and never assigns fallback credit cards when card is absent.
 */
class CsvImportAnalyzer(
    private val database: AppDatabase
) {

    suspend fun analyze(inputStream: InputStream): CsvImportAnalysis = withContext(Dispatchers.IO) {
        val categories = database.categoryDao().getAllCategories().first()
        val categoriesById = categories.associateBy { it.id }
        val creditCards = database.creditCardDao().getAllCreditCards().first()
        val existingExpenses = database.expenseDao().getAllExpenses().first()
        val existingIncomes = database.incomeDao().getAllIncomes().first()

        val existingExpenseOriginIds = buildSet {
            existingExpenses.forEach { exp ->
                add(exp.syncUuid)
                exp.originId?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
        val existingIncomeOriginIds = buildSet {
            existingIncomes.forEach { inc ->
                add(inc.syncUuid)
                inc.originId?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }

        val existingExpenseHashes = existingExpenses.mapNotNull { it.importContentHash?.takeIf { h -> h.isNotBlank() } }.toSet()
        val existingIncomeHashes = existingIncomes.mapNotNull { it.importContentHash?.takeIf { h -> h.isNotBlank() } }.toSet()

        val existingExpenseSignatureCounts = existingExpenses
            .groupingBy { exp ->
                buildBaseSignature(
                    recordType = "DESPESA",
                    description = exp.description,
                    amountCents = exp.effectiveCents,
                    dateMillis = exp.date,
                    paymentMethod = exp.paymentMethod,
                    cardName = exp.creditCardName,
                    currentInstallment = exp.currentInstallment,
                    totalInstallments = exp.totalInstallments,
                    isRecurring = exp.isRecurring
                )
            }
            .eachCount()

        val existingIncomeSignatureCounts = existingIncomes
            .groupingBy { inc ->
                buildBaseSignature(
                    recordType = "RECEITA",
                    description = inc.description,
                    amountCents = inc.effectiveCents,
                    dateMillis = inc.date,
                    paymentMethod = "receita",
                    cardName = null,
                    currentInstallment = null,
                    totalInstallments = null,
                    isRecurring = inc.isRecurring
                )
            }
            .eachCount()

        val fileOccurrenceCounter = mutableMapOf<String, Int>()
        val parsedList = mutableListOf<CsvParsedRecord>()
        val invalidRowsList = mutableListOf<CsvInvalidRow>()

        inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val header = reader.readLine() ?: return@withContext CsvImportAnalysis(emptyList(), emptyList(), emptyList(), emptyList())
            val isV2Format = header.contains("VALOR_CENTAVOS", ignoreCase = true)

            var rowNumber = 1
            var line = reader.readLine()
            while (line != null) {
                rowNumber++
                if (line.isNotBlank()) {
                    val cols = parseCsvLine(line)
                    if (isV2Format) {
                        if (cols.size >= 15) {
                            val tipo = cols[0].trim().uppercase(PtBrLocale)
                            val desc = cols[1].trim()
                            val invoice = cols[2].trim().ifEmpty { null }
                            val rawCentsCol = cols.getOrNull(4)?.trim().orEmpty()
                            val rawValorCol = cols.getOrNull(3)?.trim().orEmpty()
                            val cents = if (rawCentsCol.isNotEmpty()) {
                                rawCentsCol.toLongOrNull()
                            } else {
                                MoneyFormatter.parseFlexibleToCents(rawValorCol)
                            }

                            if (cents == null || cents < 0L) {
                                invalidRowsList.add(
                                    CsvInvalidRow(
                                        rowNumber = rowNumber,
                                        rawLine = line,
                                        errorMessage = "Valor monetário inválido ou com frações de centavo: '$rawValorCol'"
                                    )
                                )
                                line = reader.readLine()
                                continue
                            }
                            val rawCatId = cols[5].trim().toLongOrNull() ?: 1L
                            val catName = cols[6].trim()
                            val method = cols[7].trim().ifEmpty { "pix_debit" }
                            val rawCardName = cols[8].trim().ifEmpty { null }
                            val timestamp = cols[10].trim().toLongOrNull()
                                ?: PtBrDateUtils.parseDdMmYyyy(cols[9].trim())
                                ?: System.currentTimeMillis()
                            val month = cols[11].trim().ifEmpty { PtBrDateUtils.currentYearMonth(timestamp) }
                            val currInst = cols[12].trim().toIntOrNull()
                            val totalInst = cols[13].trim().toIntOrNull()
                            val isRec = cols[14].trim().toBoolean()
                            val splitPerson = cols.getOrNull(15)?.trim()?.ifEmpty { null }
                            val notes = cols.getOrNull(16)?.trim()?.ifEmpty { null }
                            val csvOriginId = cols.getOrNull(17)?.trim()?.ifEmpty { null }

                            if (tipo == "DESPESA") {
                                val matchedCard = if (method == "credit_card" && rawCardName != null) {
                                    creditCards.find { it.name.equals(rawCardName, ignoreCase = true) }
                                } else null
                                val resolvedCatId = resolveExpenseCategoryId(rawCatId, catName, categories, categoriesById)
                                val baseSig = buildBaseSignature(
                                    recordType = "DESPESA",
                                    description = desc,
                                    amountCents = cents,
                                    dateMillis = timestamp,
                                    paymentMethod = method,
                                    cardName = matchedCard?.name ?: rawCardName,
                                    currentInstallment = currInst,
                                    totalInstallments = totalInst,
                                    isRecurring = isRec
                                )
                                val occurrenceIndex = (fileOccurrenceCounter[baseSig] ?: 0) + 1
                                fileOccurrenceCounter[baseSig] = occurrenceIndex
                                val contentHash = sha256Hex("$baseSig|ord=$occurrenceIndex")

                                val dupReason = when {
                                    csvOriginId != null && existingExpenseOriginIds.contains(csvOriginId) ->
                                        CsvDuplicateReason.ORIGIN_ID_MATCH
                                    existingExpenseHashes.contains(contentHash) ->
                                        CsvDuplicateReason.CONTENT_HASH_MATCH
                                    occurrenceIndex <= (existingExpenseSignatureCounts[baseSig] ?: 0) ->
                                        CsvDuplicateReason.SIMILAR_EXISTING_TRANSACTION
                                    else -> null
                                }

                                val expense = Expense(
                                    description = desc,
                                    invoiceName = invoice,
                                    amount = MoneyFormatter.centsToDouble(cents),
                                    amountCents = cents,
                                    categoryId = resolvedCatId,
                                    paymentMethod = method,
                                    creditCardId = matchedCard?.id,
                                    creditCardName = matchedCard?.name ?: rawCardName,
                                    date = timestamp,
                                    month = month,
                                    isInstallment = totalInst != null && totalInst > 1,
                                    currentInstallment = currInst,
                                    totalInstallments = totalInst,
                                    isRecurring = isRec,
                                    splitWithPerson = splitPerson,
                                    notes = notes,
                                    originId = csvOriginId,
                                    importContentHash = contentHash
                                )
                                val payLabel = if (method == "credit_card") {
                                    rawCardName?.let { "Crédito • $it" } ?: "Crédito"
                                } else method
                                parsedList.add(CsvParsedRecord.ExpenseRow(rowNumber, expense, payLabel, dupReason))
                            } else if (tipo == "RECEITA") {
                                val baseSig = buildBaseSignature(
                                    recordType = "RECEITA",
                                    description = desc,
                                    amountCents = cents,
                                    dateMillis = timestamp,
                                    paymentMethod = "receita",
                                    cardName = null,
                                    currentInstallment = null,
                                    totalInstallments = null,
                                    isRecurring = isRec
                                )
                                val occurrenceIndex = (fileOccurrenceCounter[baseSig] ?: 0) + 1
                                fileOccurrenceCounter[baseSig] = occurrenceIndex
                                val contentHash = sha256Hex("$baseSig|ord=$occurrenceIndex")

                                val dupReason = when {
                                    csvOriginId != null && existingIncomeOriginIds.contains(csvOriginId) ->
                                        CsvDuplicateReason.ORIGIN_ID_MATCH
                                    existingIncomeHashes.contains(contentHash) ->
                                        CsvDuplicateReason.CONTENT_HASH_MATCH
                                    occurrenceIndex <= (existingIncomeSignatureCounts[baseSig] ?: 0) ->
                                        CsvDuplicateReason.SIMILAR_EXISTING_TRANSACTION
                                    else -> null
                                }

                                val income = Income(
                                    description = desc,
                                    amount = MoneyFormatter.centsToDouble(cents),
                                    amountCents = cents,
                                    date = timestamp,
                                    month = month,
                                    category = catName.ifEmpty { "other" },
                                    categoryId = rawCatId.takeIf { it > 0L && categoriesById.containsKey(it) },
                                    frequency = if (isRec) "monthly" else "once",
                                    isRecurring = isRec,
                                    notes = notes,
                                    originId = csvOriginId,
                                    importContentHash = contentHash
                                )
                                parsedList.add(CsvParsedRecord.IncomeRow(rowNumber, income, "Receita", dupReason))
                            }
                        } else {
                            invalidRowsList.add(
                                CsvInvalidRow(
                                    rowNumber = rowNumber,
                                    rawLine = line,
                                    errorMessage = "Linha CSV v2 com número insuficiente de colunas (${cols.size} de no mínimo 15)"
                                )
                            )
                        }
                    } else {
                        if (cols.size >= 8) {
                            val rawValorCol = cols.getOrNull(3)?.trim().orEmpty()
                            val cents = MoneyFormatter.parseFlexibleToCents(rawValorCol)

                            if (cents == null || cents < 0L) {
                                invalidRowsList.add(
                                    CsvInvalidRow(
                                        rowNumber = rowNumber,
                                        rawLine = line,
                                        errorMessage = "Valor monetário inválido ou com frações de centavo: '$rawValorCol'"
                                    )
                                )
                                line = reader.readLine()
                                continue
                            }

                            val tipo = cols[0].trim().uppercase(PtBrLocale)
                            val desc = cols[1].trim()
                            val invoice = cols[2].trim().ifEmpty { null }
                            val rawCatId = cols[4].trim().toLongOrNull() ?: 1L
                            val methodOrCat = cols[5].trim()
                            val date = cols[6].trim().toLongOrNull() ?: System.currentTimeMillis()
                            val month = cols[7].trim().ifEmpty { PtBrDateUtils.currentYearMonth(date) }
                            val isInst = cols.getOrNull(8)?.trim()?.toBoolean() ?: false
                            val isRec = cols.getOrNull(9)?.trim()?.toBoolean() ?: false

                            if (tipo == "DESPESA") {
                                val method = methodOrCat.ifEmpty { "pix_debit" }
                                val resolvedCatId = resolveExpenseCategoryId(rawCatId, "", categories, categoriesById)
                                val baseSig = buildBaseSignature(
                                    recordType = "DESPESA",
                                    description = desc,
                                    amountCents = cents,
                                    dateMillis = date,
                                    paymentMethod = method,
                                    cardName = null,
                                    currentInstallment = null,
                                    totalInstallments = null,
                                    isRecurring = isRec
                                )
                                val occurrenceIndex = (fileOccurrenceCounter[baseSig] ?: 0) + 1
                                fileOccurrenceCounter[baseSig] = occurrenceIndex
                                val contentHash = sha256Hex("$baseSig|ord=$occurrenceIndex")

                                val dupReason = when {
                                    existingExpenseHashes.contains(contentHash) ->
                                        CsvDuplicateReason.CONTENT_HASH_MATCH
                                    occurrenceIndex <= (existingExpenseSignatureCounts[baseSig] ?: 0) ->
                                        CsvDuplicateReason.SIMILAR_EXISTING_TRANSACTION
                                    else -> null
                                }

                                val expense = Expense(
                                    description = desc,
                                    invoiceName = invoice,
                                    amount = MoneyFormatter.centsToDouble(cents),
                                    amountCents = cents,
                                    categoryId = resolvedCatId,
                                    paymentMethod = method,
                                    date = date,
                                    month = month,
                                    isInstallment = isInst,
                                    isRecurring = isRec,
                                    importContentHash = contentHash
                                )
                                parsedList.add(CsvParsedRecord.ExpenseRow(rowNumber, expense, method, dupReason))
                            } else if (tipo == "RECEITA") {
                                val baseSig = buildBaseSignature(
                                    recordType = "RECEITA",
                                    description = desc,
                                    amountCents = cents,
                                    dateMillis = date,
                                    paymentMethod = "receita",
                                    cardName = null,
                                    currentInstallment = null,
                                    totalInstallments = null,
                                    isRecurring = isRec
                                )
                                val occurrenceIndex = (fileOccurrenceCounter[baseSig] ?: 0) + 1
                                fileOccurrenceCounter[baseSig] = occurrenceIndex
                                val contentHash = sha256Hex("$baseSig|ord=$occurrenceIndex")

                                val dupReason = when {
                                    existingIncomeHashes.contains(contentHash) ->
                                        CsvDuplicateReason.CONTENT_HASH_MATCH
                                    occurrenceIndex <= (existingIncomeSignatureCounts[baseSig] ?: 0) ->
                                        CsvDuplicateReason.SIMILAR_EXISTING_TRANSACTION
                                    else -> null
                                }

                                val income = Income(
                                    description = desc,
                                    amount = MoneyFormatter.centsToDouble(cents),
                                    amountCents = cents,
                                    date = date,
                                    month = month,
                                    category = methodOrCat.ifEmpty { "other" },
                                    frequency = if (isRec) "monthly" else "once",
                                    isRecurring = isRec,
                                    notes = null,
                                    importContentHash = contentHash
                                )
                                parsedList.add(CsvParsedRecord.IncomeRow(rowNumber, income, "Receita", dupReason))
                            }
                        } else {
                            invalidRowsList.add(
                                CsvInvalidRow(
                                    rowNumber = rowNumber,
                                    rawLine = line,
                                    errorMessage = "Linha CSV v1 com número insuficiente de colunas (${cols.size} de no mínimo 8)"
                                )
                            )
                        }
                    }
                }
                line = reader.readLine()
            }
        }

        CsvImportAnalysis(
            allRecords = parsedList,
            uniqueRecords = parsedList.filter { !it.isDuplicateCandidate },
            duplicateCandidates = parsedList.filter { it.isDuplicateCandidate },
            invalidRows = invalidRowsList
        )
    }

    suspend fun commit(
        analysis: CsvImportAnalysis,
        importDuplicates: Boolean = false,
        selectedDuplicateRowNumbers: Set<Int> = emptySet()
    ): CsvImportCommitResult = withContext(Dispatchers.IO) {
        val recordsToInsert = buildList {
            addAll(analysis.uniqueRecords)
            if (importDuplicates) {
                addAll(analysis.duplicateCandidates)
            } else if (selectedDuplicateRowNumbers.isNotEmpty()) {
                addAll(analysis.duplicateCandidates.filter { selectedDuplicateRowNumbers.contains(it.rowNumber) })
            }
        }

        val skippedCount = analysis.allRecords.size - recordsToInsert.size

        database.withTransaction {
            val syncTracker = SyncRevisionTracker(database)
            val categoriesById = database.categoryDao().getAllCategories().first().associateBy { it.id }
            val cardsById = database.creditCardDao().getAllCreditCards().first().associateBy { it.id }
            for (record in recordsToInsert) {
                when (record) {
                    is CsvParsedRecord.ExpenseRow -> {
                        val newId = database.expenseDao().insertExpense(record.expense)
                        val saved = record.expense.copy(id = newId)
                        val catRef = categoriesById[saved.categoryId]?.let { c ->
                            if (CanonicalEntityHasher.isAuthoritativeSyncUuid(c.syncUuid)) c.syncUuid
                            else "cat:${c.type.lowercase()}:${c.name.lowercase()}"
                        }
                        val cardRef = saved.creditCardId?.let { cid ->
                            cardsById[cid]?.let { k ->
                                if (CanonicalEntityHasher.isAuthoritativeSyncUuid(k.syncUuid)) k.syncUuid
                                else k.name.lowercase()
                            }
                        } ?: saved.creditCardName?.lowercase()
                        syncTracker.recordCreationInTransaction(
                            entityType = SyncEntityType.EXPENSE,
                            syncUuid = saved.syncUuid,
                            contentHash = CanonicalEntityHasher.hashExpense(saved, catRef, cardRef, null, null)
                        )
                    }
                    is CsvParsedRecord.IncomeRow -> {
                        val newId = database.incomeDao().insertIncome(record.income)
                        val saved = record.income.copy(id = newId)
                        val catRef = saved.categoryId?.let { categoriesById[it]?.syncUuid }
                        syncTracker.recordCreationInTransaction(
                            entityType = SyncEntityType.INCOME,
                            syncUuid = saved.syncUuid,
                            contentHash = CanonicalEntityHasher.hashIncome(saved, catRef, null)
                        )
                    }
                }
            }
        }

        CsvImportCommitResult(
            importedCount = recordsToInsert.size,
            skippedDuplicatesCount = skippedCount
        )
    }

    private fun resolveExpenseCategoryId(
        rawCatId: Long,
        catName: String,
        categories: List<Category>,
        categoriesById: Map<Long, Category>
    ): Long {
        if (catName.isNotBlank()) {
            categories.find { it.type == "expense" && it.name.equals(catName, ignoreCase = true) }?.let {
                return it.id
            }
        }
        if (categoriesById[rawCatId]?.type == "expense") {
            return rawCatId
        }
        return categories.firstOrNull { it.type == "expense" }?.id ?: rawCatId.coerceAtLeast(1L)
    }

    companion object {
        fun normalizeDescription(raw: String): String {
            return raw.trim()
                .lowercase(PtBrLocale)
                .replace(Regex("\\s+"), " ")
        }

        fun buildBaseSignature(
            recordType: String,
            description: String,
            amountCents: Long,
            dateMillis: Long,
            paymentMethod: String,
            cardName: String?,
            currentInstallment: Int?,
            totalInstallments: Int?,
            isRecurring: Boolean
        ): String {
            val normDesc = normalizeDescription(description)
            val dayKey = PtBrDateUtils.formatDdMmYyyy(dateMillis)
            val normMethod = paymentMethod.trim().lowercase(PtBrLocale)
            val normCard = cardName?.trim()?.lowercase(PtBrLocale).orEmpty()
            return buildString {
                append(recordType.uppercase(PtBrLocale)).append('|')
                append(normDesc).append('|')
                append(amountCents).append('|')
                append(dayKey).append('|')
                append(normMethod).append('|')
                append(normCard).append('|')
                append(currentInstallment ?: 0).append('/')
                append(totalInstallments ?: 0).append('|')
                append(isRecurring)
            }
        }

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            val hex = StringBuilder(digest.size * 2)
            for (b in digest) {
                hex.append(String.format("%02x", b))
            }
            return hex.toString()
        }

        internal fun parseCsvLine(line: String): List<String> {
            val result = mutableListOf<String>()
            val sb = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '"' -> {
                        if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                            sb.append('"')
                            i++
                        } else {
                            inQuotes = !inQuotes
                        }
                    }
                    c == ',' && !inQuotes -> {
                        result.add(sb.toString())
                        sb.setLength(0)
                    }
                    else -> sb.append(c)
                }
                i++
            }
            result.add(sb.toString())
            return result
        }
    }
}
