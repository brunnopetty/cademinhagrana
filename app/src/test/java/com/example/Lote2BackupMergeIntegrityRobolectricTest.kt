package com.example

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.database.AppDatabase
import com.example.database.BackupConflictType
import com.example.database.BackupFormat
import com.example.database.CanonicalEntityHasher
import com.example.database.CausalLineageEngine
import com.example.database.ConcurrentLocalModificationException
import com.example.database.ConflictResolutionChoice
import com.example.database.DatabaseBackupManager
import com.example.database.FinanceRepository
import com.example.database.FinanceViewModel
import com.example.database.FinancialGoal
import com.example.database.LegacySyncPrefsMigrator
import com.example.database.LinkedAliasesPayload
import com.example.database.SyncEntityType
import com.example.database.SyncRevisionTracker
import com.example.database.TypedIdentityResolutionTable
import com.example.database.effectiveCents
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.PtBrDateUtils
import com.example.ui.components.BackupMergeConflictDialog
import com.example.ui.theme.FinanceAppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Lote2BackupMergeIntegrityRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun newInMemoryDb(context: Context): AppDatabase {
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private fun newPhysicalDb(context: Context, name: String): Pair<AppDatabase, File> {
        val dbFile = context.getDatabasePath(name)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10
            )
            .allowMainThreadQueries()
            .build()
        return db to dbFile
    }

    private fun assertZeroForeignKeyViolations(db: AppDatabase) {
        val writable = db.openHelper.writableDatabase
        writable.query("PRAGMA foreign_key_check").use { cursor ->
            if (cursor.moveToFirst()) {
                val table = cursor.getString(0)
                val rowId = cursor.getLong(1)
                val parent = cursor.getString(2)
                fail("SQLite PRAGMA foreign_key_check violation: table=$table rowId=$rowId parent=$parent")
            }
        }
    }

    // =========================================================================
    // 1. UNICIDADE DE TOKENS ("rev:writerDeviceId:writerOpSeq"), MONOTONICIDADE & ROLLBACK
    // =========================================================================

    @Test
    fun `test01 same logical rev after restore produces distinct indivisible tokens via localOpSeq and detects conflict`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = newInMemoryDb(context)
        try {
            val repoA = FinanceRepository(dbA)
            val backupMgrA = DatabaseBackupManager(context, dbA)
            val catId = repoA.insertCategory("Moradia", "🏠", "#FF1976D2", "expense")
            val nov10 = PtBrDateUtils.parseDdMmYyyy("10-11-2026")!!

            repoA.insertExpense(
                description = "Conta de Luz",
                invoiceName = null,
                amount = 180.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = nov10,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            val initialExp = dbA.expenseDao().getAllExpenses().first().single()

            // Snapshot S0 at rev = 1
            val (snapshotS0Json, _) = backupMgrA.buildJsonBackupPayload()

            // Branch 1 on devA: edit to R$ 195,00 (rev = 2, token = "2:<devA>:<op1>")
            repoA.updateExpenseFull(initialExp.copy(amount = 195.00, amountCents = 19_500L))
            val branch1Rev = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, initialExp.syncUuid)!!
            assertEquals(2L, branch1Rev.rev)
            val (branch1BackupJson, _) = backupMgrA.buildJsonBackupPayload()

            // Restore S0 (replaceExisting = true) on the SAME devA installation!
            val restoreRes = backupMgrA.importFromJsonText(snapshotS0Json, replaceExisting = true)
            assertTrue(restoreRes.success)

            // Branch 2 on devA: edit to R$ 210,00 (ALSO rev = 2 on the SAME devA, but higher localOpSeq!)
            val restoredExp = dbA.expenseDao().getExpenseBySyncUuid(initialExp.syncUuid)!!
            repoA.updateExpenseFull(restoredExp.copy(amount = 210.00, amountCents = 21_000L))
            val branch2Rev = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, initialExp.syncUuid)!!
            assertEquals(2L, branch2Rev.rev)
            assertEquals(branch1Rev.writerDeviceId, branch2Rev.writerDeviceId)
            assertTrue(branch2Rev.writerOpSeq > branch1Rev.writerOpSeq)
            assertNotEquals(branch1Rev.currentToken, branch2Rev.currentToken)

            // Merging Branch 1 into Branch 2 MUST detect CONCURRENT_MODIFICATION (not false idempotency!)
            val mergeRes = backupMgrA.importFromJsonText(branch1BackupJson, replaceExisting = false)
            assertFalse(mergeRes.success)
            assertTrue(mergeRes.requiresConflictResolution)
            val plan = mergeRes.pendingMergePlan!!
            assertEquals(1, plan.conflicts.size)
            assertEquals(BackupConflictType.CONCURRENT_MODIFICATION, plan.conflicts.single().conflictType)

            // Confirm zero writes happened before explicit resolution
            assertEquals(21_000L, dbA.expenseDao().getExpenseBySyncUuid(initialExp.syncUuid)!!.effectiveCents)
        } finally {
            dbA.close()
        }
    }

    @Test
    fun `test02 localOpSeq never regresses and local deviceId is never overwritten after JSON and SQLite full restore`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dbLocal, localFile) = newPhysicalDb(context, "test02_local.db")
        val (dbRemote, remoteFile) = newPhysicalDb(context, "test02_remote.db")
        val sqliteExportFile = File(context.cacheDir, "test02_remote_export.db")
        try {
            val localRepo = FinanceRepository(dbLocal)
            val remoteRepo = FinanceRepository(dbRemote)
            val localBackup = DatabaseBackupManager(context, dbLocal)
            val remoteBackup = DatabaseBackupManager(context, dbRemote)

            val catL = localRepo.insertCategory("Alimentação", "🍔", "#FFE53935", "expense")
            // Capture an early snapshot of dbLocal when localOpSeq is small
            val (earlyOwnJson, _) = localBackup.buildJsonBackupPayload()
            val originalDeviceId = dbLocal.syncMetadataDao().getMetadata()!!.deviceId
            val earlyOpSeq = dbLocal.syncMetadataDao().getMetadata()!!.localOpSeq

            // Advance localOpSeq significantly on dbLocal
            repeat(12) { idx ->
                localRepo.insertExpense(
                    description = "Lanche #$idx",
                    invoiceName = null,
                    amount = 20.0 + idx,
                    categoryId = catL,
                    paymentMethod = "pix_debit",
                    date = 1762268400000L,
                    isRecurring = false,
                    isInstallment = false,
                    totalInstallments = null
                )
            }
            val highLocalOpSeq = dbLocal.syncMetadataDao().getMetadata()!!.localOpSeq
            assertTrue(highLocalOpSeq > earlyOpSeq + 10L)

            // 1. Restore older JSON backup of the SAME device -> localOpSeq MUST NOT regress!
            assertTrue(localBackup.importFromJsonText(earlyOwnJson, replaceExisting = true).success)
            val metaAfterEarlyRestore = dbLocal.syncMetadataDao().getMetadata()!!
            assertEquals(originalDeviceId, metaAfterEarlyRestore.deviceId)
            assertTrue(metaAfterEarlyRestore.localOpSeq > highLocalOpSeq)

            // 2. Restore JSON backup from ANOTHER device (dbRemote) with huge exporterOpSeq -> deviceId stays originalDeviceId!
            val catR = remoteRepo.insertCategory("Viagem", "✈️", "#FF3949AB", "expense")
            remoteRepo.insertExpense(
                description = "Passagem Aérea",
                invoiceName = null,
                amount = 950.0,
                categoryId = catR,
                paymentMethod = "pix_debit",
                date = 1762268400000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            dbRemote.withTransaction {
                dbRemote.syncMetadataDao().updateLocalOpSeq(9_999L)
            }
            val remoteDeviceId = dbRemote.syncMetadataDao().getMetadata()!!.deviceId
            assertNotEquals(originalDeviceId, remoteDeviceId)

            val (remoteJson, _) = remoteBackup.buildJsonBackupPayload()
            val seqBeforeRemoteJson = dbLocal.syncMetadataDao().getMetadata()!!.localOpSeq
            assertTrue(localBackup.importFromJsonText(remoteJson, replaceExisting = true).success)
            val metaAfterRemoteJson = dbLocal.syncMetadataDao().getMetadata()!!
            assertEquals(originalDeviceId, metaAfterRemoteJson.deviceId)
            assertTrue(metaAfterRemoteJson.localOpSeq > seqBeforeRemoteJson)

            // 3. Export physical SQLite .db from dbRemote and restore into dbLocal -> deviceId STILL stays originalDeviceId!
            val exportSqliteRes = remoteBackup.exportToUri(Uri.fromFile(sqliteExportFile), BackupFormat.SQLITE_DB)
            assertTrue(exportSqliteRes.message, exportSqliteRes.success)
            val seqBeforeSqlite = dbLocal.syncMetadataDao().getMetadata()!!.localOpSeq
            val importSqliteRes = localBackup.importFromSqliteFile(sqliteExportFile, replaceExisting = true)
            assertTrue(importSqliteRes.message, importSqliteRes.success)
            val metaAfterSqlite = dbLocal.syncMetadataDao().getMetadata()!!
            assertEquals(originalDeviceId, metaAfterSqlite.deviceId)
            assertTrue(metaAfterSqlite.localOpSeq > seqBeforeSqlite)
        } finally {
            dbLocal.close()
            dbRemote.close()
            localFile.delete()
            remoteFile.delete()
            sqliteExportFile.delete()
        }
    }

    @Test
    fun `test03 transaction rollback reverts financial row entity_revisions and localOpSeq atomically without advancing counter`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newInMemoryDb(context)
        try {
            val repo = FinanceRepository(db)
            val catId = repo.insertCategory("Saúde", "💊", "#FFD81B60", "expense")
            val metaBefore = db.syncMetadataDao().getMetadata()!!
            val expCountBefore = db.expenseDao().getAllExpenses().first().size
            val revCountBefore = db.syncMetadataDao().getAllRevisions().size

            try {
                db.withTransaction {
                    val tracker = SyncRevisionTracker(db)
                    val expUuid = "rollback-exp-uuid-001"
                    db.expenseDao().insertExpense(
                        com.example.database.Expense(
                            description = "Compra Abortada",
                            amount = 120.0,
                            amountCents = 12_000L,
                            categoryId = catId,
                            paymentMethod = "pix_debit",
                            date = 1762268400000L,
                            month = "2026-11",
                            syncUuid = expUuid
                        )
                    )
                    tracker.recordCreationInTransaction(
                        entityType = SyncEntityType.EXPENSE,
                        syncUuid = expUuid,
                        contentHash = "ch1:dummy"
                    )
                    throw IllegalStateException("Falha simulada no meio da transação Room")
                }
                fail("Esperava exceção para acionar rollback")
            } catch (_: IllegalStateException) {
                // expected rollback
            }

            val metaAfter = db.syncMetadataDao().getMetadata()!!
            assertEquals(metaBefore.localOpSeq, metaAfter.localOpSeq)
            assertEquals(metaBefore.deviceId, metaAfter.deviceId)
            assertEquals(expCountBefore, db.expenseDao().getAllExpenses().first().size)
            assertEquals(revCountBefore, db.syncMetadataDao().getAllRevisions().size)
            assertNull(db.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, "rollback-exp-uuid-001"))
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 2. ANCESTRAIS ESTRITOS IRREFLEXIVOS, JANELA DE 32 TOKENS E EDIÇÕES CONCORRENTES
    // =========================================================================

    @Test
    fun `test04 strict ancestorTokensJson never contains currentToken or deleteToken across creation edits and 32-token truncation`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = newInMemoryDb(context)
        val dbB = newInMemoryDb(context)
        try {
            val repoA = FinanceRepository(dbA)
            val backupA = DatabaseBackupManager(context, dbA)
            val backupB = DatabaseBackupManager(context, dbB)

            val catId = repoA.insertCategory("Educação", "📚", "#FF5E35B1", "expense")
            repoA.insertExpense(
                description = "Curso Kotlin",
                invoiceName = null,
                amount = 100.0,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = 1762268400000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            var exp = dbA.expenseDao().getAllExpenses().first().single()

            // Initial creation: strict ancestors MUST be empty ("[]") and NOT contain t1
            val rev1 = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)!!
            val t1 = rev1.currentToken
            val anc1 = CausalLineageEngine.parseStrictAncestors(rev1.ancestorTokensJson)
            assertTrue(anc1.isEmpty())
            assertFalse(t1 in anc1)

            // Sync rev1 to dbB so dbB stays at t1 while dbA performs > 32 edits
            val (jsonRev1, _) = backupA.buildJsonBackupPayload()
            assertTrue(backupB.importFromJsonText(jsonRev1, replaceExisting = true).success)

            // 1st edit on dbA: ancestors == [t1], currentToken == t2, t2 !in ancestors
            exp = dbA.expenseDao().getExpenseBySyncUuid(exp.syncUuid)!!
            repoA.updateExpenseFull(exp.copy(amount = 101.0, amountCents = 10_100L))
            val rev2 = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)!!
            val t2 = rev2.currentToken
            val anc2 = CausalLineageEngine.parseStrictAncestors(rev2.ancestorTokensJson)
            assertEquals(listOf(t1), anc2)
            assertFalse(t2 in anc2)

            // 2nd edit on dbA: ancestors == [t1, t2], currentToken == t3, t3 !in ancestors
            exp = dbA.expenseDao().getExpenseBySyncUuid(exp.syncUuid)!!
            repoA.updateExpenseFull(exp.copy(amount = 102.0, amountCents = 10_200L))
            val rev3 = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)!!
            val t3 = rev3.currentToken
            val anc3 = CausalLineageEngine.parseStrictAncestors(rev3.ancestorTokensJson)
            assertEquals(listOf(t1, t2), anc3)
            assertFalse(t3 in anc3)

            // Perform 33 more edits (total 35 edits -> rev = 36) to exceed MAX_ANCESTOR_TOKENS = 32
            for (step in 3..35) {
                val cur = dbA.expenseDao().getExpenseBySyncUuid(exp.syncUuid)!!
                val cents = 10_000L + (step * 100L)
                repoA.updateExpenseFull(cur.copy(amount = cents / 100.0, amountCents = cents))
                val r = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)!!
                val rawArr = JSONArray(r.ancestorTokensJson)
                val rawList = (0 until rawArr.length()).map { rawArr.getString(it) }
                assertFalse("currentToken nunca deve aparecer em ancestorTokensJson", r.currentToken in rawList)
                assertTrue(rawList.size <= CausalLineageEngine.MAX_ANCESTOR_TOKENS)
            }

            val rev36 = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, exp.syncUuid)!!
            val anc36 = CausalLineageEngine.parseStrictAncestors(rev36.ancestorTokensJson)
            assertEquals(32, anc36.size)
            assertTrue(rev36.historyTruncated)
            assertFalse("t1 foi rotacionado para fora da janela de 32 tokens", t1 in anc36)

            // Merging rev36 into dbB (which is still at t1, now evicted from anc36) MUST emit ANCESTRY_UNPROVEN_OR_TRUNCATED
            val (jsonRev36, _) = backupA.buildJsonBackupPayload()
            val mergeTruncated = backupB.importFromJsonText(jsonRev36, replaceExisting = false)
            assertFalse(mergeTruncated.success)
            assertTrue(mergeTruncated.requiresConflictResolution)
            assertEquals(
                BackupConflictType.ANCESTRY_UNPROVEN_OR_TRUNCATED,
                mergeTruncated.pendingMergePlan!!.conflicts.single().conflictType
            )

            // Finally delete on dbA and verify tombstone irreflexivity (deleteToken !in ancestorTokensJson)
            val latestOnA = dbA.expenseDao().getExpenseBySyncUuid(exp.syncUuid)!!
            repoA.deleteExpenseWithReminderCleanup(latestOnA.id)
            val tomb = dbA.syncMetadataDao().getTombstone(SyncEntityType.EXPENSE.name, exp.syncUuid)!!
            val rawTombArr = JSONArray(tomb.ancestorTokensJson)
            val rawTombTokens = (0 until rawTombArr.length()).map { rawTombArr.getString(it) }
            assertFalse(tomb.deleteToken in rawTombTokens)
            assertTrue(rev36.currentToken in rawTombTokens)
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun `test05 two independent edits on different devices trigger CONCURRENT_MODIFICATION ignoring higher rev and wall-clock`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = newInMemoryDb(context)
        val dbB = newInMemoryDb(context)
        try {
            val repoA = FinanceRepository(dbA)
            val repoB = FinanceRepository(dbB)
            val backupA = DatabaseBackupManager(context, dbA)
            val backupB = DatabaseBackupManager(context, dbB)

            val catIdA = repoA.insertCategory("Lazer", "🎮", "#FF00897B", "expense")
            repoA.insertExpense(
                description = "Cinema",
                invoiceName = null,
                amount = 60.0,
                categoryId = catIdA,
                paymentMethod = "pix_debit",
                date = 1762268400000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            val expUuid = dbA.expenseDao().getAllExpenses().first().single().syncUuid
            val (baseJson, _) = backupA.buildJsonBackupPayload()
            assertTrue(backupB.importFromJsonText(baseJson, replaceExisting = true).success)

            // Device A makes 1 edit (rev = 2)
            val expA = dbA.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoA.updateExpenseFull(expA.copy(description = "Cinema IMAX", amount = 75.0, amountCents = 7_500L))

            // Device B makes 3 edits (rev = 4) AND has a future updatedAtMillis (+5 hours)
            var expB = dbB.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoB.updateExpenseFull(expB.copy(amount = 65.0, amountCents = 6_500L))
            expB = dbB.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoB.updateExpenseFull(expB.copy(amount = 70.0, amountCents = 7_000L))
            expB = dbB.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoB.updateExpenseFull(expB.copy(description = "Cinema VIP", amount = 90.0, amountCents = 9_000L))
            dbB.withTransaction {
                val rB = dbB.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, expUuid)!!
                dbB.syncMetadataDao().upsertRevision(rB.copy(updatedAtMillis = System.currentTimeMillis() + 18_000_000L))
            }

            val (jsonB, _) = backupB.buildJsonBackupPayload()
            val mergeOnA = backupA.importFromJsonText(jsonB, replaceExisting = false)
            assertFalse(mergeOnA.success)
            assertTrue(mergeOnA.requiresConflictResolution)
            val conflict = mergeOnA.pendingMergePlan!!.conflicts.single()
            assertEquals(BackupConflictType.CONCURRENT_MODIFICATION, conflict.conflictType)

            // Device A was NOT overwritten despite Device B having higher rev=4 and +5h timestamp!
            assertEquals(7_500L, dbA.expenseDao().getExpenseBySyncUuid(expUuid)!!.effectiveCents)
            assertEquals("Cinema IMAX", dbA.expenseDao().getExpenseBySyncUuid(expUuid)!!.description)
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    // =========================================================================
    // 3. LINK_TO_EXISTING + RESOLUÇÃO CAUSAL DE LINKEDALIASESJSON (TESTS 06..09)
    // =========================================================================

    private fun buildSampleLegacyV6Json(
        exportedAt: Long = 1762000000000L,
        expensesArray: JSONArray
    ): String {
        return JSONObject().apply {
            put("backupFormat", "cade_minha_grana_room_backup")
            put("schemaVersion", 6)
            put("exportedAt", exportedAt)
            put("categories", JSONArray().put(JSONObject().apply {
                put("id", 10L)
                put("name", "Restaurante")
                put("icon", "🍽️")
                put("color", "#FFFF7043")
                put("type", "expense")
            }))
            put("expenses", expensesArray)
            put("incomes", JSONArray())
        }.toString()
    }

    @Test
    fun `test06_07_08_09 LinkToExisting resolves incoming derived alias without duplicating emits causal conflict and converges preserving U_auth`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = newInMemoryDb(context)
        val dbAApplyClone = newInMemoryDb(context)
        val dbB = newInMemoryDb(context)
        try {
            val repoA = FinanceRepository(dbA)
            val repoB = FinanceRepository(dbB)
            val backupA = DatabaseBackupManager(context, dbA)
            val backupAApplyClone = DatabaseBackupManager(context, dbAApplyClone)
            val backupB = DatabaseBackupManager(context, dbB)

            val dinnerDate = PtBrDateUtils.parseDdMmYyyy("04-11-2026")!!
            val catAId = repoA.insertCategory("Restaurante", "🍽️", "#FFFF7043", "expense")

            // Device A creates an authoritative expense manually (U_auth)
            repoA.insertExpense(
                description = "Jantar Aniversário",
                invoiceName = null,
                amount = 240.00,
                categoryId = catAId,
                paymentMethod = "pix_debit",
                date = dinnerDate,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                notes = "Nota local A"
            )
            val authExp = dbA.expenseDao().getAllExpenses().first().single()
            val uAuth = authExp.syncUuid
            val originalLocalId = authExp.id

            // Legacy v6 JSON containing the matching purchase (no syncUuid -> derives U_deriv)
            val v6Json = buildSampleLegacyV6Json(
                exportedAt = 1762300000000L,
                expensesArray = JSONArray().put(JSONObject().apply {
                    put("id", 99L)
                    put("description", "Jantar Aniversário")
                    put("amount", 240.00)
                    put("categoryId", 10L)
                    put("paymentMethod", "pix_debit")
                    put("date", dinnerDate)
                    put("month", "2026-11")
                })
            )

            // Device B (clean DB) imports the legacy v6 file -> receives deterministic U_deriv
            assertTrue(backupB.importFromJsonText(v6Json, replaceExisting = false).success)
            val derivExpOnB = dbB.expenseDao().getAllExpenses().first().single()
            val uDeriv = derivExpOnB.syncUuid
            assertNotEquals(uAuth, uDeriv)

            // Device A imports the same legacy v6 file -> AMBIGUOUS_LEGACY_MATCH -> user picks LinkToExisting(U_auth)
            val analyzeV6OnA = backupA.importFromJsonText(v6Json, replaceExisting = false)
            assertFalse(analyzeV6OnA.success)
            assertTrue(analyzeV6OnA.requiresConflictResolution)
            val ambConflict = analyzeV6OnA.pendingMergePlan!!.conflicts.single()
            assertEquals(BackupConflictType.AMBIGUOUS_LEGACY_MATCH, ambConflict.conflictType)

            val linkRes = backupA.executeMergePlanOrThrow(
                analyzeV6OnA.pendingMergePlan!!,
                mapOf(ambConflict.conflictId to ConflictResolutionChoice.LinkToExisting(targetLocalSyncUuid = uAuth))
            )
            assertTrue(linkRes.success)
            assertEquals(1, dbA.expenseDao().getAllExpenses().first().size)

            // Verify LinkToExisting stored U_deriv in linkedAliasesJson WITHOUT injecting "1:origin:..." into ancestorTokensJson!
            val revAfterLink = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, uAuth)!!
            val aliasesAfterLink = LinkedAliasesPayload.fromJsonString(revAfterLink.linkedAliasesJson)
            assertTrue(uDeriv in aliasesAfterLink.syncUuids)
            val strictAncAfterLink = CausalLineageEngine.parseStrictAncestors(revAfterLink.ancestorTokensJson)
            assertTrue("LinkToExisting nunca deve fabricar ancestralidade causal falsa", strictAncAfterLink.none { it.contains("origin:") })

            // Clone Device A's post-link state into dbAApplyClone so we can verify BOTH KeepLocal and ApplyBackup!
            val (stateAPostLinkJson, _) = backupA.buildJsonBackupPayload()
            assertTrue(backupAApplyClone.importFromJsonText(stateAPostLinkJson, replaceExisting = true).success)

            // Device B edits its record (which still uses syncUuid = U_deriv) -> rev=2, token="2:devB:...", ancestors=["1:origin:...:0"]
            repoB.updateExpenseFull(
                derivExpOnB.copy(
                    description = "Jantar Aniversário (Editado no B)",
                    amount = 265.00,
                    amountCents = 26_500L,
                    notes = "Com sobremesa"
                )
            )
            val revBEdited = dbB.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, uDeriv)!!
            val tokenB = revBEdited.currentToken
            val (v10FromBJson, _) = backupB.buildJsonBackupPayload()

            // TEST 6, 7 & 8: Device A merges v10 backup from Device B:
            // - U_deriv resolves via linkedAliasesJson to U_auth (resolvedViaAlias = true, autoInsertCount = 0)
            // - Absence of causal proof (tL !in A_R && tR !in A_L) emits CONCURRENT_MODIFICATION without auto-overwriting!
            val mergeV10OnA = backupA.importFromJsonText(v10FromBJson, replaceExisting = false)
            assertFalse(mergeV10OnA.success)
            assertTrue(mergeV10OnA.requiresConflictResolution)
            val planOnA = mergeV10OnA.pendingMergePlan!!
            assertEquals(0, planOnA.autoInsertCount)
            val aliasConflict = planOnA.conflicts.single()
            assertEquals(BackupConflictType.CONCURRENT_MODIFICATION, aliasConflict.conflictType)
            assertEquals(uAuth, aliasConflict.localSyncUuid)
            assertEquals(uDeriv, aliasConflict.incomingSyncUuid)
            assertTrue(aliasConflict.resolvedViaAlias)
            assertEquals(24_000L, dbA.expenseDao().getExpenseById(originalLocalId)!!.effectiveCents)

            // TEST 9A (KeepLocal): Preserves id = originalLocalId, syncUuid = uAuth, no 2nd row, unites tL and tR in strict ancestors
            val tokenABefore = revAfterLink.currentToken
            val resKeep = backupA.executeMergePlanOrThrow(
                planOnA,
                mapOf(aliasConflict.conflictId to ConflictResolutionChoice.KeepLocal)
            )
            assertTrue(resKeep.success)
            val allOnAAfterKeep = dbA.expenseDao().getAllExpenses().first()
            assertEquals(1, allOnAAfterKeep.size)
            assertEquals(originalLocalId, allOnAAfterKeep.single().id)
            assertEquals(uAuth, allOnAAfterKeep.single().syncUuid)
            assertEquals(24_000L, allOnAAfterKeep.single().effectiveCents)

            val convRevKeep = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, uAuth)!!
            val convAncKeep = CausalLineageEngine.parseStrictAncestors(convRevKeep.ancestorTokensJson)
            assertTrue(tokenABefore in convAncKeep)
            assertTrue(tokenB in convAncKeep)
            assertFalse(convRevKeep.currentToken in convAncKeep)

            // Re-merging v10FromBJson into dbA is now 100% idempotent (tR in A_L -> LocalStrictlyNewer -> 0 conflicts!)
            val remergeKeep = backupA.importFromJsonText(v10FromBJson, replaceExisting = false)
            assertTrue(remergeKeep.success)
            assertEquals(1, dbA.expenseDao().getAllExpenses().first().size)

            // TEST 9B (ApplyBackup on clone): Updates U_auth IN PLACE (preserving syncUuid = uAuth and id!), no 2nd row!
            val cloneLocalExp = dbAApplyClone.expenseDao().getExpenseBySyncUuid(uAuth)!!
            val mergeV10OnClone = backupAApplyClone.importFromJsonText(v10FromBJson, replaceExisting = false)
            val cloneConflict = mergeV10OnClone.pendingMergePlan!!.conflicts.single()
            val resApply = backupAApplyClone.executeMergePlanOrThrow(
                mergeV10OnClone.pendingMergePlan!!,
                mapOf(cloneConflict.conflictId to ConflictResolutionChoice.ApplyBackup)
            )
            assertTrue(resApply.success)
            val allOnClone = dbAApplyClone.expenseDao().getAllExpenses().first()
            assertEquals(1, allOnClone.size)
            assertEquals(cloneLocalExp.id, allOnClone.single().id)
            assertEquals(uAuth, allOnClone.single().syncUuid)
            assertEquals(26_500L, allOnClone.single().effectiveCents)
            assertEquals("Jantar Aniversário (Editado no B)", allOnClone.single().description)

            val convRevApply = dbAApplyClone.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, uAuth)!!
            val convAncApply = CausalLineageEngine.parseStrictAncestors(convRevApply.ancestorTokensJson)
            assertTrue(tokenABefore in convAncApply)
            assertTrue(tokenB in convAncApply)
            assertFalse(convRevApply.currentToken in convAncApply)

            // Reverse sync: exporting v10 from dbAApplyClone back into Device B resolves U_auth -> U_deriv without duplicating on B!
            val (convergedFromAJson, _) = backupAApplyClone.buildJsonBackupPayload()
            val reverseOnB = backupB.importFromJsonText(convergedFromAJson, replaceExisting = false)
            assertTrue(reverseOnB.success)
            assertEquals(1, dbB.expenseDao().getAllExpenses().first().size)
        } finally {
            dbA.close()
            dbAApplyClone.close()
            dbB.close()
        }
    }

    // =========================================================================
    // 4. REMAPEAMENTO TIPADO DE FKs POR SYNCENTITYTYPE E PRAGMA FOREIGN_KEY_CHECK (TESTS 10..13)
    // =========================================================================

    @Test
    fun `test10_11_12_13 typed FK resolution remaps child splits and reminders via EXPENSE alias without leaking to card or category and passes foreign_key_check`() = runBlocking {
        // Direct unit check of partition isolation even with colliding raw UUID strings across distinct entity types
        val table = TypedIdentityResolutionTable()
        val collidingUuid = "shared-uuid-string-for-partition-isolation-test"
        table.registerAliasResolution(SyncEntityType.EXPENSE, collidingUuid, "exp-canonical-auth", 500L)
        table.registerCanonicalLocalId(SyncEntityType.CREDIT_CARD, collidingUuid, 77L)
        table.registerCanonicalLocalId(SyncEntityType.CATEGORY, collidingUuid, 33L)

        assertEquals("exp-canonical-auth", table.resolveCanonicalUuid(SyncEntityType.EXPENSE, collidingUuid))
        assertEquals(500L, table.resolveLocalRowId(SyncEntityType.EXPENSE, collidingUuid))
        // CREDIT_CARD and CATEGORY partitions MUST NOT be affected by EXPENSE alias!
        assertEquals(collidingUuid, table.resolveCanonicalUuid(SyncEntityType.CREDIT_CARD, collidingUuid))
        assertEquals(77L, table.resolveLocalRowId(SyncEntityType.CREDIT_CARD, collidingUuid))
        assertEquals(collidingUuid, table.resolveCanonicalUuid(SyncEntityType.CATEGORY, collidingUuid))
        assertEquals(33L, table.resolveLocalRowId(SyncEntityType.CATEGORY, collidingUuid))

        // Full end-to-end DB merge test covering simultaneous aliases (CATEGORY, CREDIT_CARD, EXPENSE) + child FKs + GoalContributions + PRAGMA foreign_key_check
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (dbA, fileA) = newPhysicalDb(context, "test10_deviceA.db")
        val (dbB, fileB) = newPhysicalDb(context, "test10_deviceB.db")
        try {
            val repoA = FinanceRepository(dbA)
            val repoB = FinanceRepository(dbB)
            val backupA = DatabaseBackupManager(context, dbA)
            val backupB = DatabaseBackupManager(context, dbB)

            val dateMillis = PtBrDateUtils.parseDdMmYyyy("08-11-2026")!!

            // Device A creates authoritative Category K_auth, CreditCard C_auth, Expense E_auth, and FinancialGoal G_auth + Contribution
            val catAuthId = repoA.insertCategory("Mercado Mensal", "🛒", "#FF43A047", "expense")
            val catAuth = dbA.categoryDao().getCategoryById(catAuthId)!!
            repoA.insertCreditCard(name = "Cartão Família", color = "#FF6A1B9A", closingDay = 8, dueDay = 15, creditLimitCents = 800_000L)
            val cardAuth = dbA.creditCardDao().getAllCreditCards().first().single { it.name == "Cartão Família" }

            // Also add an UNALIASED category & card on Device A to verify Test 11 (unaliased card & category remain untouched)
            val unaliasedCatId = repoA.insertCategory("Farmácia Pura", "⚕️", "#FF00ACC1", "expense")
            repoA.insertCreditCard(name = "Cartão Pessoal Intocado", color = "#FF283593", closingDay = 5, dueDay = 12, creditLimitCents = 400_000L)
            val unaliasedCard = dbA.creditCardDao().getAllCreditCards().first().single { it.name == "Cartão Pessoal Intocado" }

            repoA.insertExpense(
                description = "Compra Atacadão",
                invoiceName = null,
                amount = 400.00,
                categoryId = catAuthId,
                paymentMethod = "credit_card",
                date = dateMillis,
                creditCardId = cardAuth.id,
                creditCardName = cardAuth.name,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            val expAuth = dbA.expenseDao().getAllExpenses().first().single()

            val goalIdA = repoA.saveFinancialGoal(
                FinancialGoal(
                    title = "Fundo Viagem",
                    targetCents = 500_000L,
                    savedCents = 100_000L,
                    initialSavedCents = 100_000L
                )
            )
            val contribIdA = repoA.addGoalContribution(goalIdA, 50_000L, dateMillis, "Aporte 1")
            assertEquals(150_000L, dbA.financialGoalDao().getGoalById(goalIdA)!!.savedCents)

            // Sync Goal + Contribution to Device B first so Device B can edit the contribution amount!
            val (goalSyncJson, _) = backupA.buildJsonBackupPayload()
            assertTrue(backupB.importFromJsonText(goalSyncJson, replaceExisting = true).success)

            // Now wipe only categories/cards/expenses on B and import a legacy v6 snapshot to establish K_deriv, C_deriv, E_deriv!
            val v6WithCardCatExp = JSONObject().apply {
                put("backupFormat", "cade_minha_grana_room_backup")
                put("schemaVersion", 6)
                put("exportedAt", 1762555000000L)
                put("categories", JSONArray().put(JSONObject().apply {
                    put("id", 70L)
                    put("name", "Mercado Mensal")
                    put("icon", "🛍️") // customized icon so catalog triggers explicit link or match
                    put("color", "#FF43A047")
                    put("type", "expense")
                }))
                put("creditCards", JSONArray().put(JSONObject().apply {
                    put("id", 80L)
                    put("name", "Cartão Família")
                    put("color", "#FF6A1B9A")
                    put("closingDay", 9) // slightly different closingDay -> legacy catalog link choice
                    put("dueDay", 15)
                    put("creditLimitCents", 800_000L)
                }))
                put("expenses", JSONArray().put(JSONObject().apply {
                    put("id", 90L)
                    put("description", "Compra Atacadão")
                    put("amount", 400.00)
                    put("categoryId", 70L)
                    put("paymentMethod", "credit_card")
                    put("creditCardId", 80L)
                    put("creditCardName", "Cartão Família")
                    put("date", dateMillis)
                    put("month", repoA.getAllocatedMonth(dateMillis, "credit_card", closingDay = 8))
                }))
                put("incomes", JSONArray())
            }.toString()

            // Create a clean third DB (dbLegacyPeer) that imports v6WithCardCatExp cleanly, adds SplitParticipant + ExpenseReminder to E_deriv, and exports v10!
            val (dbLegacyPeer, filePeer) = newPhysicalDb(context, "test10_peer.db")
            try {
                val repoPeer = FinanceRepository(dbLegacyPeer)
                val backupPeer = DatabaseBackupManager(context, dbLegacyPeer)
                assertTrue(backupPeer.importFromJsonText(v6WithCardCatExp, replaceExisting = true).success)

                val peerExp = dbLegacyPeer.expenseDao().getAllExpenses().first().single()
                val eDeriv = peerExp.syncUuid
                assertNotEquals(expAuth.syncUuid, eDeriv)

                // On Peer, attach 2 ExpenseSplitParticipants (one settled!) AND an ExpenseReminder to E_deriv!
                val calcSplits = ExpenseSplitCalculator.buildEqualSplit(
                    expenseId = peerExp.id,
                    totalCents = peerExp.effectiveCents,
                    participantNames = listOf("Brunno", "Poli"),
                    payerIndex = 0
                )
                repoPeer.updateExpenseFull(
                    updated = peerExp,
                    splitParticipants = calcSplits
                )
                val poliSplitOnPeer = dbLegacyPeer.expenseSplitDao().getParticipantsForExpenseOnce(peerExp.id)
                    .single { !it.isPayer }
                repoPeer.setSplitParticipantSettled(poliSplitOnPeer.id, settled = true, settledAtMillis = dateMillis + 3_600_000L)
                repoPeer.saveReminder(
                    expenseId = peerExp.id,
                    reminderDay = 14,
                    reminderHour = 10,
                    reminderMinute = 30
                )

                // On Device A, link v6WithCardCatExp's K_deriv -> catAuth, C_deriv -> cardAuth, E_deriv -> expAuth!
                val v6AnalyzeOnA = backupA.importFromJsonText(v6WithCardCatExp, replaceExisting = false)
                assertTrue(v6AnalyzeOnA.requiresConflictResolution)
                val linkChoices = v6AnalyzeOnA.pendingMergePlan!!.conflicts.associate { c ->
                    val targetUuid = when (c.entityType) {
                        SyncEntityType.CATEGORY -> catAuth.syncUuid
                        SyncEntityType.CREDIT_CARD -> cardAuth.syncUuid
                        SyncEntityType.EXPENSE -> expAuth.syncUuid
                        else -> c.candidateOptions.first().localSyncUuid
                    }
                    c.conflictId to ConflictResolutionChoice.LinkToExisting(targetLocalSyncUuid = targetUuid)
                }
                assertTrue(backupA.executeMergePlanOrThrow(v6AnalyzeOnA.pendingMergePlan!!, linkChoices).success)

                // Now merge Peer's v10 backup (with SplitParticipants + Reminder pointing to E_deriv!) into Device A!
                val (peerV10Json, _) = backupPeer.buildJsonBackupPayload()
                val peerMergeOnA = backupA.importFromJsonText(peerV10Json, replaceExisting = false)
                if (peerMergeOnA.requiresConflictResolution) {
                    val keepMap = peerMergeOnA.pendingMergePlan!!.conflicts.associate {
                        it.conflictId to ConflictResolutionChoice.KeepLocal
                    }
                    assertTrue(backupA.executeMergePlanOrThrow(peerMergeOnA.pendingMergePlan!!, keepMap).success)
                } else {
                    assertTrue(peerMergeOnA.success)
                }

                // Verify Test 10: ExpenseSplitParticipants and ExpenseReminder were remapped to expAuth.id!
                val splitsOnA = dbA.expenseSplitDao().getParticipantsForExpenseOnce(expAuth.id)
                assertEquals(2, splitsOnA.size)
                val poliOnA = splitsOnA.single { it.participantName == "Poli" }
                assertTrue(poliOnA.isSettled)
                assertEquals(20_000L, poliOnA.amountCents)

                val reminderOnA = dbA.reminderDao().getReminderForExpense(expAuth.id)
                assertNotNull(reminderOnA)
                assertEquals(14, reminderOnA!!.reminderDay)
                assertEquals(10, reminderOnA.reminderHour)

                // Verify Test 11: Unaliased category & credit card on Device A remained 100% untouched!
                val checkUnaliasedCat = dbA.categoryDao().getCategoryById(unaliasedCatId)!!
                assertEquals("Farmácia Pura", checkUnaliasedCat.name)
                val checkUnaliasedCard = dbA.creditCardDao().getCreditCardById(unaliasedCard.id)!!
                assertEquals("Cartão Pessoal Intocado", checkUnaliasedCard.name)
                assertEquals(400_000L, checkUnaliasedCard.creditLimitCents)

                // Also edit GoalContribution on Device B (50_000L -> 85_000L) and merge into Device A:
                // savedCents MUST become 100_000L (initial) + 85_000L = 185_000L (never double-counting initialSavedCents!)
                val gcOnB = dbB.goalContributionDao().getAllContributions().first().single()
                repoB.updateGoalContribution(gcOnB.copy(amountCents = 85_000L, notes = "Aporte ajustado"))
                val (bGoalEditedJson, _) = backupB.buildJsonBackupPayload()
                val goalMergeRes = backupA.importFromJsonText(bGoalEditedJson, replaceExisting = false)
                if (goalMergeRes.requiresConflictResolution) {
                    val applyGoalChoices = goalMergeRes.pendingMergePlan!!.conflicts.associate {
                        it.conflictId to ConflictResolutionChoice.ApplyBackup
                    }
                    assertTrue(backupA.executeMergePlanOrThrow(goalMergeRes.pendingMergePlan!!, applyGoalChoices).success)
                } else {
                    assertTrue(goalMergeRes.success)
                }
                val updatedGoalOnA = dbA.financialGoalDao().getGoalById(goalIdA)!!
                assertEquals(100_000L, updatedGoalOnA.initialSavedCents)
                assertEquals(185_000L, updatedGoalOnA.savedCents)

                // Verify Test 13: Zero SQLite FK violations!
                assertZeroForeignKeyViolations(dbA)
            } finally {
                dbLegacyPeer.close()
                filePeer.delete()
            }
        } finally {
            dbA.close()
            dbB.close()
            fileA.delete()
            fileB.delete()
        }
    }

    // =========================================================================
    // 5. MIGRATION_9_10 EM BANCO FÍSICO V9 SEM DESTRUCTIVE FALLBACK (TEST 14)
    // =========================================================================

    @Test
    fun `test14 physical MIGRATION_9_10 preserves 100 percent of v9 financial records and creates sync tables`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test14_physical_v9_to_v10.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()

        val rawV9 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV9.execSQL("CREATE TABLE `credit_cards` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `color` TEXT NOT NULL, `closingDay` INTEGER, `dueDay` INTEGER, `creditLimitCents` INTEGER, `syncUuid` TEXT NOT NULL)")
            rawV9.execSQL("CREATE INDEX `index_credit_cards_syncUuid` ON `credit_cards` (`syncUuid`)")

            rawV9.execSQL("CREATE TABLE `categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `color` TEXT NOT NULL, `type` TEXT NOT NULL, `parentId` INTEGER, `syncUuid` TEXT NOT NULL)")
            rawV9.execSQL("CREATE INDEX `index_categories_type` ON `categories` (`type`)")
            rawV9.execSQL("CREATE INDEX `index_categories_parentId` ON `categories` (`parentId`)")
            rawV9.execSQL("CREATE INDEX `index_categories_syncUuid` ON `categories` (`syncUuid`)")

            rawV9.execSQL(
                "CREATE TABLE `expenses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `description` TEXT NOT NULL, `invoiceName` TEXT, `amount` REAL NOT NULL, `categoryId` INTEGER NOT NULL, `paymentMethod` TEXT NOT NULL, `date` INTEGER NOT NULL, `month` TEXT NOT NULL, `isInstallment` INTEGER NOT NULL, `isRecurring` INTEGER NOT NULL, `currentInstallment` INTEGER, `totalInstallments` INTEGER, `masterExpenseId` INTEGER, `originalRecurringExpenseId` INTEGER, `creditCardId` INTEGER, `creditCardName` TEXT, `amountCents` INTEGER NOT NULL, `notes` TEXT, `isFixed` INTEGER NOT NULL, `recurrenceFrequency` TEXT NOT NULL, `splitWithPerson` TEXT, `splitSharePercent` INTEGER, `syncUuid` TEXT NOT NULL, `paidByName` TEXT, `originId` TEXT, `importContentHash` TEXT)"
            )
            rawV9.execSQL("CREATE INDEX `index_expenses_month` ON `expenses` (`month`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_date` ON `expenses` (`date`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_categoryId` ON `expenses` (`categoryId`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_creditCardId` ON `expenses` (`creditCardId`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_masterExpenseId` ON `expenses` (`masterExpenseId`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_originalRecurringExpenseId` ON `expenses` (`originalRecurringExpenseId`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_syncUuid` ON `expenses` (`syncUuid`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_importContentHash` ON `expenses` (`importContentHash`)")
            rawV9.execSQL("CREATE INDEX `index_expenses_originId` ON `expenses` (`originId`)")

            rawV9.execSQL(
                "CREATE TABLE `incomes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `description` TEXT NOT NULL, `amount` REAL NOT NULL, `date` INTEGER NOT NULL, `month` TEXT NOT NULL, `category` TEXT NOT NULL, `frequency` TEXT NOT NULL, `isRecurring` INTEGER NOT NULL, `originalRecurringIncomeId` INTEGER, `notes` TEXT, `amountCents` INTEGER NOT NULL, `categoryId` INTEGER, `syncUuid` TEXT NOT NULL, `originId` TEXT, `importContentHash` TEXT)"
            )
            rawV9.execSQL("CREATE INDEX `index_incomes_month` ON `incomes` (`month`)")
            rawV9.execSQL("CREATE INDEX `index_incomes_date` ON `incomes` (`date`)")
            rawV9.execSQL("CREATE INDEX `index_incomes_categoryId` ON `incomes` (`categoryId`)")
            rawV9.execSQL("CREATE INDEX `index_incomes_originalRecurringIncomeId` ON `incomes` (`originalRecurringIncomeId`)")
            rawV9.execSQL("CREATE INDEX `index_incomes_syncUuid` ON `incomes` (`syncUuid`)")
            rawV9.execSQL("CREATE INDEX `index_incomes_importContentHash` ON `incomes` (`importContentHash`)")
            rawV9.execSQL("CREATE INDEX `index_incomes_originId` ON `incomes` (`originId`)")

            rawV9.execSQL("CREATE TABLE `expense_reminders` (`expenseId` INTEGER NOT NULL, `reminderDay` INTEGER NOT NULL, `reminderHour` INTEGER NOT NULL, `reminderMinute` INTEGER NOT NULL, `isEnabled` INTEGER NOT NULL, PRIMARY KEY(`expenseId`))")
            rawV9.execSQL("CREATE TABLE `budgets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `yearMonth` TEXT NOT NULL, `categoryId` INTEGER, `limitCents` INTEGER NOT NULL, `alertThresholdPercent` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)")
            rawV9.execSQL("CREATE INDEX `index_budgets_yearMonth` ON `budgets` (`yearMonth`)")
            rawV9.execSQL("CREATE INDEX `index_budgets_categoryId` ON `budgets` (`categoryId`)")
            rawV9.execSQL("CREATE INDEX `index_budgets_syncUuid` ON `budgets` (`syncUuid`)")

            rawV9.execSQL("CREATE TABLE `financial_goals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `targetCents` INTEGER NOT NULL, `savedCents` INTEGER NOT NULL, `deadlineDate` INTEGER, `icon` TEXT NOT NULL, `color` TEXT NOT NULL, `notes` TEXT, `isCompleted` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL, `initialSavedCents` INTEGER NOT NULL)")
            rawV9.execSQL("CREATE INDEX `index_financial_goals_syncUuid` ON `financial_goals` (`syncUuid`)")

            rawV9.execSQL("CREATE TABLE `goal_contributions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `goalId` INTEGER NOT NULL, `amountCents` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL, `notes` TEXT, `createdAtMillis` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL, FOREIGN KEY(`goalId`) REFERENCES `financial_goals`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            rawV9.execSQL("CREATE INDEX `index_goal_contributions_goalId` ON `goal_contributions` (`goalId`)")
            rawV9.execSQL("CREATE INDEX `index_goal_contributions_syncUuid` ON `goal_contributions` (`syncUuid`)")

            rawV9.execSQL("CREATE TABLE `expense_split_participants` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `expenseId` INTEGER NOT NULL, `participantName` TEXT NOT NULL, `isPayer` INTEGER NOT NULL, `shareBasisPoints` INTEGER NOT NULL, `amountCents` INTEGER NOT NULL, `isSettled` INTEGER NOT NULL, `settledAtMillis` INTEGER, `notes` TEXT, `syncUuid` TEXT NOT NULL, FOREIGN KEY(`expenseId`) REFERENCES `expenses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            rawV9.execSQL("CREATE INDEX `index_expense_split_participants_expenseId` ON `expense_split_participants` (`expenseId`)")
            rawV9.execSQL("CREATE INDEX `index_expense_split_participants_syncUuid` ON `expense_split_participants` (`syncUuid`)")

            rawV9.execSQL("CREATE TABLE `payment_methods` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `code` TEXT NOT NULL, `label` TEXT NOT NULL, `icon` TEXT NOT NULL, `isCardBased` INTEGER NOT NULL, `isSplitPartner` INTEGER NOT NULL, `isEnabled` INTEGER NOT NULL, `syncUuid` TEXT NOT NULL)")
            rawV9.execSQL("CREATE INDEX `index_payment_methods_code` ON `payment_methods` (`code`)")
            rawV9.execSQL("CREATE INDEX `index_payment_methods_syncUuid` ON `payment_methods` (`syncUuid`)")

            rawV9.execSQL("INSERT INTO `categories` VALUES (1, 'Moradia', '🏠', '#FF1976D2', 'expense', NULL, 'aa111111-1111-4111-8111-111111111111')")
            rawV9.execSQL("INSERT INTO `expenses` VALUES (1, 'Aluguel Mensal', NULL, 1850.0, 1, 'pix_debit', 1762268400000, '2026-11', 0, 1, NULL, NULL, NULL, NULL, NULL, NULL, 185000, 'Contrato', 1, 'monthly', NULL, NULL, 'bb222222-2222-4222-8222-222222222222', 'Brunno', 'orig-v9-1', NULL)")
            rawV9.execSQL("INSERT INTO `incomes` VALUES (1, 'Salário Mensal', 6400.0, 1762268400000, '2026-11', 'salary', 'monthly', 1, NULL, NULL, 640000, NULL, 'cc333333-3333-4333-8333-333333333333', 'orig-inc-v9-1', NULL)")
            rawV9.version = 9
        } finally {
            rawV9.close()
        }

        // Open ONLY with MIGRATION_9_10 (no fallbackToDestructiveMigration!)
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_9_10)
            .allowMainThreadQueries()
            .build()
        try {
            val exps = migratedDb.expenseDao().getAllExpenses().first()
            val incs = migratedDb.incomeDao().getAllIncomes().first()
            val meta = migratedDb.syncMetadataDao().getMetadata()

            assertEquals(1, exps.size)
            assertEquals(185_000L, exps.single().effectiveCents)
            assertEquals("orig-v9-1", exps.single().originId)
            assertEquals(1, incs.size)
            assertEquals(640_000L, incs.single().effectiveCents)
            assertNotNull(meta)
            assertTrue(meta!!.deviceId.isNotBlank())
            assertZeroForeignKeyViolations(migratedDb)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    // =========================================================================
    // 6. EXCLUSÃO ATÔMICA EM CASCATA + MIGRAÇÃO ÚNICA DE DELETED_SYNC_ITEMS.XML (TEST 15)
    // =========================================================================

    @Test
    fun `test15 atomic cascade deletion tombstones prevent resurrection after abrupt close and legacy xml prefs survive ViewModel init`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (db, dbFile) = newPhysicalDb(context, "test15_atomic_tomb.db")
        try {
            val repo = FinanceRepository(db)
            val backupMgr = DatabaseBackupManager(context, db)

            val catId = repo.insertCategory("Contas", "🧾", "#FF546E7A", "expense")
            repo.insertExpense(
                description = "Internet Casa",
                invoiceName = null,
                amount = 130.00,
                categoryId = catId,
                paymentMethod = "pix_debit",
                date = 1762268400000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null,
                splitParticipants = ExpenseSplitCalculator.buildEqualSplit(
                    totalCents = 13_000L,
                    participantNames = listOf("Brunno", "Poli"),
                    payerIndex = 0
                )
            )
            val exp = db.expenseDao().getAllExpenses().first().single()
            repo.saveReminder(exp.id, 10, 9, 0)

            val goalId = repo.saveFinancialGoal(FinancialGoal(title = "Notebook Novo", targetCents = 600_000L))
            repo.addGoalContribution(goalId, 120_000L, 1762268400000L, "Parcela 1")
            val contrib = db.goalContributionDao().getAllContributions().first().single()

            // Export pre-deletion backup containing Expense + Split + Reminder + Goal + Contribution
            val (preDeleteBackupJson, _) = backupMgr.buildJsonBackupPayload()

            // Delete Expense (cascading Split + Reminder) and Goal (cascading Contribution), then immediately close DB!
            repo.deleteExpenseWithReminderCleanup(exp.id)
            repo.deleteFinancialGoal(goalId)
            db.close()

            // Reopen physical DB ("after abrupt process termination") and merge preDeleteBackupJson!
            val (reopenedDb, _) = newPhysicalDbReuseExisting(context, "test15_atomic_tomb.db")
            try {
                val reopenedBackup = DatabaseBackupManager(context, reopenedDb)
                val mergeRes = reopenedBackup.importFromJsonText(preDeleteBackupJson, replaceExisting = false)
                // Because tombstone.ancestorTokens contains the pre-deletion tokens, merge succeeds with 0 resurrections!
                assertTrue(mergeRes.success)
                assertTrue(reopenedDb.expenseDao().getAllExpenses().first().isEmpty())
                assertTrue(reopenedDb.expenseSplitDao().getAllSplitParticipants().first().isEmpty())
                assertTrue(reopenedDb.reminderDao().getAllReminders().first().isEmpty())
                assertTrue(reopenedDb.financialGoalDao().getAllGoals().first().isEmpty())
                assertTrue(reopenedDb.goalContributionDao().getAllContributions().first().isEmpty())
                assertNotNull(reopenedDb.syncMetadataDao().getTombstone(SyncEntityType.GOAL_CONTRIBUTION.name, contrib.syncUuid))
            } finally {
                reopenedDb.close()
            }

            // Also verify legacy SharedPreferences("deleted_sync_items") migration is NOT wiped prematurely by FinanceViewModel.init!
            val appDb = AppDatabase.getDatabase(context)
            val appRepo = FinanceRepository(appDb)
            appRepo.prepopulateCategories(context)
            val activeCatId = appRepo.insertCategory("Ativa", "✅", "#FF2E7D32", "expense")
            val activeExpId = appRepo.insertExpense(
                description = "Despesa Ativa Protegida",
                invoiceName = null,
                amount = 50.0,
                categoryId = activeCatId,
                paymentMethod = "pix_debit",
                date = 1762268400000L,
                isRecurring = false,
                isInstallment = false,
                totalInstallments = null
            )
            val activeUuid = appDb.expenseDao().getExpenseById(activeExpId)!!.syncUuid
            val legacyDeletedUuid = "legacy-deleted-uuid-from-xml-999"

            // Reset legacyPrefsMigrated flag to false and populate deleted_sync_items.xml
            appDb.withTransaction {
                appDb.syncMetadataDao().updateLegacyPrefsMigrated(false)
            }
            val legacyPrefs = context.getSharedPreferences(LegacySyncPrefsMigrator.LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            legacyPrefs.edit()
                .clear()
                .putBoolean(legacyDeletedUuid, true)
                .putBoolean(activeUuid, true) // active UUID must be ignored!
                .commit()

            val vm = FinanceViewModel(context as Application)
            // Wait briefly for ViewModel's IO migration coroutine to complete
            var attempts = 0
            while (appDb.syncMetadataDao().getMetadata()?.legacyPrefsMigrated != true && attempts < 50) {
                delay(40)
                attempts++
            }
            assertTrue(appDb.syncMetadataDao().getMetadata()?.legacyPrefsMigrated == true)
            assertNotNull(appDb.syncMetadataDao().getTombstone(SyncEntityType.EXPENSE.name, legacyDeletedUuid))
            assertNull("UUID ativo no Room nunca deve virar tombstone", appDb.syncMetadataDao().getTombstone(SyncEntityType.EXPENSE.name, activeUuid))
            assertTrue("XML legado deve ser limpo após o commit no Room", legacyPrefs.all.isEmpty())
            assertNotNull(vm)

            // Clean up temporary rows added to singleton appDb so other test suites start clean
            appDb.expenseDao().deleteExpenseById(activeExpId)
            appDb.categoryDao().deleteCategoryById(activeCatId)
        } finally {
            dbFile.delete()
        }
    }

    private fun newPhysicalDbReuseExisting(context: Context, name: String): Pair<AppDatabase, File> {
        val dbFile = context.getDatabasePath(name)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10
            )
            .allowMainThreadQueries()
            .build()
        return db to dbFile
    }

    // =========================================================================
    // 7. IDENTIDADE COMPARTILHADA DE ORIGEM LEGADA (V6) ENTRE DISPOSITIVOS & GÊMEOS (TEST 16)
    // =========================================================================

    @Test
    fun `test16 identical legacy v6 file imported on two devices derives same syncUuids handles twin ordinals and isolates independent files and manual entries`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = newInMemoryDb(context)
        val dbB = newInMemoryDb(context)
        val dbManual = newInMemoryDb(context)
        try {
            val backupA = DatabaseBackupManager(context, dbA)
            val backupB = DatabaseBackupManager(context, dbB)
            val repoB = FinanceRepository(dbB)
            val repoManual = FinanceRepository(dbManual)

            val rideDate = PtBrDateUtils.parseDdMmYyyy("09-11-2026")!!
            // Legacy v6 file with TWO twin Uber rides on the exact same day/amount!
            val sharedV6File = buildSampleLegacyV6Json(
                exportedAt = 1762700000000L,
                expensesArray = JSONArray()
                    .put(JSONObject().apply {
                        put("id", 1L)
                        put("description", "Uber Centro")
                        put("amount", 22.50)
                        put("categoryId", 10L)
                        put("paymentMethod", "pix_debit")
                        put("date", rideDate)
                        put("month", "2026-11")
                    })
                    .put(JSONObject().apply {
                        put("id", 2L)
                        put("description", "Uber Centro")
                        put("amount", 22.50)
                        put("categoryId", 10L)
                        put("paymentMethod", "pix_debit")
                        put("date", rideDate)
                        put("month", "2026-11")
                    })
            )

            // 1. Device A and Device B independently import the exact same v6 file
            assertTrue(backupA.importFromJsonText(sharedV6File, replaceExisting = false).success)
            assertTrue(backupB.importFromJsonText(sharedV6File, replaceExisting = false).success)

            val expsA = dbA.expenseDao().getAllExpenses().first().sortedBy { it.syncUuid }
            val expsB = dbB.expenseDao().getAllExpenses().first().sortedBy { it.syncUuid }
            assertEquals(2, expsA.size)
            assertEquals(2, expsB.size)
            assertNotEquals("Compras gêmeas no mesmo arquivo devem receber ordinais #ord=1 e #ord=2 distintos", expsA[0].syncUuid, expsA[1].syncUuid)
            assertEquals("Mesmo arquivo v6 deve gerar exatamente os mesmos syncUuids em A e B", expsA.map { it.syncUuid }, expsB.map { it.syncUuid })

            // 2. Re-importing sharedV6File on Device A is 100% idempotent
            assertTrue(backupA.importFromJsonText(sharedV6File, replaceExisting = false).success)
            assertEquals(2, dbA.expenseDao().getAllExpenses().first().size)

            // 3. Device B edits Twin #1 ("Uber Centro Volta", R$ 25,00), exports v10, and Device A merges WITHOUT duplication or conflict!
            val twinToEditOnB = expsB[0]
            repoB.updateExpenseFull(twinToEditOnB.copy(description = "Uber Centro Volta", amount = 25.00, amountCents = 2_500L))
            val (v10FromB, _) = backupB.buildJsonBackupPayload()

            // Verify originSourceId is preserved in v10 export and established syncUuid was NOT recalculated!
            val exportedRoot = JSONObject(v10FromB)
            val exportedExpArr = exportedRoot.getJSONArray("expenses")
            val exportedEditedObj = (0 until exportedExpArr.length())
                .map { exportedExpArr.getJSONObject(it) }
                .single { it.getString("syncUuid") == twinToEditOnB.syncUuid }
            assertTrue(exportedEditedObj.optString("originSourceId").contains("#ord="))

            val mergeV10OnA = backupA.importFromJsonText(v10FromB, replaceExisting = false)
            assertTrue(mergeV10OnA.success)
            val afterMergeA = dbA.expenseDao().getAllExpenses().first()
            assertEquals(2, afterMergeA.size)
            assertEquals(2_500L, afterMergeA.single { it.syncUuid == twinToEditOnB.syncUuid }.effectiveCents)

            // 4. Independent legacy file (different exportedAt) with an identical purchase MUST NOT auto-associate -> AMBIGUOUS_LEGACY_MATCH!
            val independentV6File = buildSampleLegacyV6Json(
                exportedAt = 1762999999000L,
                expensesArray = JSONArray().put(JSONObject().apply {
                    put("id", 1L)
                    put("description", "Uber Centro")
                    put("amount", 22.50)
                    put("categoryId", 10L)
                    put("paymentMethod", "pix_debit")
                    put("date", rideDate)
                    put("month", "2026-11")
                })
            )
            val indepRes = backupA.importFromJsonText(independentV6File, replaceExisting = false)
            assertFalse(indepRes.success)
            assertTrue(indepRes.requiresConflictResolution)
            assertTrue(indepRes.pendingMergePlan!!.conflicts.any { it.conflictType == BackupConflictType.AMBIGUOUS_LEGACY_MATCH })

            // 5. Two identical manual purchases created on dbManual keep distinct random UUIDs and coexist cleanly
            val mCat = repoManual.insertCategory("Transporte", "🚕", "#FFFBC02D", "expense")
            repoManual.insertExpense("Táxi Aeroporto", null, 55.0, mCat, "pix_debit", rideDate, false, false, null)
            repoManual.insertExpense("Táxi Aeroporto", null, 55.0, mCat, "pix_debit", rideDate, false, false, null)
            val manualExps = dbManual.expenseDao().getAllExpenses().first()
            assertEquals(2, manualExps.size)
            assertNotEquals(manualExps[0].syncUuid, manualExps[1].syncUuid)
            manualExps.forEach { m ->
                val rev = dbManual.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, m.syncUuid)!!
                assertNull("Criação manual nunca deve receber originSourceId legado", rev.originSourceId)
            }
        } finally {
            dbA.close()
            dbB.close()
            dbManual.close()
        }
    }

    // =========================================================================
    // 8. CLOCK SKEW, HASH CH1, TOCTOU CONCORRENTE & UI DIALOG DE CONFLITOS (TEST 17)
    // =========================================================================

    @Test
    fun `test17 clock skew immunity ch1 SQLite ID invariance Phase 2 TOCTOU abort and BackupMergeConflictDialog gate`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = newInMemoryDb(context)
        val dbB = newInMemoryDb(context)
        try {
            val repoA = FinanceRepository(dbA)
            val repoB = FinanceRepository(dbB)
            val backupA = DatabaseBackupManager(context, dbA)
            val backupB = DatabaseBackupManager(context, dbB)

            // 1. Canonical ch1 hash invariance to different local SQLite integer IDs & FKs
            val expId1 = com.example.database.Expense(
                id = 1L,
                description = "Café Torrado",
                amount = 34.90,
                amountCents = 3_490L,
                categoryId = 2L,
                creditCardId = 5L,
                paymentMethod = "credit_card",
                date = 1762268400000L,
                month = "2026-12",
                syncUuid = "uuid-one"
            )
            val expId999 = expId1.copy(
                id = 999L,
                categoryId = 88L,
                creditCardId = 444L,
                syncUuid = "uuid-two"
            )
            val h1 = CanonicalEntityHasher.hashExpense(expId1, "cat-uuid-x", "card-uuid-y", null, null)
            val h2 = CanonicalEntityHasher.hashExpense(expId999, "cat-uuid-x", "card-uuid-y", null, null)
            assertEquals("ch1 deve ignorar completamente IDs inteiros locais e o próprio syncUuid", h1, h2)

            // 2. Clock skew immunity: Device B has clock 3 hours BEHIND Device A, edits record received from A -> auto-updates A!
            val catId = repoA.insertCategory("Mercado", "🥦", "#FF66BB6A", "expense")
            repoA.insertExpense("Feira Orgânica", null, 90.0, catId, "pix_debit", 1762268400000L, false, false, null)
            val expUuid = dbA.expenseDao().getAllExpenses().first().single().syncUuid
            val (jsonFromA, _) = backupA.buildJsonBackupPayload()
            assertTrue(backupB.importFromJsonText(jsonFromA, replaceExisting = true).success)

            val expOnB = dbB.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoB.updateExpenseFull(expOnB.copy(amount = 115.0, amountCents = 11_500L))
            // Force Device B's updatedAtMillis to be 3 hours OLDER than Device A's creation timestamp!
            val revOnA = dbA.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, expUuid)!!
            dbB.withTransaction {
                val revOnB = dbB.syncMetadataDao().getRevision(SyncEntityType.EXPENSE.name, expUuid)!!
                dbB.syncMetadataDao().upsertRevision(revOnB.copy(updatedAtMillis = revOnA.updatedAtMillis - 10_800_000L))
            }
            val (skewedJsonFromB, _) = backupB.buildJsonBackupPayload()
            val skewMerge = backupA.importFromJsonText(skewedJsonFromB, replaceExisting = false)
            assertTrue("Linhagem causal deve vencer mesmo com relógio 3h atrasado", skewMerge.success)
            assertEquals(11_500L, dbA.expenseDao().getExpenseBySyncUuid(expUuid)!!.effectiveCents)

            // 3. TOCTOU protection: create a conflict plan, mutate dbA locally BEFORE Phase 2 -> ConcurrentLocalModificationException!
            val curA = dbA.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoA.updateExpenseFull(curA.copy(amount = 125.0, amountCents = 12_500L))
            val curB = dbB.expenseDao().getExpenseBySyncUuid(expUuid)!!
            repoB.updateExpenseFull(curB.copy(amount = 140.0, amountCents = 14_000L))
            val (conflictJsonFromB, _) = backupB.buildJsonBackupPayload()

            val analyzed = backupA.analyzeMergeFromJsonText(conflictJsonFromB)
            assertTrue(analyzed.requiresConflictResolution)
            val pendingPlan = analyzed.pendingMergePlan!!
            val conflictItem = pendingPlan.conflicts.single()

            // Verify BackupMergeConflictDialog UI disables Confirm until user selects radio option!
            var confirmedMap: Map<String, ConflictResolutionChoice>? = null
            composeRule.setContent {
                FinanceAppTheme {
                    BackupMergeConflictDialog(
                        plan = pendingPlan,
                        onConfirmMerge = { confirmedMap = it },
                        onCancel = {}
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("backup_merge_conflict_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("confirm_backup_merge_conflicts_btn").assertIsNotEnabled()
            composeRule.onNodeWithTag("choice_apply_backup_${conflictItem.conflictId}")
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("confirm_backup_merge_conflicts_btn").assertIsEnabled()
            composeRule.onNodeWithTag("confirm_backup_merge_conflicts_btn").performClick()
            composeRule.waitForIdle()
            assertEquals(ConflictResolutionChoice.ApplyBackup, confirmedMap?.get(conflictItem.conflictId))

            // Now concurrently mutate dbA locally BEFORE executing Phase 2 -> must abort with ConcurrentLocalModificationException!
            repoA.insertExpense("Compra Concorrente Local Durante Diálogo", null, 30.0, catId, "pix_debit", 1762268400000L, false, false, null)

            var threwConcurrent = false
            try {
                backupA.executeMergePlanOrThrow(
                    pendingPlan,
                    mapOf(conflictItem.conflictId to ConflictResolutionChoice.ApplyBackup)
                )
            } catch (_: ConcurrentLocalModificationException) {
                threwConcurrent = true
            }
            assertTrue("Phase 2 deve abortar com ConcurrentLocalModificationException quando o banco local muda após a Phase 1", threwConcurrent)

            // Safe wrapper returns concurrencyConflict = true and leaves local 12_500L untouched!
            val safeRes = backupA.executeMergePlan(
                pendingPlan,
                mapOf(conflictItem.conflictId to ConflictResolutionChoice.ApplyBackup)
            )
            assertFalse(safeRes.success)
            assertTrue(safeRes.concurrencyConflict)
            assertEquals(12_500L, dbA.expenseDao().getExpenseBySyncUuid(expUuid)!!.effectiveCents)

            // Also verify Uri roundtrip with AES-256 encryption preserves v10 causal metadata
            val encFile = File(context.cacheDir, "test17_encrypted_v10.json")
            try {
                assertTrue(backupA.exportToUri(Uri.fromFile(encFile), BackupFormat.JSON, "Chave#V10").success)
                val dbFresh = newInMemoryDb(context)
                try {
                    val freshBackup = DatabaseBackupManager(context, dbFresh)
                    assertTrue(freshBackup.importFromUri(Uri.fromFile(encFile), replaceExisting = true, password = "Chave#V10").success)
                    assertEquals(2, dbFresh.expenseDao().getAllExpenses().first().size)
                } finally {
                    dbFresh.close()
                }
            } finally {
                encFile.delete()
            }
        } finally {
            dbA.close()
            dbB.close()
        }
    }
}
