package com.example.database

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.security.AppSecurityManager
import com.example.utils.CrashDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class BackupFormat(val extension: String, val mimeType: String, val label: String) {
    JSON("json", "application/json", "JSON (.json)"),
    SQLITE_DB("db", "application/octet-stream", "SQLite (.db)")
}

data class BackupOperationResult(
    val success: Boolean,
    val message: String,
    val expensesCount: Int = 0,
    val incomesCount: Int = 0,
    val categoriesCount: Int = 0,
    val requiresPassword: Boolean = false,
    val requiresConflictResolution: Boolean = false,
    val concurrencyConflict: Boolean = false,
    val pendingMergePlan: BackupMergePlan? = null
)

/**
 * Handles complete local Room v10 database export and import in both .json (plain or AES-256-GCM encrypted)
 * and native SQLite .db formats, delegating merge and restore execution to [BackupMergeEngine] for
 * strict causal lineage, shared legacy origin identity, typed FK resolution, and atomic TOCTOU safety.
 */
class DatabaseBackupManager(
    private val context: Context,
    private val database: AppDatabase
) {
    companion object {
        private const val TAG = "DatabaseBackupManager"
        private const val DB_NAME = "expense_manager_db"
        private const val SQLITE_MAGIC_PREFIX = "SQLite format 3"
    }

    fun suggestedFileName(format: BackupFormat, encrypted: Boolean = false): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
        val suffix = if (encrypted && format == BackupFormat.JSON) "_protegido" else ""
        return "cade_minha_grana_backup_${stamp}${suffix}.${format.extension}"
    }

    suspend fun exportToUri(
        uri: Uri,
        format: BackupFormat,
        password: String? = null
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        try {
            when (format) {
                BackupFormat.JSON -> exportJsonToUri(uri, password)
                BackupFormat.SQLITE_DB -> exportSqliteDbToUri(uri)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting ${format.label}", e)
            CrashDiagnostics.recordNonFatal(context, "DatabaseBackupManager.exportToUri", e)
            BackupOperationResult(false, "Falha ao exportar backup: ${e.localizedMessage ?: "erro desconhecido"}")
        }
    }

    suspend fun createShareableBackupUri(
        format: BackupFormat,
        password: String? = null
    ): Pair<Uri?, BackupOperationResult> = withContext(Dispatchers.IO) {
        try {
            ReportExporter.cleanupStaleExportCache(context)
            val backupDir = File(context.cacheDir, "backups").apply { mkdirs() }
            backupDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("cade_minha_grana_backup_")) file.delete()
            }

            val isEncrypted = !password.isNullOrBlank() && format == BackupFormat.JSON
            val targetFile = File(backupDir, suggestedFileName(format, encrypted = isEncrypted))
            val result = when (format) {
                BackupFormat.JSON -> {
                    val (plainJson, counts) = buildJsonBackupPayload()
                    val finalPayload = if (!password.isNullOrBlank()) {
                        AppSecurityManager.encryptBackupPayload(plainJson, password)
                    } else {
                        plainJson
                    }
                    targetFile.writeText(finalPayload, Charsets.UTF_8)
                    val modeLabel = if (!password.isNullOrBlank()) "JSON criptografado (AES-256)" else "JSON"
                    BackupOperationResult(
                        success = true,
                        message = "Backup $modeLabel preparado (${counts.first} gastos, ${counts.second} receitas).",
                        expensesCount = counts.first,
                        incomesCount = counts.second,
                        categoriesCount = counts.third
                    )
                }
                BackupFormat.SQLITE_DB -> {
                    database.withTransaction {
                        SyncRevisionTracker(database).ensureBaselineRevisionsInTransaction()
                    }
                    val counts = getDatabaseCounts()
                    checkpointDatabaseWal()
                    val dbFile = resolveActiveDatabaseFile()
                    if (!dbFile.exists()) {
                        return@withContext null to BackupOperationResult(false, "Arquivo do banco SQLite local não encontrado.")
                    }
                    FileInputStream(dbFile).use { input ->
                        FileOutputStream(targetFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    normalizeStandaloneSqliteWalHeader(targetFile)
                    BackupOperationResult(
                        success = true,
                        message = "Backup SQLite (.db) preparado (${counts.first} gastos, ${counts.second} receitas).",
                        expensesCount = counts.first,
                        incomesCount = counts.second,
                        categoriesCount = counts.third
                    )
                }
            }

            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, targetFile)
            contentUri to result
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Error creating shareable backup", e)
            CrashDiagnostics.recordNonFatal(context, "DatabaseBackupManager.createShareableBackupUri", e)
            null to BackupOperationResult(false, "Erro ao preparar arquivo para compartilhamento: ${e.localizedMessage}")
        }
    }

    suspend fun importFromUri(
        uri: Uri,
        replaceExisting: Boolean,
        password: String? = null
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        try {
            tempFile = File(context.cacheDir, "temp_restore_${System.currentTimeMillis()}.tmp")
            val resolver = context.contentResolver
            val inputStream = resolver.openInputStream(uri)
                ?: return@withContext BackupOperationResult(false, "Não foi possível abrir o arquivo selecionado.")

            inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }

            if (tempFile.length() == 0L) {
                return@withContext BackupOperationResult(false, "O arquivo selecionado está vazio.")
            }

            val headerBytes = ByteArray(16)
            FileInputStream(tempFile).use { it.read(headerBytes) }
            val headerString = String(headerBytes, Charsets.ISO_8859_1)

            if (headerString.startsWith(SQLITE_MAGIC_PREFIX)) {
                importFromSqliteFile(tempFile, replaceExisting)
            } else {
                val jsonText = tempFile.readText(Charsets.UTF_8).trim()
                if (!jsonText.startsWith("{")) {
                    return@withContext BackupOperationResult(
                        false,
                        "Formato inválido. Selecione um arquivo de backup .json ou .db válido."
                    )
                }
                importFromJsonText(jsonText, replaceExisting, password)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import backup from Uri", e)
            CrashDiagnostics.recordNonFatal(context, "DatabaseBackupManager.importFromUri", e)
            BackupOperationResult(false, "Falha ao restaurar backup: ${e.localizedMessage ?: "arquivo inválido"}")
        } finally {
            try {
                tempFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun analyzeMergeFromUri(
        uri: Uri,
        password: String? = null
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        try {
            tempFile = File(context.cacheDir, "temp_analyze_${System.currentTimeMillis()}.tmp")
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: return@withContext BackupOperationResult(false, "Não foi possível abrir o arquivo selecionado.")
            inputStream.use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            }
            if (tempFile.length() == 0L) {
                return@withContext BackupOperationResult(false, "O arquivo selecionado está vazio.")
            }
            val headerBytes = ByteArray(16)
            FileInputStream(tempFile).use { it.read(headerBytes) }
            val headerString = String(headerBytes, Charsets.ISO_8859_1)
            if (headerString.startsWith(SQLITE_MAGIC_PREFIX)) {
                analyzeMergeFromSqliteFile(tempFile)
            } else {
                val jsonText = tempFile.readText(Charsets.UTF_8).trim()
                if (!jsonText.startsWith("{")) {
                    return@withContext BackupOperationResult(
                        false,
                        "Formato inválido. Selecione um arquivo de backup .json ou .db válido."
                    )
                }
                analyzeMergeFromJsonText(jsonText, password)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed analyzing backup from Uri", e)
            BackupOperationResult(false, "Falha ao analisar backup: ${e.localizedMessage ?: "arquivo inválido"}")
        } finally {
            try {
                tempFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun analyzeMergeFromJsonText(
        jsonText: String,
        password: String? = null
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        val (snapshot, errorResult) = parseJsonBackupSnapshot(jsonText, password)
        if (errorResult != null || snapshot == null) {
            return@withContext errorResult ?: BackupOperationResult(false, "Falha ao ler JSON.")
        }
        val plan = BackupMergeEngine(database).analyzeSnapshot(snapshot)
        BackupOperationResult(
            success = plan.conflicts.isEmpty(),
            message = if (plan.conflicts.isEmpty()) {
                "Análise concluída sem conflitos (${plan.autoInsertCount} novos, ${plan.autoUpdateCount} atualizações)."
            } else {
                "Foram detectados ${plan.conflicts.size} conflito(s) na mesclagem."
            },
            expensesCount = snapshot.expenses.size,
            incomesCount = snapshot.incomes.size,
            categoriesCount = snapshot.categories.size,
            requiresConflictResolution = plan.conflicts.isNotEmpty(),
            pendingMergePlan = plan
        )
    }

    suspend fun analyzeMergeFromSqliteFile(sqliteFile: File): BackupOperationResult = withContext(Dispatchers.IO) {
        val (snapshot, errorResult) = parseSqliteBackupSnapshot(sqliteFile)
        if (errorResult != null || snapshot == null) {
            return@withContext errorResult ?: BackupOperationResult(false, "Falha ao ler arquivo SQLite (.db).")
        }
        val plan = BackupMergeEngine(database).analyzeSnapshot(snapshot)
        BackupOperationResult(
            success = plan.conflicts.isEmpty(),
            message = if (plan.conflicts.isEmpty()) {
                "Análise concluída sem conflitos (${plan.autoInsertCount} novos, ${plan.autoUpdateCount} atualizações)."
            } else {
                "Foram detectados ${plan.conflicts.size} conflito(s) na mesclagem."
            },
            expensesCount = snapshot.expenses.size,
            incomesCount = snapshot.incomes.size,
            categoriesCount = snapshot.categories.size,
            requiresConflictResolution = plan.conflicts.isNotEmpty(),
            pendingMergePlan = plan
        )
    }

    /**
     * Executes Phase 2 of a previously analyzed [BackupMergePlan] with explicit user conflict choices.
     */
    suspend fun executeMergePlan(
        plan: BackupMergePlan,
        resolutions: Map<String, ConflictResolutionChoice>
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        try {
            executeMergePlanOrThrow(plan, resolutions)
        } catch (ce: CancellationException) {
            throw ce
        } catch (cme: ConcurrentLocalModificationException) {
            Log.w(TAG, "TOCTOU concurrent local modification aborted merge cleanly", cme)
            BackupOperationResult(
                success = false,
                message = cme.message ?: "Os dados locais foram alterados durante a análise. Reabra o backup para mesclar.",
                concurrencyConflict = true
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed executing merge plan", e)
            CrashDiagnostics.recordNonFatal(context, "DatabaseBackupManager.executeMergePlan", e)
            BackupOperationResult(
                success = false,
                message = "Falha ao confirmar mesclagem: ${e.localizedMessage ?: "erro desconhecido"}"
            )
        }
    }

    /**
     * Strict variant that propagates [ConcurrentLocalModificationException] or [IllegalArgumentException].
     */
    suspend fun executeMergePlanOrThrow(
        plan: BackupMergePlan,
        resolutions: Map<String, ConflictResolutionChoice>
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        BackupMergeEngine(database).executeMergePlan(plan, resolutions)
        val counts = getDatabaseCounts()
        BackupOperationResult(
            success = true,
            message = "Mesclagem concluída com segurança! (${counts.first} gastos, ${counts.second} receitas no banco)",
            expensesCount = counts.first,
            incomesCount = counts.second,
            categoriesCount = counts.third
        )
    }

    private suspend fun exportJsonToUri(uri: Uri, password: String? = null): BackupOperationResult {
        val (plainJson, counts) = buildJsonBackupPayload()
        val finalPayload = if (!password.isNullOrBlank()) {
            AppSecurityManager.encryptBackupPayload(plainJson, password)
        } else {
            plainJson
        }
        val outputStream = context.contentResolver.openOutputStream(uri, "wt")
            ?: context.contentResolver.openOutputStream(uri)
            ?: return BackupOperationResult(false, "Não foi possível gravar no destino selecionado.")

        outputStream.use { stream ->
            stream.write(finalPayload.toByteArray(Charsets.UTF_8))
            stream.flush()
        }

        val label = if (!password.isNullOrBlank()) "Backup JSON criptografado (AES-256)" else "Backup JSON"
        return BackupOperationResult(
            success = true,
            message = "$label salvo com sucesso! (${counts.first} gastos, ${counts.second} receitas, ${counts.third} categorias)",
            expensesCount = counts.first,
            incomesCount = counts.second,
            categoriesCount = counts.third
        )
    }

    private suspend fun exportSqliteDbToUri(uri: Uri): BackupOperationResult {
        database.withTransaction {
            SyncRevisionTracker(database).ensureBaselineRevisionsInTransaction()
        }
        val counts = getDatabaseCounts()
        checkpointDatabaseWal()

        val dbFile = resolveActiveDatabaseFile()
        if (!dbFile.exists()) {
            return BackupOperationResult(false, "Banco de dados local ainda não inicializado.")
        }

        val stagingFile = File(context.cacheDir, "sqlite_export_${UUID.randomUUID()}.db")
        try {
            dbFile.copyTo(stagingFile, overwrite = true)
            normalizeStandaloneSqliteWalHeader(stagingFile)

            val outputStream = context.contentResolver.openOutputStream(uri)
                ?: return BackupOperationResult(false, "Não foi possível gravar o arquivo .db no destino selecionado.")

            FileInputStream(stagingFile).use { input ->
                outputStream.use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }
        } finally {
            stagingFile.delete()
        }

        return BackupOperationResult(
            success = true,
            message = "Banco SQLite (.db) salvo com sucesso! (${counts.first} gastos, ${counts.second} receitas, ${counts.third} categorias)",
            expensesCount = counts.first,
            incomesCount = counts.second,
            categoriesCount = counts.third
        )
    }

    private fun resolveActiveDatabaseFile(): File {
        val openPath = try {
            database.openHelper.writableDatabase.path
        } catch (_: Exception) {
            null
        }
        return if (!openPath.isNullOrBlank()) File(openPath) else context.getDatabasePath(DB_NAME)
    }

    private fun normalizeStandaloneSqliteWalHeader(standaloneDbFile: File) {
        if (!standaloneDbFile.exists() || standaloneDbFile.length() < 100L) return
        try {
            RandomAccessFile(standaloneDbFile, "rw").use { raf ->
                raf.seek(18L)
                val writeVer = raf.read()
                val readVer = raf.read()
                if (writeVer == 2 || readVer == 2) {
                    raf.seek(18L)
                    raf.write(1)
                    raf.write(1)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to normalize standalone SQLite WAL header", e)
        }
    }

    private fun checkpointDatabaseWal() {
        try {
            val writableDb = database.openHelper.writableDatabase
            writableDb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                if (cursor.moveToFirst()) {
                    Log.d(TAG, "WAL checkpoint completed: busy=${cursor.getInt(0)}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "WAL checkpoint warning", e)
        }
    }

    private suspend fun getDatabaseCounts(): Triple<Int, Int, Int> {
        val expCount = database.expenseDao().getAllExpenses().first().size
        val incCount = database.incomeDao().getAllIncomes().first().size
        val catCount = database.categoryDao().getAllCategories().first().size
        return Triple(expCount, incCount, catCount)
    }

    suspend fun buildJsonBackupPayload(): Pair<String, Triple<Int, Int, Int>> = withContext(Dispatchers.IO) {
        database.withTransaction {
            SyncRevisionTracker(database).ensureBaselineRevisionsInTransaction()
        }

        val categories = database.categoryDao().getAllCategories().first()
        val catById = categories.associateBy { it.id }
        val creditCards = database.creditCardDao().getAllCreditCards().first()
        val cardById = creditCards.associateBy { it.id }
        val expenses = database.expenseDao().getAllExpenses().first()
        val expById = expenses.associateBy { it.id }
        val incomes = database.incomeDao().getAllIncomes().first()
        val incById = incomes.associateBy { it.id }
        val reminders = database.reminderDao().getAllReminders().first()
        val budgets = database.budgetDao().getAllBudgets().first()
        val goals = database.financialGoalDao().getAllGoals().first()
        val goalById = goals.associateBy { it.id }
        val goalContributions = database.goalContributionDao().getAllContributions().first()
        val splitParticipants = database.expenseSplitDao().getAllSplitParticipants().first()
        val paymentMethods = database.paymentMethodDao().getAllPaymentMethods().first()

        val syncMeta = database.syncMetadataDao().getMetadata()
        val revisions = database.syncMetadataDao().getAllRevisions()
        val revisionsByKey = revisions.associateBy { "${it.entityType}:${it.syncUuid}" }
        val tombstones = database.syncMetadataDao().getAllTombstones()
        val now = System.currentTimeMillis()

        val root = JSONObject().apply {
            put("backupFormat", "cade_minha_grana_room_backup")
            put("schemaVersion", 10)
            put("exportedAt", now)
            put("exportedDate", PtBrDateUtils.formatDateTime(now))

            if (syncMeta != null) {
                put("syncMetadata", JSONObject().apply {
                    put("exporterDeviceId", syncMeta.deviceId)
                    put("exporterOpSeq", syncMeta.localOpSeq)
                })
            }

            put("categories", JSONArray().apply {
                categories.forEach { cat ->
                    val rev = revisionsByKey["${SyncEntityType.CATEGORY.name}:${cat.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", cat.id)
                        put("name", cat.name)
                        put("icon", cat.icon)
                        put("color", cat.color)
                        put("type", cat.type)
                        put("parentId", cat.parentId ?: JSONObject.NULL)
                        put("parentCategorySyncUuid", cat.parentId?.let { catById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("syncUuid", cat.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("creditCards", JSONArray().apply {
                creditCards.forEach { card ->
                    val rev = revisionsByKey["${SyncEntityType.CREDIT_CARD.name}:${card.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", card.id)
                        put("name", card.name)
                        put("color", card.color)
                        put("closingDay", card.closingDay ?: JSONObject.NULL)
                        put("dueDay", card.dueDay ?: JSONObject.NULL)
                        put("creditLimitCents", card.creditLimitCents ?: JSONObject.NULL)
                        put("syncUuid", card.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("expenses", JSONArray().apply {
                expenses.forEach { exp ->
                    val rev = revisionsByKey["${SyncEntityType.EXPENSE.name}:${exp.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", exp.id)
                        put("description", exp.description)
                        put("invoiceName", exp.invoiceName ?: JSONObject.NULL)
                        put("amount", exp.amount)
                        put("amountCents", exp.effectiveCents)
                        put("categoryId", exp.categoryId)
                        put("categorySyncUuid", catById[exp.categoryId]?.syncUuid ?: JSONObject.NULL)
                        put("paymentMethod", exp.paymentMethod)
                        put("date", exp.date)
                        put("month", exp.month)
                        put("isInstallment", exp.isInstallment)
                        put("isRecurring", exp.isRecurring)
                        put("isFixed", exp.isFixed)
                        put("recurrenceFrequency", exp.recurrenceFrequency)
                        put("currentInstallment", exp.currentInstallment ?: JSONObject.NULL)
                        put("totalInstallments", exp.totalInstallments ?: JSONObject.NULL)
                        put("masterExpenseId", exp.masterExpenseId ?: JSONObject.NULL)
                        put("masterExpenseSyncUuid", exp.masterExpenseId?.let { expById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("originalRecurringExpenseId", exp.originalRecurringExpenseId ?: JSONObject.NULL)
                        put("originalRecurringExpenseSyncUuid", exp.originalRecurringExpenseId?.let { expById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("creditCardId", exp.creditCardId ?: JSONObject.NULL)
                        put("cardSyncUuid", exp.creditCardId?.let { cardById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("creditCardName", exp.creditCardName ?: JSONObject.NULL)
                        put("notes", exp.notes ?: JSONObject.NULL)
                        put("splitWithPerson", exp.splitWithPerson ?: JSONObject.NULL)
                        put("splitSharePercent", exp.splitSharePercent ?: JSONObject.NULL)
                        put("paidByName", exp.paidByName ?: JSONObject.NULL)
                        put("originId", exp.originId ?: JSONObject.NULL)
                        put("importContentHash", exp.importContentHash ?: JSONObject.NULL)
                        put("syncUuid", exp.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("incomes", JSONArray().apply {
                incomes.forEach { inc ->
                    val rev = revisionsByKey["${SyncEntityType.INCOME.name}:${inc.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", inc.id)
                        put("description", inc.description)
                        put("amount", inc.amount)
                        put("amountCents", inc.effectiveCents)
                        put("date", inc.date)
                        put("month", inc.month)
                        put("category", inc.category)
                        put("categoryId", inc.categoryId ?: JSONObject.NULL)
                        put("categorySyncUuid", inc.categoryId?.let { catById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("frequency", inc.frequency)
                        put("isRecurring", inc.isRecurring)
                        put("originalRecurringIncomeId", inc.originalRecurringIncomeId ?: JSONObject.NULL)
                        put("originalRecurringIncomeSyncUuid", inc.originalRecurringIncomeId?.let { incById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("notes", inc.notes ?: JSONObject.NULL)
                        put("originId", inc.originId ?: JSONObject.NULL)
                        put("importContentHash", inc.importContentHash ?: JSONObject.NULL)
                        put("syncUuid", inc.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("reminders", JSONArray().apply {
                reminders.forEach { rem ->
                    val expUuid = expById[rem.expenseId]?.syncUuid
                    put(JSONObject().apply {
                        put("expenseId", rem.expenseId)
                        put("expenseSyncUuid", expUuid ?: JSONObject.NULL)
                        put("reminderDay", rem.reminderDay)
                        put("reminderHour", rem.reminderHour)
                        put("reminderMinute", rem.reminderMinute)
                        put("isEnabled", rem.isEnabled)
                    })
                }
            })

            put("budgets", JSONArray().apply {
                budgets.forEach { b ->
                    val rev = revisionsByKey["${SyncEntityType.BUDGET.name}:${b.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", b.id)
                        put("yearMonth", b.yearMonth)
                        put("categoryId", b.categoryId ?: JSONObject.NULL)
                        put("categorySyncUuid", b.categoryId?.let { catById[it]?.syncUuid } ?: JSONObject.NULL)
                        put("limitCents", b.limitCents)
                        put("alertThresholdPercent", b.alertThresholdPercent)
                        put("syncUuid", b.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("financialGoals", JSONArray().apply {
                goals.forEach { g ->
                    val rev = revisionsByKey["${SyncEntityType.FINANCIAL_GOAL.name}:${g.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", g.id)
                        put("title", g.title)
                        put("targetCents", g.targetCents)
                        put("savedCents", g.savedCents)
                        put("initialSavedCents", g.initialSavedCents)
                        put("deadlineDate", g.deadlineDate ?: JSONObject.NULL)
                        put("icon", g.icon)
                        put("color", g.color)
                        put("notes", g.notes ?: JSONObject.NULL)
                        put("isCompleted", g.isCompleted)
                        put("syncUuid", g.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("goalContributions", JSONArray().apply {
                goalContributions.forEach { gc ->
                    val rev = revisionsByKey["${SyncEntityType.GOAL_CONTRIBUTION.name}:${gc.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", gc.id)
                        put("goalId", gc.goalId)
                        put("goalSyncUuid", goalById[gc.goalId]?.syncUuid ?: JSONObject.NULL)
                        put("amountCents", gc.amountCents)
                        put("timestampMillis", gc.timestampMillis)
                        put("notes", gc.notes ?: JSONObject.NULL)
                        put("createdAtMillis", gc.createdAtMillis)
                        put("syncUuid", gc.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("expenseSplitParticipants", JSONArray().apply {
                splitParticipants.forEach { sp ->
                    val rev = revisionsByKey["${SyncEntityType.EXPENSE_SPLIT_PARTICIPANT.name}:${sp.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", sp.id)
                        put("expenseId", sp.expenseId)
                        put("expenseSyncUuid", expById[sp.expenseId]?.syncUuid ?: JSONObject.NULL)
                        put("participantName", sp.participantName)
                        put("isPayer", sp.isPayer)
                        put("shareBasisPoints", sp.shareBasisPoints)
                        put("amountCents", sp.amountCents)
                        put("isSettled", sp.isSettled)
                        put("settledAtMillis", sp.settledAtMillis ?: JSONObject.NULL)
                        put("notes", sp.notes ?: JSONObject.NULL)
                        put("syncUuid", sp.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("paymentMethods", JSONArray().apply {
                paymentMethods.forEach { pm ->
                    val rev = revisionsByKey["${SyncEntityType.PAYMENT_METHOD.name}:${pm.syncUuid}"]
                    put(JSONObject().apply {
                        put("id", pm.id)
                        put("code", pm.code)
                        put("label", pm.label)
                        put("icon", pm.icon)
                        put("isCardBased", pm.isCardBased)
                        put("isSplitPartner", pm.isSplitPartner)
                        put("isEnabled", pm.isEnabled)
                        put("syncUuid", pm.syncUuid)
                        put("originSourceId", rev?.originSourceId ?: JSONObject.NULL)
                    })
                }
            })

            put("entityRevisions", JSONArray().apply {
                revisions.forEach { rev ->
                    put(JSONObject().apply {
                        put("entityType", rev.entityType)
                        put("syncUuid", rev.syncUuid)
                        put("rev", rev.rev)
                        put("writerDeviceId", rev.writerDeviceId)
                        put("writerOpSeq", rev.writerOpSeq)
                        put("currentToken", rev.currentToken)
                        put("ancestorTokensJson", rev.ancestorTokensJson)
                        put("historyTruncated", rev.historyTruncated)
                        put("contentHash", rev.contentHash)
                        put("updatedAtMillis", rev.updatedAtMillis)
                        put("localModOpSeq", rev.localModOpSeq)
                        put("originSourceId", rev.originSourceId ?: JSONObject.NULL)
                        put("linkedAliasesJson", rev.linkedAliasesJson)
                    })
                }
            })

            put("syncTombstones", JSONArray().apply {
                tombstones.forEach { tomb ->
                    put(JSONObject().apply {
                        put("entityType", tomb.entityType)
                        put("syncUuid", tomb.syncUuid)
                        put("naturalSignatureHash", tomb.naturalSignatureHash ?: JSONObject.NULL)
                        put("deletedRev", tomb.deletedRev)
                        put("deletedByDeviceId", tomb.deletedByDeviceId)
                        put("deletedWriterOpSeq", tomb.deletedWriterOpSeq)
                        put("deleteToken", tomb.deleteToken)
                        put("ancestorTokensJson", tomb.ancestorTokensJson)
                        put("historyTruncated", tomb.historyTruncated)
                        put("originSourceId", tomb.originSourceId ?: JSONObject.NULL)
                        put("linkedAliasesJson", tomb.linkedAliasesJson)
                        put("dismissedCandidateKeysJson", tomb.dismissedCandidateKeysJson)
                        put("deletedAtMillis", tomb.deletedAtMillis)
                        put("deleteOpSeq", tomb.deleteOpSeq)
                    })
                }
            })
        }

        root.toString(2) to Triple(expenses.size, incomes.size, categories.size)
    }

    suspend fun importFromJsonText(
        jsonText: String,
        replaceExisting: Boolean,
        password: String? = null
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        try {
            val (snapshot, errorResult) = parseJsonBackupSnapshot(jsonText, password)
            if (errorResult != null || snapshot == null) {
                return@withContext errorResult ?: BackupOperationResult(false, "Falha ao ler JSON.")
            }
            applySnapshotWithMode(snapshot, replaceExisting, "Backup JSON")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Error importing JSON backup text", e)
            CrashDiagnostics.recordNonFatal(context, "DatabaseBackupManager.importFromJsonText", e)
            BackupOperationResult(false, "Falha ao restaurar JSON: ${e.localizedMessage ?: "formato inválido"}")
        }
    }

    suspend fun importFromSqliteFile(
        sqliteFile: File,
        replaceExisting: Boolean
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        try {
            val (snapshot, errorResult) = parseSqliteBackupSnapshot(sqliteFile)
            if (errorResult != null || snapshot == null) {
                return@withContext errorResult ?: BackupOperationResult(false, "Falha ao ler banco SQLite (.db).")
            }
            applySnapshotWithMode(snapshot, replaceExisting, "Banco SQLite (.db)")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Error importing SQLite .db backup", e)
            CrashDiagnostics.recordNonFatal(context, "DatabaseBackupManager.importFromSqliteFile", e)
            BackupOperationResult(false, "Falha ao restaurar banco SQLite (.db): ${e.localizedMessage ?: "arquivo inválido"}")
        }
    }

    private suspend fun applySnapshotWithMode(
        snapshot: ParsedBackupSnapshot,
        replaceExisting: Boolean,
        sourceLabel: String
    ): BackupOperationResult {
        val engine = BackupMergeEngine(database)
        if (replaceExisting) {
            engine.executeFullRestore(snapshot)
            return BackupOperationResult(
                success = true,
                message = "$sourceLabel restaurado! (${snapshot.expenses.size} gastos, ${snapshot.incomes.size} receitas, ${snapshot.categories.size} categorias)",
                expensesCount = snapshot.expenses.size,
                incomesCount = snapshot.incomes.size,
                categoriesCount = snapshot.categories.size
            )
        }

        // Phase 1: Analyze merge without performing any financial writes
        val plan = engine.analyzeSnapshot(snapshot)
        if (plan.conflicts.isNotEmpty()) {
            return BackupOperationResult(
                success = false,
                message = "Foram detectados ${plan.conflicts.size} conflito(s) na mesclagem. Revise e confirme suas escolhas para concluir.",
                expensesCount = snapshot.expenses.size,
                incomesCount = snapshot.incomes.size,
                categoriesCount = snapshot.categories.size,
                requiresConflictResolution = true,
                pendingMergePlan = plan
            )
        }

        // Zero conflicts -> immediately commit Phase 2 inside atomic Room transaction
        engine.executeMergePlan(plan, emptyMap())
        return BackupOperationResult(
            success = true,
            message = "$sourceLabel mesclado sem perda! (${snapshot.expenses.size} gastos, ${snapshot.incomes.size} receitas, ${snapshot.categories.size} categorias)",
            expensesCount = snapshot.expenses.size,
            incomesCount = snapshot.incomes.size,
            categoriesCount = snapshot.categories.size
        )
    }

    // =========================================================================
    // SNAPSHOT PARSERS (JSON v5..v10 & SQLite .db v5..v10)
    // =========================================================================

    private fun parseJsonBackupSnapshot(
        jsonText: String,
        password: String?
    ): Pair<ParsedBackupSnapshot?, BackupOperationResult?> {
        val resolvedJson = if (AppSecurityManager.isEncryptedBackupJson(jsonText)) {
            if (password.isNullOrBlank()) {
                return null to BackupOperationResult(
                    success = false,
                    message = "Este backup está criptografado com senha. Informe a senha para restaurar.",
                    requiresPassword = true
                )
            }
            try {
                AppSecurityManager.decryptBackupPayload(jsonText, password)
            } catch (_: Exception) {
                return null to BackupOperationResult(
                    success = false,
                    message = "Senha incorreta ou arquivo criptografado adulterado.",
                    requiresPassword = true
                )
            }
        } else {
            jsonText
        }

        val root = JSONObject(resolvedJson)
        if (!root.has("expenses") && !root.has("incomes") && !root.has("categories")) {
            return null to BackupOperationResult(false, "O arquivo JSON não contém tabelas válidas do aplicativo.")
        }

        val schemaVersion = root.optInt("schemaVersion", 6)
        val exportedAt = if (root.has("exportedAt") && !root.isNull("exportedAt")) root.optLong("exportedAt") else null
        val exportedDate = root.optNullableString("exportedDate")
        val syncMetaObj = root.optJSONObject("syncMetadata")
        val exporterDeviceId = syncMetaObj?.optNullableString("exporterDeviceId")
        val exporterOpSeq = if (syncMetaObj != null && syncMetaObj.has("exporterOpSeq") && !syncMetaObj.isNull("exporterOpSeq")) {
            syncMetaObj.optLong("exporterOpSeq")
        } else null
        val hasCausalMetadata = schemaVersion >= 10 && root.has("entityRevisions")

        val categories = mutableListOf<ParsedCategoryRecord>()
        root.optJSONArray("categories")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val rawUuid = obj.optNullableString("syncUuid")
                categories.add(
                    ParsedCategoryRecord(
                        entity = Category(
                            id = id,
                            name = obj.optString("name", "Categoria"),
                            icon = obj.optString("icon", "💰"),
                            color = obj.optString("color", "#FF7654D6"),
                            type = obj.optString("type", "expense"),
                            parentId = if (obj.isNull("parentId")) null else obj.optLong("parentId").takeIf { it > 0L },
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = id,
                        rawSyncUuid = rawUuid,
                        parentCategorySyncUuid = obj.optNullableString("parentCategorySyncUuid")
                    )
                )
            }
        }

        val creditCards = mutableListOf<ParsedCreditCardRecord>()
        root.optJSONArray("creditCards")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val rawUuid = obj.optNullableString("syncUuid")
                creditCards.add(
                    ParsedCreditCardRecord(
                        entity = CreditCard(
                            id = id,
                            name = obj.optString("name", "Cartão"),
                            color = obj.optString("color", "#7654D6"),
                            closingDay = if (obj.isNull("closingDay")) null else obj.optInt("closingDay").takeIf { it in 1..31 },
                            dueDay = if (obj.isNull("dueDay")) null else obj.optInt("dueDay").takeIf { it in 1..31 },
                            creditLimitCents = if (obj.isNull("creditLimitCents")) null else obj.optLong("creditLimitCents").takeIf { it > 0L },
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = id,
                        rawSyncUuid = rawUuid
                    )
                )
            }
        }

        val expenses = mutableListOf<ParsedExpenseRecord>()
        root.optJSONArray("expenses")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val rawAmount = obj.optDouble("amount", 0.0).let { if (it.isFinite()) it else 0.0 }
                val cents = if (obj.has("amountCents") && !obj.isNull("amountCents")) {
                    obj.optLong("amountCents")
                } else {
                    MoneyFormatter.doubleToCents(rawAmount)
                }
                val paymentMethod = obj.optString("paymentMethod", "pix_debit")
                val splitPerson = if (obj.isNull("splitWithPerson")) {
                    when (paymentMethod) {
                        "poli" -> "Poli"
                        "mainha" -> "Mainha"
                        else -> null
                    }
                } else obj.optNullableString("splitWithPerson")
                val rawUuid = obj.optNullableString("syncUuid")
                val expDate = obj.optLong("date", 0L)
                expenses.add(
                    ParsedExpenseRecord(
                        entity = Expense(
                            id = id,
                            description = obj.optString("description", ""),
                            invoiceName = obj.optNullableString("invoiceName"),
                            amount = MoneyFormatter.centsToDouble(cents),
                            amountCents = cents,
                            categoryId = obj.optLong("categoryId", 1L),
                            paymentMethod = paymentMethod,
                            date = expDate,
                            month = obj.optString("month", "").ifBlank { PtBrDateUtils.currentYearMonth(expDate) },
                            isInstallment = obj.optBoolean("isInstallment", false),
                            isRecurring = obj.optBoolean("isRecurring", false),
                            isFixed = obj.optBoolean("isFixed", obj.optBoolean("isRecurring", false)),
                            recurrenceFrequency = obj.optString("recurrenceFrequency", "monthly").ifBlank { "monthly" },
                            currentInstallment = if (obj.isNull("currentInstallment")) null else obj.optInt("currentInstallment"),
                            totalInstallments = if (obj.isNull("totalInstallments")) null else obj.optInt("totalInstallments"),
                            masterExpenseId = if (obj.isNull("masterExpenseId")) null else obj.optLong("masterExpenseId").takeIf { it > 0L },
                            originalRecurringExpenseId = if (obj.isNull("originalRecurringExpenseId")) null else obj.optLong("originalRecurringExpenseId").takeIf { it > 0L },
                            creditCardId = if (obj.isNull("creditCardId")) null else obj.optLong("creditCardId").takeIf { it > 0L },
                            creditCardName = obj.optNullableString("creditCardName"),
                            notes = obj.optNullableString("notes"),
                            splitWithPerson = splitPerson,
                            splitSharePercent = if (obj.isNull("splitSharePercent")) null else obj.optInt("splitSharePercent"),
                            paidByName = obj.optNullableString("paidByName"),
                            originId = obj.optNullableString("originId"),
                            importContentHash = obj.optNullableString("importContentHash"),
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = id,
                        rawSyncUuid = rawUuid,
                        categorySyncUuid = obj.optNullableString("categorySyncUuid"),
                        cardSyncUuid = obj.optNullableString("cardSyncUuid"),
                        masterExpenseSyncUuid = obj.optNullableString("masterExpenseSyncUuid"),
                        originalRecurringExpenseSyncUuid = obj.optNullableString("originalRecurringExpenseSyncUuid")
                    )
                )
            }
        }

        val incomes = mutableListOf<ParsedIncomeRecord>()
        root.optJSONArray("incomes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val rawAmount = obj.optDouble("amount", 0.0).let { if (it.isFinite()) it else 0.0 }
                val cents = if (obj.has("amountCents") && !obj.isNull("amountCents")) {
                    obj.optLong("amountCents")
                } else {
                    MoneyFormatter.doubleToCents(rawAmount)
                }
                val rawUuid = obj.optNullableString("syncUuid")
                val incDate = obj.optLong("date", 0L)
                incomes.add(
                    ParsedIncomeRecord(
                        entity = Income(
                            id = id,
                            description = obj.optString("description", ""),
                            amount = MoneyFormatter.centsToDouble(cents),
                            amountCents = cents,
                            date = incDate,
                            month = obj.optString("month", "").ifBlank { PtBrDateUtils.currentYearMonth(incDate) },
                            category = obj.optString("category", "other"),
                            categoryId = if (obj.isNull("categoryId")) null else obj.optLong("categoryId").takeIf { it > 0L },
                            frequency = obj.optString("frequency", "once"),
                            isRecurring = obj.optBoolean("isRecurring", false),
                            originalRecurringIncomeId = if (obj.isNull("originalRecurringIncomeId")) null else obj.optLong("originalRecurringIncomeId").takeIf { it > 0L },
                            notes = obj.optNullableString("notes"),
                            originId = obj.optNullableString("originId"),
                            importContentHash = obj.optNullableString("importContentHash"),
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = id,
                        rawSyncUuid = rawUuid,
                        categorySyncUuid = obj.optNullableString("categorySyncUuid"),
                        originalRecurringIncomeSyncUuid = obj.optNullableString("originalRecurringIncomeSyncUuid")
                    )
                )
            }
        }

        val reminders = mutableListOf<ParsedReminderRecord>()
        root.optJSONArray("reminders")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val expId = obj.optLong("expenseId", 0L)
                val expUuid = obj.optNullableString("expenseSyncUuid")
                if (expId > 0L || !expUuid.isNullOrBlank()) {
                    reminders.add(
                        ParsedReminderRecord(
                            entity = ExpenseReminder(
                                expenseId = expId,
                                reminderDay = obj.optInt("reminderDay", 1),
                                reminderHour = obj.optInt("reminderHour", 9),
                                reminderMinute = obj.optInt("reminderMinute", 0),
                                isEnabled = obj.optBoolean("isEnabled", true)
                            ),
                            rawExpenseSyncUuid = expUuid
                        )
                    )
                }
            }
        }

        val budgets = mutableListOf<ParsedBudgetRecord>()
        root.optJSONArray("budgets")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val rawUuid = obj.optNullableString("syncUuid")
                budgets.add(
                    ParsedBudgetRecord(
                        entity = Budget(
                            id = id,
                            yearMonth = obj.optString("yearMonth", "ALL"),
                            categoryId = if (obj.isNull("categoryId")) null else obj.optLong("categoryId").takeIf { it > 0L },
                            limitCents = obj.optLong("limitCents", 0L),
                            alertThresholdPercent = obj.optInt("alertThresholdPercent", 80),
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = id,
                        rawSyncUuid = rawUuid,
                        categorySyncUuid = obj.optNullableString("categorySyncUuid")
                    )
                )
            }
        }

        val goalContributions = mutableListOf<ParsedGoalContributionRecord>()
        root.optJSONArray("goalContributions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val goalId = obj.optLong("goalId", 0L)
                val goalUuid = obj.optNullableString("goalSyncUuid")
                val amt = obj.optLong("amountCents", 0L)
                if ((goalId > 0L || !goalUuid.isNullOrBlank()) && amt > 0L) {
                    val ts = obj.optLong("timestampMillis", 0L)
                    val rawUuid = obj.optNullableString("syncUuid")
                    goalContributions.add(
                        ParsedGoalContributionRecord(
                            entity = GoalContribution(
                                id = id,
                                goalId = goalId,
                                amountCents = amt,
                                timestampMillis = ts,
                                notes = obj.optNullableString("notes"),
                                createdAtMillis = obj.optLong("createdAtMillis", ts),
                                syncUuid = rawUuid.orEmpty()
                            ),
                            backupRowId = id,
                            rawSyncUuid = rawUuid,
                            goalSyncUuid = goalUuid
                        )
                    )
                }
            }
        }

        val goals = mutableListOf<ParsedFinancialGoalRecord>()
        root.optJSONArray("financialGoals")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val goalId = obj.optLong("id", 0L)
                val rawUuid = obj.optNullableString("syncUuid")
                val goalTitle = obj.optString("title", "").ifBlank { obj.optString("name", "Meta") }
                val saved = obj.optLong("savedCents", 0L)
                val initialSaved = if (obj.has("initialSavedCents") && !obj.isNull("initialSavedCents")) {
                    obj.optLong("initialSavedCents", 0L)
                } else if (goalContributions.none { it.entity.goalId == goalId }) {
                    saved
                } else {
                    0L
                }
                val deadline = when {
                    obj.has("deadlineDate") && !obj.isNull("deadlineDate") -> obj.optLong("deadlineDate")
                    obj.has("targetDateMillis") && !obj.isNull("targetDateMillis") -> obj.optLong("targetDateMillis")
                    else -> null
                }
                goals.add(
                    ParsedFinancialGoalRecord(
                        entity = FinancialGoal(
                            id = goalId,
                            title = goalTitle,
                            targetCents = obj.optLong("targetCents", 0L),
                            savedCents = saved,
                            initialSavedCents = initialSaved,
                            deadlineDate = deadline,
                            icon = obj.optString("icon", "🎯"),
                            color = obj.optString("color", "#7654D6"),
                            notes = obj.optNullableString("notes"),
                            isCompleted = obj.optBoolean("isCompleted", false),
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = goalId,
                        rawSyncUuid = rawUuid
                    )
                )
            }
        }

        val splitParticipants = mutableListOf<ParsedSplitParticipantRecord>()
        root.optJSONArray("expenseSplitParticipants")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val expId = obj.optLong("expenseId", 0L)
                val expUuid = obj.optNullableString("expenseSyncUuid")
                val pName = obj.optString("participantName", "").trim()
                if ((expId > 0L || !expUuid.isNullOrBlank()) && pName.isNotEmpty()) {
                    val rawUuid = obj.optNullableString("syncUuid")
                    splitParticipants.add(
                        ParsedSplitParticipantRecord(
                            entity = ExpenseSplitParticipant(
                                id = id,
                                expenseId = expId,
                                participantName = pName,
                                isPayer = obj.optBoolean("isPayer", false),
                                shareBasisPoints = obj.optInt("shareBasisPoints", 5000),
                                amountCents = obj.optLong("amountCents", 0L),
                                isSettled = obj.optBoolean("isSettled", false),
                                settledAtMillis = if (obj.isNull("settledAtMillis")) null else obj.optLong("settledAtMillis"),
                                notes = obj.optNullableString("notes"),
                                syncUuid = rawUuid.orEmpty()
                            ),
                            backupRowId = id,
                            rawSyncUuid = rawUuid,
                            expenseSyncUuid = expUuid
                        )
                    )
                }
            }
        }

        val paymentMethods = mutableListOf<ParsedPaymentMethodRecord>()
        root.optJSONArray("paymentMethods")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optLong("id", 0L)
                val rawUuid = obj.optNullableString("syncUuid")
                paymentMethods.add(
                    ParsedPaymentMethodRecord(
                        entity = PaymentMethodConfig(
                            id = id,
                            code = obj.optString("code", "pix_debit"),
                            label = obj.optString("label", "PIX / Débito"),
                            icon = obj.optString("icon", "⚡"),
                            isCardBased = obj.optBoolean("isCardBased", false),
                            isSplitPartner = obj.optBoolean("isSplitPartner", false),
                            isEnabled = obj.optBoolean("isEnabled", true),
                            syncUuid = rawUuid.orEmpty()
                        ),
                        backupRowId = id,
                        rawSyncUuid = rawUuid
                    )
                )
            }
        }

        val revisionsMap = LinkedHashMap<String, EntityRevisionEntity>()
        root.optJSONArray("entityRevisions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val eType = obj.optString("entityType", "").trim()
                val sUuid = obj.optString("syncUuid", "").trim()
                if (eType.isNotEmpty() && sUuid.isNotEmpty()) {
                    val rev = EntityRevisionEntity(
                        entityType = eType,
                        syncUuid = sUuid,
                        rev = obj.optLong("rev", 1L),
                        writerDeviceId = obj.optString("writerDeviceId", exporterDeviceId ?: "unknown"),
                        writerOpSeq = obj.optLong("writerOpSeq", 0L),
                        currentToken = obj.optString("currentToken", ""),
                        ancestorTokensJson = obj.optString("ancestorTokensJson", "[]"),
                        historyTruncated = obj.optBoolean("historyTruncated", false),
                        contentHash = obj.optString("contentHash", ""),
                        updatedAtMillis = obj.optLong("updatedAtMillis", exportedAt ?: 0L),
                        localModOpSeq = obj.optLong("localModOpSeq", 0L),
                        originSourceId = obj.optNullableString("originSourceId"),
                        linkedAliasesJson = obj.optString("linkedAliasesJson", "{}")
                    )
                    revisionsMap["$eType:$sUuid"] = rev
                }
            }
        }

        val tombstonesList = mutableListOf<SyncTombstoneEntity>()
        root.optJSONArray("syncTombstones")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val eType = obj.optString("entityType", "").trim()
                val sUuid = obj.optString("syncUuid", "").trim()
                if (eType.isNotEmpty() && sUuid.isNotEmpty()) {
                    tombstonesList.add(
                        SyncTombstoneEntity(
                            entityType = eType,
                            syncUuid = sUuid,
                            naturalSignatureHash = obj.optNullableString("naturalSignatureHash"),
                            deletedRev = obj.optLong("deletedRev", 1L),
                            deletedByDeviceId = obj.optString("deletedByDeviceId", exporterDeviceId ?: "unknown"),
                            deletedWriterOpSeq = obj.optLong("deletedWriterOpSeq", 0L),
                            deleteToken = obj.optString("deleteToken", ""),
                            ancestorTokensJson = obj.optString("ancestorTokensJson", "[]"),
                            historyTruncated = obj.optBoolean("historyTruncated", false),
                            originSourceId = obj.optNullableString("originSourceId"),
                            linkedAliasesJson = obj.optString("linkedAliasesJson", "{}"),
                            dismissedCandidateKeysJson = obj.optString("dismissedCandidateKeysJson", "[]"),
                            deletedAtMillis = obj.optLong("deletedAtMillis", exportedAt ?: 0L),
                            deleteOpSeq = obj.optLong("deleteOpSeq", 0L)
                        )
                    )
                }
            }
        }

        val snapshot = ParsedBackupSnapshot(
            sourceFormat = BackupFormat.JSON,
            schemaVersion = schemaVersion,
            exportedAt = exportedAt,
            exportedDate = exportedDate,
            exporterDeviceId = exporterDeviceId,
            exporterOpSeq = exporterOpSeq,
            hasCausalMetadata = hasCausalMetadata,
            categories = categories,
            creditCards = creditCards,
            paymentMethods = paymentMethods,
            expenses = expenses,
            splitParticipants = splitParticipants,
            incomes = incomes,
            reminders = reminders,
            budgets = budgets,
            goals = goals,
            goalContributions = goalContributions,
            entityRevisions = revisionsMap,
            syncTombstones = tombstonesList
        )
        return snapshot to null
    }

    private fun parseSqliteBackupSnapshot(
        sqliteFile: File
    ): Pair<ParsedBackupSnapshot?, BackupOperationResult?> {
        val categories = mutableListOf<ParsedCategoryRecord>()
        val creditCards = mutableListOf<ParsedCreditCardRecord>()
        val expenses = mutableListOf<ParsedExpenseRecord>()
        val incomes = mutableListOf<ParsedIncomeRecord>()
        val reminders = mutableListOf<ParsedReminderRecord>()
        val budgets = mutableListOf<ParsedBudgetRecord>()
        val goals = mutableListOf<ParsedFinancialGoalRecord>()
        val goalContributions = mutableListOf<ParsedGoalContributionRecord>()
        val splitParticipants = mutableListOf<ParsedSplitParticipantRecord>()
        val paymentMethods = mutableListOf<ParsedPaymentMethodRecord>()
        val revisionsMap = LinkedHashMap<String, EntityRevisionEntity>()
        val tombstonesList = mutableListOf<SyncTombstoneEntity>()

        var schemaVersion = 6
        var exporterDeviceId: String? = null
        var exporterOpSeq: Long? = null
        var hasCausalMetadata = false

        val tempInspectFile = File(context.cacheDir, "sqlite_inspect_${UUID.randomUUID()}.db")
        var importedDb: SQLiteDatabase? = null

        try {
            sqliteFile.copyTo(tempInspectFile, overwrite = true)
            val companionWal = File("${sqliteFile.absolutePath}-wal")
            if (companionWal.exists() && companionWal.length() > 0L) {
                companionWal.copyTo(File("${tempInspectFile.absolutePath}-wal"), overwrite = true)
            } else {
                normalizeStandaloneSqliteWalHeader(tempInspectFile)
            }

            importedDb = SQLiteDatabase.openDatabase(
                tempInspectFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            schemaVersion = importedDb.version.takeIf { it > 0 } ?: 6

            if (tableExists(importedDb, "sync_metadata")) {
                importedDb.rawQuery("SELECT * FROM sync_metadata WHERE id = 1 LIMIT 1", null).use { c ->
                    if (c.moveToFirst()) {
                        exporterDeviceId = c.getNullableString("deviceId")
                        exporterOpSeq = c.getNullableLong("localOpSeq")
                    }
                }
            }

            if (tableExists(importedDb, "entity_revisions")) {
                hasCausalMetadata = schemaVersion >= 10
                importedDb.rawQuery("SELECT * FROM entity_revisions", null).use { c ->
                    while (c.moveToNext()) {
                        val eType = c.getStringSafe("entityType", "").trim()
                        val sUuid = c.getStringSafe("syncUuid", "").trim()
                        if (eType.isNotEmpty() && sUuid.isNotEmpty()) {
                            val rev = EntityRevisionEntity(
                                entityType = eType,
                                syncUuid = sUuid,
                                rev = c.getLongSafe("rev", 1L),
                                writerDeviceId = c.getStringSafe("writerDeviceId", exporterDeviceId ?: "unknown"),
                                writerOpSeq = c.getLongSafe("writerOpSeq", 0L),
                                currentToken = c.getStringSafe("currentToken", ""),
                                ancestorTokensJson = c.getStringSafe("ancestorTokensJson", "[]"),
                                historyTruncated = c.getIntSafe("historyTruncated", 0) != 0,
                                contentHash = c.getStringSafe("contentHash", ""),
                                updatedAtMillis = c.getLongSafe("updatedAtMillis", 0L),
                                localModOpSeq = c.getLongSafe("localModOpSeq", 0L),
                                originSourceId = c.getNullableString("originSourceId"),
                                linkedAliasesJson = c.getStringSafe("linkedAliasesJson", "{}")
                            )
                            revisionsMap["$eType:$sUuid"] = rev
                        }
                    }
                }
            }

            if (tableExists(importedDb, "sync_tombstones")) {
                importedDb.rawQuery("SELECT * FROM sync_tombstones", null).use { c ->
                    while (c.moveToNext()) {
                        val eType = c.getStringSafe("entityType", "").trim()
                        val sUuid = c.getStringSafe("syncUuid", "").trim()
                        if (eType.isNotEmpty() && sUuid.isNotEmpty()) {
                            tombstonesList.add(
                                SyncTombstoneEntity(
                                    entityType = eType,
                                    syncUuid = sUuid,
                                    naturalSignatureHash = c.getNullableString("naturalSignatureHash"),
                                    deletedRev = c.getLongSafe("deletedRev", 1L),
                                    deletedByDeviceId = c.getStringSafe("deletedByDeviceId", exporterDeviceId ?: "unknown"),
                                    deletedWriterOpSeq = c.getLongSafe("deletedWriterOpSeq", 0L),
                                    deleteToken = c.getStringSafe("deleteToken", ""),
                                    ancestorTokensJson = c.getStringSafe("ancestorTokensJson", "[]"),
                                    historyTruncated = c.getIntSafe("historyTruncated", 0) != 0,
                                    originSourceId = c.getNullableString("originSourceId"),
                                    linkedAliasesJson = c.getStringSafe("linkedAliasesJson", "{}"),
                                    dismissedCandidateKeysJson = c.getStringSafe("dismissedCandidateKeysJson", "[]"),
                                    deletedAtMillis = c.getLongSafe("deletedAtMillis", 0L),
                                    deleteOpSeq = c.getLongSafe("deleteOpSeq", 0L)
                                )
                            )
                        }
                    }
                }
            }

            if (tableExists(importedDb, "categories")) {
                importedDb.rawQuery("SELECT * FROM categories", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val rawUuid = c.getNullableString("syncUuid")
                        categories.add(
                            ParsedCategoryRecord(
                                entity = Category(
                                    id = id,
                                    name = c.getStringSafe("name", "Categoria"),
                                    icon = c.getStringSafe("icon", "💰"),
                                    color = c.getStringSafe("color", "#FF7654D6"),
                                    type = c.getStringSafe("type", "expense"),
                                    parentId = c.getNullableLong("parentId"),
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = id,
                                rawSyncUuid = rawUuid,
                                parentCategorySyncUuid = null
                            )
                        )
                    }
                }
            }

            if (tableExists(importedDb, "credit_cards")) {
                importedDb.rawQuery("SELECT * FROM credit_cards", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val rawUuid = c.getNullableString("syncUuid")
                        creditCards.add(
                            ParsedCreditCardRecord(
                                entity = CreditCard(
                                    id = id,
                                    name = c.getStringSafe("name", "Cartão"),
                                    color = c.getStringSafe("color", "#7654D6"),
                                    closingDay = c.getNullableInt("closingDay"),
                                    dueDay = c.getNullableInt("dueDay"),
                                    creditLimitCents = c.getNullableLong("creditLimitCents"),
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = id,
                                rawSyncUuid = rawUuid
                            )
                        )
                    }
                }
            }

            if (tableExists(importedDb, "expenses")) {
                importedDb.rawQuery("SELECT * FROM expenses", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val amount = c.getDoubleSafe("amount", 0.0)
                        val cents = c.getNullableLong("amountCents") ?: MoneyFormatter.doubleToCents(amount)
                        val pm = c.getStringSafe("paymentMethod", "pix_debit")
                        val isRec = c.getIntSafe("isRecurring", 0) != 0
                        val rawUuid = c.getNullableString("syncUuid")
                        val date = c.getLongSafe("date", 0L)
                        expenses.add(
                            ParsedExpenseRecord(
                                entity = Expense(
                                    id = id,
                                    description = c.getStringSafe("description", ""),
                                    invoiceName = c.getNullableString("invoiceName"),
                                    amount = MoneyFormatter.centsToDouble(cents),
                                    amountCents = cents,
                                    categoryId = c.getLongSafe("categoryId", 1L),
                                    paymentMethod = pm,
                                    date = date,
                                    month = c.getStringSafe("month", "").ifBlank { PtBrDateUtils.currentYearMonth(date) },
                                    isInstallment = c.getIntSafe("isInstallment", 0) != 0,
                                    isRecurring = isRec,
                                    isFixed = c.getIntSafe("isFixed", if (isRec) 1 else 0) != 0,
                                    recurrenceFrequency = c.getStringSafe("recurrenceFrequency", "monthly"),
                                    currentInstallment = c.getNullableInt("currentInstallment"),
                                    totalInstallments = c.getNullableInt("totalInstallments"),
                                    masterExpenseId = c.getNullableLong("masterExpenseId"),
                                    originalRecurringExpenseId = c.getNullableLong("originalRecurringExpenseId"),
                                    creditCardId = c.getNullableLong("creditCardId"),
                                    creditCardName = c.getNullableString("creditCardName"),
                                    notes = c.getNullableString("notes"),
                                    splitWithPerson = c.getNullableString("splitWithPerson") ?: when (pm) {
                                        "poli" -> "Poli"
                                        "mainha" -> "Mainha"
                                        else -> null
                                    },
                                    splitSharePercent = c.getNullableInt("splitSharePercent"),
                                    paidByName = c.getNullableString("paidByName"),
                                    originId = c.getNullableString("originId"),
                                    importContentHash = c.getNullableString("importContentHash"),
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = id,
                                rawSyncUuid = rawUuid,
                                categorySyncUuid = null,
                                cardSyncUuid = null,
                                masterExpenseSyncUuid = null,
                                originalRecurringExpenseSyncUuid = null
                            )
                        )
                    }
                }
            }

            if (tableExists(importedDb, "incomes")) {
                importedDb.rawQuery("SELECT * FROM incomes", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val amount = c.getDoubleSafe("amount", 0.0)
                        val cents = c.getNullableLong("amountCents") ?: MoneyFormatter.doubleToCents(amount)
                        val rawUuid = c.getNullableString("syncUuid")
                        val date = c.getLongSafe("date", 0L)
                        incomes.add(
                            ParsedIncomeRecord(
                                entity = Income(
                                    id = id,
                                    description = c.getStringSafe("description", ""),
                                    amount = MoneyFormatter.centsToDouble(cents),
                                    amountCents = cents,
                                    date = date,
                                    month = c.getStringSafe("month", "").ifBlank { PtBrDateUtils.currentYearMonth(date) },
                                    category = c.getStringSafe("category", "other"),
                                    categoryId = c.getNullableLong("categoryId"),
                                    frequency = c.getStringSafe("frequency", "once"),
                                    isRecurring = c.getIntSafe("isRecurring", 0) != 0,
                                    originalRecurringIncomeId = c.getNullableLong("originalRecurringIncomeId"),
                                    notes = c.getNullableString("notes"),
                                    originId = c.getNullableString("originId"),
                                    importContentHash = c.getNullableString("importContentHash"),
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = id,
                                rawSyncUuid = rawUuid,
                                categorySyncUuid = null,
                                originalRecurringIncomeSyncUuid = null
                            )
                        )
                    }
                }
            }

            if (tableExists(importedDb, "expense_reminders")) {
                importedDb.rawQuery("SELECT * FROM expense_reminders", null).use { c ->
                    while (c.moveToNext()) {
                        val expId = c.getLongSafe("expenseId", 0L)
                        if (expId > 0L) {
                            reminders.add(
                                ParsedReminderRecord(
                                    entity = ExpenseReminder(
                                        expenseId = expId,
                                        reminderDay = c.getIntSafe("reminderDay", 1),
                                        reminderHour = c.getIntSafe("reminderHour", 9),
                                        reminderMinute = c.getIntSafe("reminderMinute", 0),
                                        isEnabled = c.getIntSafe("isEnabled", 1) != 0
                                    ),
                                    rawExpenseSyncUuid = null
                                )
                            )
                        }
                    }
                }
            }

            if (tableExists(importedDb, "budgets")) {
                importedDb.rawQuery("SELECT * FROM budgets", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val rawUuid = c.getNullableString("syncUuid")
                        budgets.add(
                            ParsedBudgetRecord(
                                entity = Budget(
                                    id = id,
                                    yearMonth = c.getStringSafe("yearMonth", "ALL"),
                                    categoryId = c.getNullableLong("categoryId"),
                                    limitCents = c.getLongSafe("limitCents", 0L),
                                    alertThresholdPercent = c.getIntSafe("alertThresholdPercent", 80),
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = id,
                                rawSyncUuid = rawUuid,
                                categorySyncUuid = null
                            )
                        )
                    }
                }
            }

            if (tableExists(importedDb, "goal_contributions")) {
                importedDb.rawQuery("SELECT * FROM goal_contributions", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val gId = c.getLongSafe("goalId", 0L)
                        val amt = c.getLongSafe("amountCents", 0L)
                        if (gId > 0L && amt > 0L) {
                            val ts = c.getLongSafe("timestampMillis", 0L)
                            val rawUuid = c.getNullableString("syncUuid")
                            goalContributions.add(
                                ParsedGoalContributionRecord(
                                    entity = GoalContribution(
                                        id = id,
                                        goalId = gId,
                                        amountCents = amt,
                                        timestampMillis = ts,
                                        notes = c.getNullableString("notes"),
                                        createdAtMillis = c.getLongSafe("createdAtMillis", ts),
                                        syncUuid = rawUuid.orEmpty()
                                    ),
                                    backupRowId = id,
                                    rawSyncUuid = rawUuid,
                                    goalSyncUuid = null
                                )
                            )
                        }
                    }
                }
            }

            if (tableExists(importedDb, "financial_goals")) {
                importedDb.rawQuery("SELECT * FROM financial_goals", null).use { c ->
                    while (c.moveToNext()) {
                        val gId = c.getLongSafe("id", 0L)
                        val rawUuid = c.getNullableString("syncUuid")
                        val goalTitle = c.getNullableString("title") ?: c.getStringSafe("name", "Meta")
                        val saved = c.getLongSafe("savedCents", 0L)
                        val initialSaved = c.getNullableLong("initialSavedCents")
                            ?: if (goalContributions.none { it.entity.goalId == gId }) saved else 0L
                        goals.add(
                            ParsedFinancialGoalRecord(
                                entity = FinancialGoal(
                                    id = gId,
                                    title = goalTitle,
                                    targetCents = c.getLongSafe("targetCents", 0L),
                                    savedCents = saved,
                                    initialSavedCents = initialSaved,
                                    deadlineDate = c.getNullableLong("deadlineDate") ?: c.getNullableLong("targetDateMillis"),
                                    icon = c.getStringSafe("icon", "🎯"),
                                    color = c.getStringSafe("color", "#7654D6"),
                                    notes = c.getNullableString("notes"),
                                    isCompleted = c.getIntSafe("isCompleted", 0) != 0,
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = gId,
                                rawSyncUuid = rawUuid
                            )
                        )
                    }
                }
            }

            if (tableExists(importedDb, "expense_split_participants")) {
                importedDb.rawQuery("SELECT * FROM expense_split_participants", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val expId = c.getLongSafe("expenseId", 0L)
                        val pName = c.getStringSafe("participantName", "").trim()
                        if (expId > 0L && pName.isNotEmpty()) {
                            val rawUuid = c.getNullableString("syncUuid")
                            splitParticipants.add(
                                ParsedSplitParticipantRecord(
                                    entity = ExpenseSplitParticipant(
                                        id = id,
                                        expenseId = expId,
                                        participantName = pName,
                                        isPayer = c.getIntSafe("isPayer", 0) != 0,
                                        shareBasisPoints = c.getIntSafe("shareBasisPoints", 5000),
                                        amountCents = c.getLongSafe("amountCents", 0L),
                                        isSettled = c.getIntSafe("isSettled", 0) != 0,
                                        settledAtMillis = c.getNullableLong("settledAtMillis"),
                                        notes = c.getNullableString("notes"),
                                        syncUuid = rawUuid.orEmpty()
                                    ),
                                    backupRowId = id,
                                    rawSyncUuid = rawUuid,
                                    expenseSyncUuid = null
                                )
                            )
                        }
                    }
                }
            }

            if (tableExists(importedDb, "payment_methods")) {
                importedDb.rawQuery("SELECT * FROM payment_methods", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLongSafe("id", 0L)
                        val rawUuid = c.getNullableString("syncUuid")
                        paymentMethods.add(
                            ParsedPaymentMethodRecord(
                                entity = PaymentMethodConfig(
                                    id = id,
                                    code = c.getStringSafe("code", "pix_debit"),
                                    label = c.getStringSafe("label", "PIX / Débito"),
                                    icon = c.getStringSafe("icon", "⚡"),
                                    isCardBased = c.getIntSafe("isCardBased", 0) != 0,
                                    isSplitPartner = c.getIntSafe("isSplitPartner", 0) != 0,
                                    isEnabled = c.getIntSafe("isEnabled", 1) != 0,
                                    syncUuid = rawUuid.orEmpty()
                                ),
                                backupRowId = id,
                                rawSyncUuid = rawUuid
                            )
                        )
                    }
                }
            }
        } finally {
            try {
                importedDb?.close()
            } catch (_: Exception) {
            }
            tempInspectFile.delete()
            File("${tempInspectFile.absolutePath}-wal").delete()
            File("${tempInspectFile.absolutePath}-shm").delete()
        }

        if (categories.isEmpty() && expenses.isEmpty() && incomes.isEmpty() && creditCards.isEmpty()) {
            return null to BackupOperationResult(false, "O banco .db selecionado não possui dados compatíveis.")
        }

        val snapshot = ParsedBackupSnapshot(
            sourceFormat = BackupFormat.SQLITE_DB,
            schemaVersion = schemaVersion,
            exportedAt = null,
            exportedDate = null,
            exporterDeviceId = exporterDeviceId,
            exporterOpSeq = exporterOpSeq,
            hasCausalMetadata = hasCausalMetadata,
            categories = categories,
            creditCards = creditCards,
            paymentMethods = paymentMethods,
            expenses = expenses,
            splitParticipants = splitParticipants,
            incomes = incomes,
            reminders = reminders,
            budgets = budgets,
            goals = goals,
            goalContributions = goalContributions,
            entityRevisions = revisionsMap,
            syncTombstones = tombstonesList
        )
        return snapshot to null
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().ifEmpty { null }
    }

    private fun tableExists(db: SQLiteDatabase, tableName: String): Boolean {
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(tableName)
        ).use { cursor ->
            return cursor.moveToFirst()
        }
    }

    private fun Cursor.getStringSafe(col: String, fallback: String): String {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) ?: fallback else fallback
    }

    private fun Cursor.getNullableString(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx)?.ifBlank { null } else null
    }

    private fun Cursor.getLongSafe(col: String, fallback: Long): Long {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else fallback
    }

    private fun Cursor.getNullableLong(col: String): Long? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else null
    }

    private fun Cursor.getIntSafe(col: String, fallback: Int): Int {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else fallback
    }

    private fun Cursor.getNullableInt(col: String): Int? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else null
    }

    private fun Cursor.getDoubleSafe(col: String, fallback: Double): Double {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getDouble(idx) else fallback
    }
}
