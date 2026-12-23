package com.example.database

import androidx.room.withTransaction
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import kotlinx.coroutines.flow.first
import java.util.UUID

// --- NORMALIZED SNAPSHOT MODELS FOR UNIFIED JSON & SQLITE (.DB) IMPORT ---

internal data class ParsedCategoryRecord(
    val entity: Category,
    val backupRowId: Long,
    val rawSyncUuid: String?,
    val parentCategorySyncUuid: String?
)

internal data class ParsedCreditCardRecord(
    val entity: CreditCard,
    val backupRowId: Long,
    val rawSyncUuid: String?
)

internal data class ParsedPaymentMethodRecord(
    val entity: PaymentMethodConfig,
    val backupRowId: Long,
    val rawSyncUuid: String?
)

internal data class ParsedExpenseRecord(
    val entity: Expense,
    val backupRowId: Long,
    val rawSyncUuid: String?,
    val categorySyncUuid: String?,
    val cardSyncUuid: String?,
    val masterExpenseSyncUuid: String?,
    val originalRecurringExpenseSyncUuid: String?
)

internal data class ParsedSplitParticipantRecord(
    val entity: ExpenseSplitParticipant,
    val backupRowId: Long,
    val rawSyncUuid: String?,
    val expenseSyncUuid: String?
)

internal data class ParsedIncomeRecord(
    val entity: Income,
    val backupRowId: Long,
    val rawSyncUuid: String?,
    val categorySyncUuid: String?,
    val originalRecurringIncomeSyncUuid: String?
)

internal data class ParsedReminderRecord(
    val entity: ExpenseReminder,
    val rawExpenseSyncUuid: String?
)

internal data class ParsedBudgetRecord(
    val entity: Budget,
    val backupRowId: Long,
    val rawSyncUuid: String?,
    val categorySyncUuid: String?
)

internal data class ParsedFinancialGoalRecord(
    val entity: FinancialGoal,
    val backupRowId: Long,
    val rawSyncUuid: String?
)

internal data class ParsedGoalContributionRecord(
    val entity: GoalContribution,
    val backupRowId: Long,
    val rawSyncUuid: String?,
    val goalSyncUuid: String?
)

internal data class ParsedBackupSnapshot(
    val sourceFormat: BackupFormat,
    val schemaVersion: Int,
    val exportedAt: Long?,
    val exportedDate: String?,
    val exporterDeviceId: String?,
    val exporterOpSeq: Long?,
    val hasCausalMetadata: Boolean,
    val categories: List<ParsedCategoryRecord>,
    val creditCards: List<ParsedCreditCardRecord>,
    val paymentMethods: List<ParsedPaymentMethodRecord>,
    val expenses: List<ParsedExpenseRecord>,
    val splitParticipants: List<ParsedSplitParticipantRecord>,
    val incomes: List<ParsedIncomeRecord>,
    val reminders: List<ParsedReminderRecord>,
    val budgets: List<ParsedBudgetRecord>,
    val goals: List<ParsedFinancialGoalRecord>,
    val goalContributions: List<ParsedGoalContributionRecord>,
    val entityRevisions: Map<String, EntityRevisionEntity>,
    val syncTombstones: List<SyncTombstoneEntity>
)

// --- RESOLVED SNAPSHOT ITEMS WITH DETERMINISTIC LEGACY ORIGIN DERIVATION ---

internal data class ResolvedIncomingItem<T>(
    val entityType: SyncEntityType,
    val syncUuid: String,
    val entity: T,
    val backupRowId: Long,
    val naturalSignature: String,
    val originSourceId: String?,
    val wasDerivedFromLegacySnapshot: Boolean,
    val revision: EntityRevisionEntity?,
    val hasProvenCausalRevision: Boolean,
    val parentRefs: Map<String, String?> = emptyMap()
)

internal data class NormalizedBackupBundle(
    val sourceFormat: BackupFormat,
    val schemaVersion: Int,
    val hasCausalMetadata: Boolean,
    val exporterDeviceId: String?,
    val exporterOpSeq: Long?,
    val backupSnapshotId: String,
    val categories: List<ResolvedIncomingItem<Category>>,
    val creditCards: List<ResolvedIncomingItem<CreditCard>>,
    val paymentMethods: List<ResolvedIncomingItem<PaymentMethodConfig>>,
    val goals: List<ResolvedIncomingItem<FinancialGoal>>,
    val budgets: List<ResolvedIncomingItem<Budget>>,
    val expenses: List<ResolvedIncomingItem<Expense>>,
    val incomes: List<ResolvedIncomingItem<Income>>,
    val splitParticipants: List<ResolvedIncomingItem<ExpenseSplitParticipant>>,
    val reminders: List<ResolvedIncomingItem<ExpenseReminder>>,
    val goalContributions: List<ResolvedIncomingItem<GoalContribution>>,
    val incomingTombstones: List<SyncTombstoneEntity>
)

// --- PHASE 1 PLANNED DECISIONS ---

internal sealed class PlannedEntityDecision<T> {
    data class NoOp<T>(
        val entityType: SyncEntityType,
        val localSyncUuid: String,
        val incoming: ResolvedIncomingItem<T>,
        val advanceMetadataToRemote: Boolean = false,
        val mergeAliasIntoLocal: Boolean = false
    ) : PlannedEntityDecision<T>()

    data class AutoInsert<T>(
        val incoming: ResolvedIncomingItem<T>
    ) : PlannedEntityDecision<T>()

    data class AutoUpdate<T>(
        val localSyncUuid: String,
        val localRowId: Long,
        val incoming: ResolvedIncomingItem<T>,
        val resolvedViaAlias: Boolean
    ) : PlannedEntityDecision<T>()

    data class PendingConflict<T>(
        val conflict: BackupMergeConflict,
        val localSyncUuid: String?,
        val localRowId: Long?,
        val incoming: ResolvedIncomingItem<T>?,
        val remoteTombstone: SyncTombstoneEntity? = null,
        val localTombstone: SyncTombstoneEntity? = null
    ) : PlannedEntityDecision<T>()
}

internal data class InternalMergeSession(
    val bundle: NormalizedBackupBundle,
    val expectedLocalItemStates: Map<String, String>,
    val initialResolutionTableSnapshot: Map<SyncEntityType, Map<String, Pair<String, Long?>>>,
    val categoryDecisions: List<PlannedEntityDecision<Category>>,
    val cardDecisions: List<PlannedEntityDecision<CreditCard>>,
    val paymentMethodDecisions: List<PlannedEntityDecision<PaymentMethodConfig>>,
    val goalDecisions: List<PlannedEntityDecision<FinancialGoal>>,
    val budgetDecisions: List<PlannedEntityDecision<Budget>>,
    val expenseDecisions: List<PlannedEntityDecision<Expense>>,
    val incomeDecisions: List<PlannedEntityDecision<Income>>,
    val splitDecisions: List<PlannedEntityDecision<ExpenseSplitParticipant>>,
    val reminderDecisions: List<PlannedEntityDecision<ExpenseReminder>>,
    val contributionDecisions: List<PlannedEntityDecision<GoalContribution>>,
    val tombstoneDecisions: List<PlannedEntityDecision<Any>>,
    val autoAdoptedTombstones: List<SyncTombstoneEntity>
)

/**
 * Two-Phase Causal Backup Merge & Full Restore Engine for Room v10.
 *
 * Guarantees:
 * - Zero silent overwrites on concurrent or unproven revisions (wall-clock timestamps are never used to pick winners).
 * - Indivisible causal tokens ("rev:writerDeviceId:writerOpSeq") with strict irreflexive 32-token ancestor windows.
 * - Deterministic shared-origin identity for identical legacy files across devices, without colliding with manual creations
 *   or distinct legacy files.
 * - Bidirectional `linkedAliasesJson` resolution where shared identity never fabricates shared causal ancestry.
 * - Partitioned `TypedIdentityResolutionTable` preventing cross-entity FK leakage.
 * - Full TOCTOU state verification inside a single atomic `database.withTransaction`.
 */
internal class BackupMergeEngine(private val db: AppDatabase) {

    // =========================================================================
    // SNAPSHOT NORMALIZATION & LEGACY SHARED ORIGIN DERIVATION
    // =========================================================================

    fun normalizeSnapshot(raw: ParsedBackupSnapshot): NormalizedBackupBundle {
        // Maps from backup integer IDs -> effective syncUuid (populated as parents are normalized)
        val catUuidByBackupId = mutableMapOf<Long, String>()
        val cardUuidByBackupId = mutableMapOf<Long, String>()
        val expUuidByBackupId = mutableMapOf<Long, String>()
        val incUuidByBackupId = mutableMapOf<Long, String>()
        val goalUuidByBackupId = mutableMapOf<Long, String>()

        // Precompute canonical digest entries across ALL records in the snapshot to form backupSnapshotId.
        // Sorted deterministically so snapshot identity depends strictly on normalized file content.
        val digestEntries = mutableListOf<String>()
        raw.categories.forEachIndexed { idx, r ->
            digestEntries.add("CAT|${CanonicalEntityHasher.naturalSignatureCategory(r.entity)}|${r.entity.icon}|${r.entity.color}|${r.backupRowId}|$idx")
        }
        raw.creditCards.forEachIndexed { idx, r ->
            digestEntries.add("CARD|${CanonicalEntityHasher.naturalSignatureCreditCard(r.entity)}|${r.entity.closingDay}|${r.entity.dueDay}|${r.entity.creditLimitCents}|${r.backupRowId}|$idx")
        }
        raw.paymentMethods.forEachIndexed { idx, r ->
            digestEntries.add("PM|${CanonicalEntityHasher.naturalSignaturePaymentMethod(r.entity)}|${r.entity.isEnabled}|${r.backupRowId}|$idx")
        }
        raw.expenses.forEachIndexed { idx, r ->
            digestEntries.add("EXP|${CanonicalEntityHasher.naturalSignatureExpense(r.entity)}|${r.entity.notes.orEmpty()}|${r.backupRowId}|$idx")
        }
        raw.incomes.forEachIndexed { idx, r ->
            digestEntries.add("INC|${CanonicalEntityHasher.naturalSignatureIncome(r.entity)}|${r.entity.notes.orEmpty()}|${r.backupRowId}|$idx")
        }
        raw.budgets.forEachIndexed { idx, r ->
            digestEntries.add("BUD|${r.entity.yearMonth}|${r.entity.categoryId}|${r.entity.limitCents}|${r.backupRowId}|$idx")
        }
        raw.goals.forEachIndexed { idx, r ->
            digestEntries.add("GOAL|${CanonicalEntityHasher.naturalSignatureFinancialGoal(r.entity)}|${r.entity.initialSavedCents}|${r.backupRowId}|$idx")
        }
        raw.goalContributions.forEachIndexed { idx, r ->
            digestEntries.add("GC|${r.entity.goalId}|${r.entity.amountCents}|${r.entity.timestampMillis}|${r.backupRowId}|$idx")
        }
        raw.splitParticipants.forEachIndexed { idx, r ->
            digestEntries.add("SP|${r.entity.expenseId}|${r.entity.participantName}|${r.entity.amountCents}|${r.entity.isSettled}|${r.backupRowId}|$idx")
        }
        raw.reminders.forEachIndexed { idx, r ->
            digestEntries.add("REM|${r.entity.expenseId}|${r.entity.reminderDay}|${r.entity.reminderHour}|${r.entity.reminderMinute}|$idx")
        }

        val snapshotId = CanonicalEntityHasher.computeLegacySnapshotId(
            schemaVersion = raw.schemaVersion,
            exportedAt = raw.exportedAt,
            exportedDate = raw.exportedDate,
            orderedRecordDigestEntries = digestEntries.sorted()
        )
        val (originWriterId, originInitialToken) = CanonicalEntityHasher.initialLegacyOriginToken(snapshotId)
        val fallbackTimestamp = raw.exportedAt ?: 0L

        fun <R> assignOrdinals(
            items: List<R>,
            legacyIdSelector: (R) -> Long,
            natSigSelector: (R) -> String
        ): Map<Int, Int> {
            val indexed = items.mapIndexed { idx, item -> idx to item }
            val result = HashMap<Int, Int>(items.size)
            indexed.groupBy { (_, item) -> natSigSelector(item) }
                .values
                .forEach { group ->
                    val sorted = group.sortedWith(
                        compareBy<Pair<Int, R>> { legacyIdSelector(it.second) }
                            .thenBy { it.first }
                    )
                    sorted.forEachIndexed { zeroOrd, (origIdx, _) ->
                        result[origIdx] = zeroOrd + 1
                    }
                }
            return result
        }

        fun lookupExplicitRevision(type: SyncEntityType, uuid: String): EntityRevisionEntity? {
            return raw.entityRevisions["${type.name}:$uuid"]
        }

        fun synthesizeLegacyOriginRevision(
            type: SyncEntityType,
            syncUuid: String,
            contentHash: String,
            originSourceId: String
        ): EntityRevisionEntity {
            return EntityRevisionEntity(
                entityType = type.name,
                syncUuid = syncUuid,
                rev = 1L,
                writerDeviceId = originWriterId,
                writerOpSeq = 0L,
                currentToken = originInitialToken,
                ancestorTokensJson = "[]",
                historyTruncated = false,
                contentHash = contentHash,
                updatedAtMillis = fallbackTimestamp,
                localModOpSeq = 0L,
                originSourceId = originSourceId,
                linkedAliasesJson = "{}"
            )
        }

        // 1. Categories (roots first so parentCategorySyncUuid resolves cleanly)
        val catOrdMap = assignOrdinals(
            raw.categories,
            legacyIdSelector = { it.backupRowId },
            natSigSelector = { CanonicalEntityHasher.naturalSignatureCategory(it.entity) }
        )
        val resolvedCategoriesTemp = ArrayList<Triple<Int, ParsedCategoryRecord, String>>(raw.categories.size)
        raw.categories.forEachIndexed { idx, rec ->
            val natSig = CanonicalEntityHasher.naturalSignatureCategory(rec.entity)
            val ord = catOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val originId = if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.CATEGORY, natSig, ord)
            } else {
                lookupExplicitRevision(SyncEntityType.CATEGORY, rec.rawSyncUuid!!.trim())?.originSourceId
            }
            val finalUuid = if (hasAuth) {
                rec.rawSyncUuid!!.trim()
            } else {
                CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            }
            if (rec.backupRowId > 0L) {
                catUuidByBackupId[rec.backupRowId] = finalUuid
            }
            resolvedCategoriesTemp.add(Triple(idx, rec, finalUuid))
        }

        // Sort categories roots first, then children
        val resolvedCategories = resolvedCategoriesTemp
            .sortedBy { (_, rec, _) -> if (rec.entity.parentId == null && rec.parentCategorySyncUuid == null) 0 else 1 }
            .map { (idx, rec, finalUuid) ->
                val natSig = CanonicalEntityHasher.naturalSignatureCategory(rec.entity)
                val ord = catOrdMap[idx] ?: 1
                val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
                val parentUuid = rec.parentCategorySyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                    ?: rec.entity.parentId?.let { catUuidByBackupId[it] }
                val updatedCat = rec.entity.copy(syncUuid = finalUuid)
                val cHash = CanonicalEntityHasher.hashCategory(updatedCat, parentUuid)
                val expRev = lookupExplicitRevision(SyncEntityType.CATEGORY, finalUuid)
                val originId = expRev?.originSourceId ?: if (!hasAuth) {
                    CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.CATEGORY, natSig, ord)
                } else null
                val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                    synthesizeLegacyOriginRevision(SyncEntityType.CATEGORY, finalUuid, cHash, originId)
                } else null
                ResolvedIncomingItem(
                    entityType = SyncEntityType.CATEGORY,
                    syncUuid = finalUuid,
                    entity = updatedCat,
                    backupRowId = rec.backupRowId,
                    naturalSignature = natSig,
                    originSourceId = originId,
                    wasDerivedFromLegacySnapshot = !hasAuth,
                    revision = effectiveRev,
                    hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                    parentRefs = mapOf("parentCategory" to parentUuid)
                )
            }

        // 2. Credit Cards
        val cardOrdMap = assignOrdinals(
            raw.creditCards,
            legacyIdSelector = { it.backupRowId },
            natSigSelector = { CanonicalEntityHasher.naturalSignatureCreditCard(it.entity) }
        )
        val resolvedCards = raw.creditCards.mapIndexed { idx, rec ->
            val natSig = CanonicalEntityHasher.naturalSignatureCreditCard(rec.entity)
            val ord = cardOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.CREDIT_CARD, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.CREDIT_CARD, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            if (rec.backupRowId > 0L) cardUuidByBackupId[rec.backupRowId] = finalUuid
            val updated = rec.entity.copy(syncUuid = finalUuid)
            val cHash = CanonicalEntityHasher.hashCreditCard(updated)
            val expRev = lookupExplicitRevision(SyncEntityType.CREDIT_CARD, finalUuid)
            val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.CREDIT_CARD, finalUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.CREDIT_CARD,
                syncUuid = finalUuid,
                entity = updated,
                backupRowId = rec.backupRowId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !hasAuth,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null
            )
        }

        // 3. Payment Methods
        val pmOrdMap = assignOrdinals(
            raw.paymentMethods,
            legacyIdSelector = { it.backupRowId },
            natSigSelector = { CanonicalEntityHasher.naturalSignaturePaymentMethod(it.entity) }
        )
        val resolvedPaymentMethods = raw.paymentMethods.mapIndexed { idx, rec ->
            val natSig = CanonicalEntityHasher.naturalSignaturePaymentMethod(rec.entity)
            val ord = pmOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.PAYMENT_METHOD, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.PAYMENT_METHOD, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            val updated = rec.entity.copy(syncUuid = finalUuid)
            val cHash = CanonicalEntityHasher.hashPaymentMethod(updated)
            val expRev = lookupExplicitRevision(SyncEntityType.PAYMENT_METHOD, finalUuid)
            val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.PAYMENT_METHOD, finalUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.PAYMENT_METHOD,
                syncUuid = finalUuid,
                entity = updated,
                backupRowId = rec.backupRowId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !hasAuth,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null
            )
        }

        // 4. Financial Goals
        val goalOrdMap = assignOrdinals(
            raw.goals,
            legacyIdSelector = { it.backupRowId },
            natSigSelector = { CanonicalEntityHasher.naturalSignatureFinancialGoal(it.entity) }
        )
        val resolvedGoals = raw.goals.mapIndexed { idx, rec ->
            val natSig = CanonicalEntityHasher.naturalSignatureFinancialGoal(rec.entity)
            val ord = goalOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.FINANCIAL_GOAL, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.FINANCIAL_GOAL, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            if (rec.backupRowId > 0L) goalUuidByBackupId[rec.backupRowId] = finalUuid
            val updated = rec.entity.copy(syncUuid = finalUuid)
            val cHash = CanonicalEntityHasher.hashFinancialGoal(updated)
            val expRev = lookupExplicitRevision(SyncEntityType.FINANCIAL_GOAL, finalUuid)
            val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.FINANCIAL_GOAL, finalUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.FINANCIAL_GOAL,
                syncUuid = finalUuid,
                entity = updated,
                backupRowId = rec.backupRowId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !hasAuth,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null
            )
        }

        // 5. Budgets
        val resolvedBudgetsPre = raw.budgets.map { rec ->
            val catUuid = rec.categorySyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                ?: rec.entity.categoryId?.let { catUuidByBackupId[it] }
            rec to catUuid
        }
        val budOrdMap = assignOrdinals(
            resolvedBudgetsPre,
            legacyIdSelector = { it.first.backupRowId },
            natSigSelector = { (rec, catUuid) -> CanonicalEntityHasher.naturalSignatureBudget(rec.entity, catUuid) }
        )
        val resolvedBudgets = resolvedBudgetsPre.mapIndexed { idx, (rec, catUuid) ->
            val natSig = CanonicalEntityHasher.naturalSignatureBudget(rec.entity, catUuid)
            val ord = budOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.BUDGET, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.BUDGET, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            val updated = rec.entity.copy(syncUuid = finalUuid)
            val cHash = CanonicalEntityHasher.hashBudget(updated, catUuid)
            val expRev = lookupExplicitRevision(SyncEntityType.BUDGET, finalUuid)
            val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.BUDGET, finalUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.BUDGET,
                syncUuid = finalUuid,
                entity = updated,
                backupRowId = rec.backupRowId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !hasAuth,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                parentRefs = mapOf("category" to catUuid)
            )
        }

        // 6. Expenses (two passes so masterExpenseSyncUuid / originalRecurringExpenseSyncUuid resolve cleanly)
        val expOrdMap = assignOrdinals(
            raw.expenses,
            legacyIdSelector = { it.backupRowId },
            natSigSelector = { CanonicalEntityHasher.naturalSignatureExpense(it.entity) }
        )
        val expAssignedUuids = raw.expenses.mapIndexed { idx, rec ->
            val natSig = CanonicalEntityHasher.naturalSignatureExpense(rec.entity)
            val ord = expOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.EXPENSE, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.EXPENSE, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            if (rec.backupRowId > 0L) expUuidByBackupId[rec.backupRowId] = finalUuid
            Triple(rec, finalUuid, originId)
        }

        val resolvedExpenses = expAssignedUuids
            .sortedWith(
                compareBy<Triple<ParsedExpenseRecord, String, String?>> { (rec, _, _) ->
                    val isSelfOrRoot = (rec.entity.masterExpenseId == null || rec.entity.masterExpenseId == rec.backupRowId) &&
                        (rec.entity.originalRecurringExpenseId == null || rec.entity.originalRecurringExpenseId == rec.backupRowId)
                    if (isSelfOrRoot) 0 else 1
                }.thenBy { (rec, _, _) -> rec.backupRowId }
            )
            .map { (rec, finalUuid, originId) ->
                val natSig = CanonicalEntityHasher.naturalSignatureExpense(rec.entity)
                val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
                val catUuid = rec.categorySyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                    ?: catUuidByBackupId[rec.entity.categoryId]
                val cardUuid = rec.cardSyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                    ?: rec.entity.creditCardId?.let { cardUuidByBackupId[it] }
                val isSelfInstallmentMaster = rec.entity.isInstallment && (
                    rec.entity.currentInstallment == 1 ||
                        (rec.backupRowId > 0L && rec.entity.masterExpenseId == rec.backupRowId) ||
                        (rec.masterExpenseSyncUuid != null && rec.masterExpenseSyncUuid == finalUuid)
                )
                val masterUuid = if (isSelfInstallmentMaster) {
                    null
                } else {
                    rec.masterExpenseSyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                        ?: rec.entity.masterExpenseId?.takeIf { it != rec.backupRowId }?.let { expUuidByBackupId[it] }
                }
                val origRecUuid = rec.originalRecurringExpenseSyncUuid?.takeIf {
                    CanonicalEntityHasher.isAuthoritativeSyncUuid(it) && it != finalUuid
                } ?: rec.entity.originalRecurringExpenseId?.takeIf { it != rec.backupRowId }?.let { expUuidByBackupId[it] }

                val updated = rec.entity.copy(syncUuid = finalUuid)
                val cHash = CanonicalEntityHasher.hashExpense(
                    expense = updated,
                    categoryRef = catUuid,
                    cardRef = cardUuid ?: updated.creditCardName?.lowercase(),
                    masterExpenseRef = masterUuid,
                    originalRecurringExpenseRef = origRecUuid
                )
                val expRev = lookupExplicitRevision(SyncEntityType.EXPENSE, finalUuid)
                val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                    synthesizeLegacyOriginRevision(SyncEntityType.EXPENSE, finalUuid, cHash, originId)
                } else null
                ResolvedIncomingItem(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = finalUuid,
                    entity = updated,
                    backupRowId = rec.backupRowId,
                    naturalSignature = natSig,
                    originSourceId = expRev?.originSourceId ?: originId,
                    wasDerivedFromLegacySnapshot = !hasAuth,
                    revision = effectiveRev,
                    hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                    parentRefs = mapOf(
                        "category" to catUuid,
                        "card" to cardUuid,
                        "masterExpense" to if (isSelfInstallmentMaster) "SELF" else masterUuid,
                        "originalRecurringExpense" to origRecUuid
                    )
                )
            }

        // 7. Incomes
        val incOrdMap = assignOrdinals(
            raw.incomes,
            legacyIdSelector = { it.backupRowId },
            natSigSelector = { CanonicalEntityHasher.naturalSignatureIncome(it.entity) }
        )
        val incAssignedUuids = raw.incomes.mapIndexed { idx, rec ->
            val natSig = CanonicalEntityHasher.naturalSignatureIncome(rec.entity)
            val ord = incOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.INCOME, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.INCOME, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            if (rec.backupRowId > 0L) incUuidByBackupId[rec.backupRowId] = finalUuid
            Triple(rec, finalUuid, originId)
        }
        val resolvedIncomes = incAssignedUuids
            .sortedBy { (rec, _, _) ->
                if (rec.entity.originalRecurringIncomeId == null || rec.entity.originalRecurringIncomeId == rec.backupRowId) 0 else 1
            }
            .map { (rec, finalUuid, originId) ->
                val natSig = CanonicalEntityHasher.naturalSignatureIncome(rec.entity)
                val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
                val catUuid = rec.categorySyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                    ?: rec.entity.categoryId?.let { catUuidByBackupId[it] }
                val origRecUuid = rec.originalRecurringIncomeSyncUuid?.takeIf {
                    CanonicalEntityHasher.isAuthoritativeSyncUuid(it) && it != finalUuid
                } ?: rec.entity.originalRecurringIncomeId?.takeIf { it != rec.backupRowId }?.let { incUuidByBackupId[it] }
                val updated = rec.entity.copy(syncUuid = finalUuid)
                val cHash = CanonicalEntityHasher.hashIncome(updated, catUuid, origRecUuid)
                val expRev = lookupExplicitRevision(SyncEntityType.INCOME, finalUuid)
                val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                    synthesizeLegacyOriginRevision(SyncEntityType.INCOME, finalUuid, cHash, originId)
                } else null
                ResolvedIncomingItem(
                    entityType = SyncEntityType.INCOME,
                    syncUuid = finalUuid,
                    entity = updated,
                    backupRowId = rec.backupRowId,
                    naturalSignature = natSig,
                    originSourceId = expRev?.originSourceId ?: originId,
                    wasDerivedFromLegacySnapshot = !hasAuth,
                    revision = effectiveRev,
                    hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                    parentRefs = mapOf(
                        "category" to catUuid,
                        "originalRecurringIncome" to origRecUuid
                    )
                )
            }

        // 8. Split Participants
        val validSplitsPre = raw.splitParticipants.mapNotNull { rec ->
            val expUuid = rec.expenseSyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                ?: expUuidByBackupId[rec.entity.expenseId]
                ?: return@mapNotNull null
            rec to expUuid
        }
        val splitOrdMap = assignOrdinals(
            validSplitsPre,
            legacyIdSelector = { it.first.backupRowId },
            natSigSelector = { (rec, expUuid) -> CanonicalEntityHasher.naturalSignatureSplitParticipant(rec.entity, expUuid) }
        )
        val resolvedSplits = validSplitsPre.mapIndexed { idx, (rec, expUuid) ->
            val natSig = CanonicalEntityHasher.naturalSignatureSplitParticipant(rec.entity, expUuid)
            val ord = splitOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            val updated = rec.entity.copy(syncUuid = finalUuid)
            val cHash = CanonicalEntityHasher.hashSplitParticipant(updated, expUuid)
            val expRev = lookupExplicitRevision(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, finalUuid)
            val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, finalUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                syncUuid = finalUuid,
                entity = updated,
                backupRowId = rec.backupRowId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !hasAuth,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                parentRefs = mapOf("expense" to expUuid)
            )
        }

        // 9. Expense Reminders (1-to-1 keyed by parent expenseSyncUuid)
        val resolvedReminders = raw.reminders.mapNotNull { rec ->
            val expUuid = rec.rawExpenseSyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                ?: expUuidByBackupId[rec.entity.expenseId]
                ?: return@mapNotNull null
            val natSig = CanonicalEntityHasher.naturalSignatureReminder(expUuid)
            val cHash = CanonicalEntityHasher.hashReminder(rec.entity, expUuid)
            val expRev = lookupExplicitRevision(SyncEntityType.EXPENSE_REMINDER, expUuid)
            val originId = expRev?.originSourceId ?: if (!raw.hasCausalMetadata) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.EXPENSE_REMINDER, natSig, 1)
            } else null
            val effectiveRev = expRev ?: if (originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.EXPENSE_REMINDER, expUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.EXPENSE_REMINDER,
                syncUuid = expUuid,
                entity = rec.entity,
                backupRowId = rec.entity.expenseId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !raw.hasCausalMetadata,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                parentRefs = mapOf("expense" to expUuid)
            )
        }

        // 10. Goal Contributions
        val validGcPre = raw.goalContributions.mapNotNull { rec ->
            val goalUuid = rec.goalSyncUuid?.takeIf { CanonicalEntityHasher.isAuthoritativeSyncUuid(it) }
                ?: goalUuidByBackupId[rec.entity.goalId]
                ?: return@mapNotNull null
            rec to goalUuid
        }
        val gcOrdMap = assignOrdinals(
            validGcPre,
            legacyIdSelector = { it.first.backupRowId },
            natSigSelector = { (rec, goalUuid) -> CanonicalEntityHasher.naturalSignatureGoalContribution(rec.entity, goalUuid) }
        )
        val resolvedContributions = validGcPre.mapIndexed { idx, (rec, goalUuid) ->
            val natSig = CanonicalEntityHasher.naturalSignatureGoalContribution(rec.entity, goalUuid)
            val ord = gcOrdMap[idx] ?: 1
            val hasAuth = CanonicalEntityHasher.isAuthoritativeSyncUuid(rec.rawSyncUuid)
            val expRevPreview = if (hasAuth) lookupExplicitRevision(SyncEntityType.GOAL_CONTRIBUTION, rec.rawSyncUuid!!.trim()) else null
            val originId = expRevPreview?.originSourceId ?: if (!hasAuth) {
                CanonicalEntityHasher.buildOriginSourceId(snapshotId, SyncEntityType.GOAL_CONTRIBUTION, natSig, ord)
            } else null
            val finalUuid = if (hasAuth) rec.rawSyncUuid!!.trim() else CanonicalEntityHasher.deriveLegacySyncUuid(originId!!)
            val updated = rec.entity.copy(syncUuid = finalUuid)
            val cHash = CanonicalEntityHasher.hashGoalContribution(updated, goalUuid)
            val expRev = lookupExplicitRevision(SyncEntityType.GOAL_CONTRIBUTION, finalUuid)
            val effectiveRev = expRev ?: if (!hasAuth && originId != null) {
                synthesizeLegacyOriginRevision(SyncEntityType.GOAL_CONTRIBUTION, finalUuid, cHash, originId)
            } else null
            ResolvedIncomingItem(
                entityType = SyncEntityType.GOAL_CONTRIBUTION,
                syncUuid = finalUuid,
                entity = updated,
                backupRowId = rec.backupRowId,
                naturalSignature = natSig,
                originSourceId = originId,
                wasDerivedFromLegacySnapshot = !hasAuth,
                revision = effectiveRev,
                hasProvenCausalRevision = raw.hasCausalMetadata && expRev != null,
                parentRefs = mapOf("goal" to goalUuid)
            )
        }

        return NormalizedBackupBundle(
            sourceFormat = raw.sourceFormat,
            schemaVersion = raw.schemaVersion,
            hasCausalMetadata = raw.hasCausalMetadata,
            exporterDeviceId = raw.exporterDeviceId,
            exporterOpSeq = raw.exporterOpSeq,
            backupSnapshotId = snapshotId,
            categories = resolvedCategories,
            creditCards = resolvedCards,
            paymentMethods = resolvedPaymentMethods,
            goals = resolvedGoals,
            budgets = resolvedBudgets,
            expenses = resolvedExpenses,
            incomes = resolvedIncomes,
            splitParticipants = resolvedSplits,
            reminders = resolvedReminders,
            goalContributions = resolvedContributions,
            incomingTombstones = raw.syncTombstones
        )
    }

    // =========================================================================
    // PHASE 1: READ-ONLY CAUSAL & IDENTITY ANALYSIS (ZERO FINANCIAL MUTATIONS)
    // =========================================================================

    suspend fun analyzeSnapshot(raw: ParsedBackupSnapshot): BackupMergePlan {
        val bundle = normalizeSnapshot(raw)

        // Ensure baseline entity_revisions exist for any migrated or direct-DAO rows
        db.withTransaction {
            SyncRevisionTracker(db).ensureBaselineRevisionsInTransaction()
        }

        val localSnapshot = db.withTransaction {
            captureLocalStateSnapshot()
        }

        val resolutionTable = TypedIdentityResolutionTable()
        localSnapshot.populateInitialResolutionTable(resolutionTable)

        val conflicts = mutableListOf<BackupMergeConflict>()
        var autoInserts = 0
        var autoUpdates = 0
        var noOps = 0

        fun <T> recordDecision(
            list: MutableList<PlannedEntityDecision<T>>,
            decision: PlannedEntityDecision<T>
        ) {
            list.add(decision)
            when (decision) {
                is PlannedEntityDecision.AutoInsert -> autoInserts++
                is PlannedEntityDecision.AutoUpdate -> autoUpdates++
                is PlannedEntityDecision.NoOp -> noOps++
                is PlannedEntityDecision.PendingConflict -> conflicts.add(decision.conflict)
            }
        }

        // 1. Payment Methods (catalog keyed by code)
        val pmDecisions = mutableListOf<PlannedEntityDecision<PaymentMethodConfig>>()
        for (item in bundle.paymentMethods) {
            val remoteHash = CanonicalEntityHasher.hashPaymentMethod(item.entity)
            val decision = analyzeEntityItem(
                item = item,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = true,
                summaryTitle = item.entity.label,
                localSummaryProvider = { loc -> "${loc.label} (${loc.code}) • ativo=${loc.isEnabled}" },
                remoteSummary = "${item.entity.label} (${item.entity.code}) • ativo=${item.entity.isEnabled}"
            )
            recordDecision(pmDecisions, decision)
        }

        // 2. Credit Cards (catalog keyed by name)
        val cardDecisions = mutableListOf<PlannedEntityDecision<CreditCard>>()
        for (item in bundle.creditCards) {
            val remoteHash = CanonicalEntityHasher.hashCreditCard(item.entity)
            val decision = analyzeEntityItem(
                item = item,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = true,
                summaryTitle = "Cartão ${item.entity.name}",
                localSummaryProvider = { loc ->
                    "Cartão ${loc.name} • fecha dia ${loc.closingDay ?: "-"}, vence dia ${loc.dueDay ?: "-"}"
                },
                remoteSummary = "Cartão ${item.entity.name} • fecha dia ${item.entity.closingDay ?: "-"}, vence dia ${item.entity.dueDay ?: "-"}"
            )
            recordDecision(cardDecisions, decision)
        }

        // 3. Categories (roots then children)
        val catDecisions = mutableListOf<PlannedEntityDecision<Category>>()
        for (item in bundle.categories) {
            val resolvedParentUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.CATEGORY,
                item.parentRefs["parentCategory"]
            )
            val remoteHash = CanonicalEntityHasher.hashCategory(item.entity, resolvedParentUuid)
            val decision = analyzeEntityItem(
                item = item,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = true,
                summaryTitle = "Categoria ${item.entity.name}",
                localSummaryProvider = { loc -> "${loc.icon} ${loc.name} (${loc.type})" },
                remoteSummary = "${item.entity.icon} ${item.entity.name} (${item.entity.type})"
            )
            recordDecision(catDecisions, decision)
        }

        // 4. Financial Goals
        val goalDecisions = mutableListOf<PlannedEntityDecision<FinancialGoal>>()
        for (item in bundle.goals) {
            val remoteHash = CanonicalEntityHasher.hashFinancialGoal(item.entity)
            val decision = analyzeEntityItem(
                item = item,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = "Meta: ${item.entity.title}",
                localSummaryProvider = { loc ->
                    "${loc.title} • Alvo ${MoneyFormatter.formatCents(loc.targetCents)} (inicial ${MoneyFormatter.formatCents(loc.initialSavedCents)})"
                },
                remoteSummary = "${item.entity.title} • Alvo ${MoneyFormatter.formatCents(item.entity.targetCents)} (inicial ${MoneyFormatter.formatCents(item.entity.initialSavedCents)})"
            )
            recordDecision(goalDecisions, decision)
        }

        // 5. Budgets
        val budgetDecisions = mutableListOf<PlannedEntityDecision<Budget>>()
        for (item in bundle.budgets) {
            val resolvedCatUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.CATEGORY,
                item.parentRefs["category"]
            )
            val adjustedNatSig = CanonicalEntityHasher.naturalSignatureBudget(item.entity, resolvedCatUuid)
            val adjustedItem = item.copy(naturalSignature = adjustedNatSig)
            val remoteHash = CanonicalEntityHasher.hashBudget(item.entity, resolvedCatUuid)
            val decision = analyzeEntityItem(
                item = adjustedItem,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = "Orçamento ${item.entity.yearMonth}",
                localSummaryProvider = { loc ->
                    "Período ${loc.yearMonth} • Teto ${MoneyFormatter.formatCents(loc.limitCents)} (alerta ${loc.alertThresholdPercent}%)"
                },
                remoteSummary = "Período ${item.entity.yearMonth} • Teto ${MoneyFormatter.formatCents(item.entity.limitCents)} (alerta ${item.entity.alertThresholdPercent}%)"
            )
            recordDecision(budgetDecisions, decision)
        }

        // 6. Expenses (masters then children)
        val expenseDecisions = mutableListOf<PlannedEntityDecision<Expense>>()
        for (item in bundle.expenses) {
            val resolvedCatUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.CATEGORY,
                item.parentRefs["category"]
            )
            val resolvedCardUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.CREDIT_CARD,
                item.parentRefs["card"]
            )
            val rawMaster = item.parentRefs["masterExpense"]
            val resolvedMasterUuid = if (rawMaster == "SELF") {
                null
            } else {
                resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.EXPENSE, rawMaster)
            }
            val resolvedOrigRecUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.EXPENSE,
                item.parentRefs["originalRecurringExpense"]
            )
            val remoteHash = CanonicalEntityHasher.hashExpense(
                expense = item.entity,
                categoryRef = resolvedCatUuid,
                cardRef = resolvedCardUuid ?: item.entity.creditCardName?.lowercase(),
                masterExpenseRef = resolvedMasterUuid,
                originalRecurringExpenseRef = resolvedOrigRecUuid
            )
            val decision = analyzeEntityItem(
                item = item,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = item.entity.description.ifBlank { "Despesa" },
                localSummaryProvider = { loc ->
                    "${loc.description} • ${MoneyFormatter.formatCents(loc.effectiveCents)} • ${PtBrDateUtils.formatDdMmYyyy(loc.date)} (${loc.month})"
                },
                remoteSummary = "${item.entity.description} • ${MoneyFormatter.formatCents(item.entity.effectiveCents)} • ${PtBrDateUtils.formatDdMmYyyy(item.entity.date)} (${item.entity.month})"
            )
            recordDecision(expenseDecisions, decision)
        }

        // 7. Incomes
        val incomeDecisions = mutableListOf<PlannedEntityDecision<Income>>()
        for (item in bundle.incomes) {
            val resolvedCatUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.CATEGORY,
                item.parentRefs["category"]
            )
            val resolvedOrigRecUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.INCOME,
                item.parentRefs["originalRecurringIncome"]
            )
            val remoteHash = CanonicalEntityHasher.hashIncome(
                income = item.entity,
                categoryRef = resolvedCatUuid,
                originalRecurringIncomeRef = resolvedOrigRecUuid
            )
            val decision = analyzeEntityItem(
                item = item,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = item.entity.description.ifBlank { "Receita" },
                localSummaryProvider = { loc ->
                    "${loc.description} • ${MoneyFormatter.formatCents(loc.effectiveCents)} • ${PtBrDateUtils.formatDdMmYyyy(loc.date)} (${loc.month})"
                },
                remoteSummary = "${item.entity.description} • ${MoneyFormatter.formatCents(item.entity.effectiveCents)} • ${PtBrDateUtils.formatDdMmYyyy(item.entity.date)} (${item.entity.month})"
            )
            recordDecision(incomeDecisions, decision)
        }

        // 8. Split Participants (resolving parent expense strictly via SyncEntityType.EXPENSE)
        val splitDecisions = mutableListOf<PlannedEntityDecision<ExpenseSplitParticipant>>()
        for (item in bundle.splitParticipants) {
            val canonicalExpUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.EXPENSE,
                item.parentRefs["expense"]
            ) ?: continue
            val adjustedNatSig = CanonicalEntityHasher.naturalSignatureSplitParticipant(item.entity, canonicalExpUuid)
            val adjustedItem = item.copy(naturalSignature = adjustedNatSig)
            val remoteHash = CanonicalEntityHasher.hashSplitParticipant(item.entity, canonicalExpUuid)
            val decision = analyzeEntityItem(
                item = adjustedItem,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = "Rateio: ${item.entity.participantName}",
                localSummaryProvider = { loc ->
                    "${loc.participantName} • ${MoneyFormatter.formatCents(loc.amountCents)} • quitado=${if (loc.isSettled) "Sim" else "Não"}"
                },
                remoteSummary = "${item.entity.participantName} • ${MoneyFormatter.formatCents(item.entity.amountCents)} • quitado=${if (item.entity.isSettled) "Sim" else "Não"}"
            )
            recordDecision(splitDecisions, decision)
        }

        // 9. Expense Reminders (1-to-1 with canonical parent expenseSyncUuid)
        val reminderDecisions = mutableListOf<PlannedEntityDecision<ExpenseReminder>>()
        for (item in bundle.reminders) {
            val canonicalExpUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.EXPENSE,
                item.parentRefs["expense"]
            ) ?: continue
            val adjustedNatSig = CanonicalEntityHasher.naturalSignatureReminder(canonicalExpUuid)
            // Note: reminder's primary logical identity IS its parent expense's canonical syncUuid
            val adjustedItem = item.copy(
                syncUuid = canonicalExpUuid,
                naturalSignature = adjustedNatSig
            )
            val remoteHash = CanonicalEntityHasher.hashReminder(item.entity, canonicalExpUuid)
            val decision = analyzeEntityItem(
                item = adjustedItem,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = "Lembrete de vencimento",
                localSummaryProvider = { loc ->
                    "Dia ${loc.reminderDay} às %02d:%02d • ativo=${loc.isEnabled}".format(loc.reminderHour, loc.reminderMinute)
                },
                remoteSummary = "Dia ${item.entity.reminderDay} às %02d:%02d • ativo=${item.entity.isEnabled}".format(item.entity.reminderHour, item.entity.reminderMinute)
            )
            recordDecision(reminderDecisions, decision)
        }

        // 10. Goal Contributions (resolving parent goal strictly via SyncEntityType.FINANCIAL_GOAL)
        val contributionDecisions = mutableListOf<PlannedEntityDecision<GoalContribution>>()
        for (item in bundle.goalContributions) {
            val canonicalGoalUuid = resolutionTable.resolveCanonicalUuidOrNull(
                SyncEntityType.FINANCIAL_GOAL,
                item.parentRefs["goal"]
            ) ?: continue
            val adjustedNatSig = CanonicalEntityHasher.naturalSignatureGoalContribution(item.entity, canonicalGoalUuid)
            val adjustedItem = item.copy(naturalSignature = adjustedNatSig)
            val remoteHash = CanonicalEntityHasher.hashGoalContribution(item.entity, canonicalGoalUuid)
            val decision = analyzeEntityItem(
                item = adjustedItem,
                remoteContentHash = remoteHash,
                localSnapshot = localSnapshot,
                resolutionTable = resolutionTable,
                isCatalogType = false,
                summaryTitle = "Aporte em meta",
                localSummaryProvider = { loc ->
                    "${MoneyFormatter.formatCents(loc.amountCents)} em ${PtBrDateUtils.formatDdMmYyyy(loc.timestampMillis)}${loc.notes?.let { " • $it" }.orEmpty()}"
                },
                remoteSummary = "${MoneyFormatter.formatCents(item.entity.amountCents)} em ${PtBrDateUtils.formatDdMmYyyy(item.entity.timestampMillis)}${item.entity.notes?.let { " • $it" }.orEmpty()}"
            )
            recordDecision(contributionDecisions, decision)
        }

        // 11. Incoming Tombstones vs Local Active Entities (Zero Silent Deletions!)
        val tombstoneDecisions = mutableListOf<PlannedEntityDecision<Any>>()
        val autoAdoptedTombstones = mutableListOf<SyncTombstoneEntity>()
        val incomingActiveKeys = buildSet {
            bundle.categories.forEach { add("${SyncEntityType.CATEGORY.name}:${it.syncUuid}") }
            bundle.creditCards.forEach { add("${SyncEntityType.CREDIT_CARD.name}:${it.syncUuid}") }
            bundle.paymentMethods.forEach { add("${SyncEntityType.PAYMENT_METHOD.name}:${it.syncUuid}") }
            bundle.goals.forEach { add("${SyncEntityType.FINANCIAL_GOAL.name}:${it.syncUuid}") }
            bundle.budgets.forEach { add("${SyncEntityType.BUDGET.name}:${it.syncUuid}") }
            bundle.expenses.forEach { add("${SyncEntityType.EXPENSE.name}:${it.syncUuid}") }
            bundle.incomes.forEach { add("${SyncEntityType.INCOME.name}:${it.syncUuid}") }
            bundle.splitParticipants.forEach { add("${SyncEntityType.EXPENSE_SPLIT_PARTICIPANT.name}:${it.syncUuid}") }
            bundle.reminders.forEach { add("${SyncEntityType.EXPENSE_REMINDER.name}:${it.syncUuid}") }
            bundle.goalContributions.forEach { add("${SyncEntityType.GOAL_CONTRIBUTION.name}:${it.syncUuid}") }
        }

        for (remoteTomb in bundle.incomingTombstones) {
            val type = SyncEntityType.fromNameOrNull(remoteTomb.entityType) ?: continue
            if (incomingActiveKeys.contains("${type.name}:${remoteTomb.syncUuid}")) continue

            val matchedLocalActive = localSnapshot.findActiveMatchForTombstone(type, remoteTomb)
            if (matchedLocalActive == null) {
                val existingLocalTomb = localSnapshot.findTombstoneMatch(type, remoteTomb.syncUuid, remoteTomb.originSourceId, LinkedAliasesPayload.fromJsonString(remoteTomb.linkedAliasesJson))
                if (existingLocalTomb == null) {
                    autoAdoptedTombstones.add(remoteTomb)
                } else {
                    noOps++
                }
                continue
            }

            // Local active record exists for an incoming tombstone!
            val localRev = matchedLocalActive.revision
            val tL = localRev.currentToken.trim()
            val aL = CausalLineageEngine.parseStrictAncestors(localRev.ancestorTokensJson, tL)
            val tDelR = remoteTomb.deleteToken.trim()
            val aDelR = CausalLineageEngine.parseStrictAncestors(remoteTomb.ancestorTokensJson, tDelR)

            if (tDelR.isNotEmpty() && tDelR in aL) {
                // Local active revision was already created/resolved AFTER this remote deletion token!
                noOps++
                continue
            }

            val conflictType = if (tL.isNotEmpty() && tL in aDelR) {
                BackupConflictType.REMOTE_DELETION_CONFIRMATION
            } else {
                BackupConflictType.DELETE_VS_EDIT_CONFLICT
            }
            val conflict = BackupMergeConflict(
                conflictId = "tomb_${type.name}_${matchedLocalActive.syncUuid}_${remoteTomb.syncUuid}",
                entityType = type,
                conflictType = conflictType,
                localSyncUuid = matchedLocalActive.syncUuid,
                incomingSyncUuid = remoteTomb.syncUuid,
                resolvedViaAlias = matchedLocalActive.syncUuid != remoteTomb.syncUuid,
                title = matchedLocalActive.summaryTitle,
                localSummary = matchedLocalActive.summaryDetails,
                backupSummary = "Excluído no backup recebido",
                reasonDescription = if (conflictType == BackupConflictType.REMOTE_DELETION_CONFIRMATION) {
                    "Este registro foi excluído no backup recebido. Confirme se deseja manter no aparelho ou aplicar a exclusão."
                } else {
                    "Este registro foi editado localmente e excluído no backup recebido de forma concorrente."
                }
            )
            val decision = PlannedEntityDecision.PendingConflict<Any>(
                conflict = conflict,
                localSyncUuid = matchedLocalActive.syncUuid,
                localRowId = matchedLocalActive.rowId,
                incoming = null,
                remoteTombstone = remoteTomb
            )
            tombstoneDecisions.add(decision)
            conflicts.add(conflict)
        }

        val session = InternalMergeSession(
            bundle = bundle,
            expectedLocalItemStates = localSnapshot.expectedItemStateMap,
            initialResolutionTableSnapshot = localSnapshot.exportInitialResolutionSnapshot(),
            categoryDecisions = catDecisions,
            cardDecisions = cardDecisions,
            paymentMethodDecisions = pmDecisions,
            goalDecisions = goalDecisions,
            budgetDecisions = budgetDecisions,
            expenseDecisions = expenseDecisions,
            incomeDecisions = incomeDecisions,
            splitDecisions = splitDecisions,
            reminderDecisions = reminderDecisions,
            contributionDecisions = contributionDecisions,
            tombstoneDecisions = tombstoneDecisions,
            autoAdoptedTombstones = autoAdoptedTombstones
        )

        return BackupMergePlan(
            sourceFormat = bundle.sourceFormat,
            sourceSchemaVersion = bundle.schemaVersion,
            hasCausalMetadata = bundle.hasCausalMetadata,
            conflicts = conflicts,
            autoInsertCount = autoInserts,
            autoUpdateCount = autoUpdates,
            noOpCount = noOps,
            internalSession = session
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> analyzeEntityItem(
        item: ResolvedIncomingItem<T>,
        remoteContentHash: String,
        localSnapshot: LocalDatabaseReadSnapshot,
        resolutionTable: TypedIdentityResolutionTable,
        isCatalogType: Boolean,
        summaryTitle: String,
        localSummaryProvider: (T) -> String,
        remoteSummary: String
    ): PlannedEntityDecision<T> {
        val type = item.entityType
        val incomingAliases = LinkedAliasesPayload.fromJsonString(item.revision?.linkedAliasesJson)

        // Step 1: Resolve against active local entities of the EXACT SAME SyncEntityType
        val activeMatches = localSnapshot.findActiveMatches(
            entityType = type,
            incomingUuid = item.syncUuid,
            incomingOriginSourceId = item.originSourceId,
            incomingAliases = incomingAliases
        )

        if (activeMatches.size > 1) {
            // Multiple distinct local rows claim aliases matching the incoming record -> never guess!
            val primary = activeMatches.first()
            val conflict = BackupMergeConflict(
                conflictId = "multi_${type.name}_${item.syncUuid}",
                entityType = type,
                conflictType = BackupConflictType.CONCURRENT_MODIFICATION,
                localSyncUuid = primary.syncUuid,
                incomingSyncUuid = item.syncUuid,
                resolvedViaAlias = true,
                title = summaryTitle,
                localSummary = localSummaryProvider(primary.entity as T),
                backupSummary = remoteSummary,
                reasonDescription = "Mais de um registro local possui vínculo de identidade compatível com este item do backup."
            )
            return PlannedEntityDecision.PendingConflict(
                conflict = conflict,
                localSyncUuid = primary.syncUuid,
                localRowId = primary.rowId,
                incoming = item
            )
        }

        if (activeMatches.size == 1) {
            val localEntry = activeMatches.single()
            val resolvedViaAlias = localEntry.syncUuid != item.syncUuid
            if (resolvedViaAlias) {
                resolutionTable.registerAliasResolution(
                    entityType = type,
                    incomingSyncUuid = item.syncUuid,
                    canonicalLocalSyncUuid = localEntry.syncUuid,
                    localRowId = localEntry.rowId
                )
            } else {
                resolutionTable.registerCanonicalLocalId(type, localEntry.syncUuid, localEntry.rowId)
            }

            val localRev = localEntry.revision
            val localHash = localEntry.contentHash
            val localAliases = LinkedAliasesPayload.fromJsonString(localRev.linkedAliasesJson)

            // Check if this exact legacy hash was already acknowledged on localEntry (e.g. after KeepLocal or LinkToExisting)
            val ackByOrigin = item.originSourceId?.let { localAliases.acknowledgedLegacyHashes["origin:$it"] }
            val ackByUuid = localAliases.acknowledgedLegacyHashes["uuid:${item.syncUuid}"]
            val remoteToken = item.revision?.currentToken.orEmpty()
            val isUneditedLegacyToken = !item.hasProvenCausalRevision || remoteToken.startsWith("1:origin:")

            if (isUneditedLegacyToken && (ackByOrigin == remoteContentHash || ackByUuid == remoteContentHash)) {
                return PlannedEntityDecision.NoOp(
                    entityType = type,
                    localSyncUuid = localEntry.syncUuid,
                    incoming = item,
                    advanceMetadataToRemote = false,
                    mergeAliasIntoLocal = resolvedViaAlias
                )
            }

            // Catalog untouched-seed fast path ("1:seed:0")
            if (isCatalogType) {
                val localIsSeed = localRev.writerDeviceId == "seed" && localRev.rev == 1L
                val remoteIsSeed = item.revision?.writerDeviceId == "seed" && item.revision.rev == 1L
                if (localHash == remoteContentHash || remoteIsSeed) {
                    return PlannedEntityDecision.NoOp(
                        entityType = type,
                        localSyncUuid = localEntry.syncUuid,
                        incoming = item,
                        advanceMetadataToRemote = false,
                        mergeAliasIntoLocal = resolvedViaAlias
                    )
                }
                if (localIsSeed && item.hasProvenCausalRevision && !remoteIsSeed) {
                    return PlannedEntityDecision.AutoUpdate(
                        localSyncUuid = localEntry.syncUuid,
                        localRowId = localEntry.rowId,
                        incoming = item,
                        resolvedViaAlias = resolvedViaAlias
                    )
                }
            }

            // If incoming comes from a legacy backup without proven causal metadata:
            if (!item.hasProvenCausalRevision || item.revision == null) {
                if (localHash == remoteContentHash) {
                    return PlannedEntityDecision.NoOp(
                        entityType = type,
                        localSyncUuid = localEntry.syncUuid,
                        incoming = item,
                        advanceMetadataToRemote = false,
                        mergeAliasIntoLocal = resolvedViaAlias
                    )
                }
                // Check if local revision already descends from synthesized legacy initial token
                val synthToken = item.revision?.currentToken
                val localStrictAncestors = CausalLineageEngine.parseStrictAncestors(
                    localRev.ancestorTokensJson,
                    localRev.currentToken
                )
                if (!synthToken.isNullOrBlank() && synthToken in localStrictAncestors) {
                    return PlannedEntityDecision.NoOp(
                        entityType = type,
                        localSyncUuid = localEntry.syncUuid,
                        incoming = item,
                        advanceMetadataToRemote = false,
                        mergeAliasIntoLocal = resolvedViaAlias
                    )
                }

                val conflict = BackupMergeConflict(
                    conflictId = "legrev_${type.name}_${localEntry.syncUuid}_${item.syncUuid}",
                    entityType = type,
                    conflictType = BackupConflictType.UNVERIFIED_LEGACY_REVISION,
                    localSyncUuid = localEntry.syncUuid,
                    incomingSyncUuid = item.syncUuid,
                    resolvedViaAlias = resolvedViaAlias,
                    title = summaryTitle,
                    localSummary = localSummaryProvider(localEntry.entity as T),
                    backupSummary = remoteSummary,
                    reasonDescription = "O backup legado possui valores diferentes para este registro sem histórico causal verificável."
                )
                return PlannedEntityDecision.PendingConflict(
                    conflict = conflict,
                    localSyncUuid = localEntry.syncUuid,
                    localRowId = localEntry.rowId,
                    incoming = item
                )
            }

            // Both sides have causal revisions -> compare opaque tokens and strict ancestors!
            val remoteRev = item.revision
            return when (
                val cmp = CausalLineageEngine.compareRevisions(
                    localRev = localRev,
                    localContentHash = localHash,
                    remoteRev = remoteRev,
                    remoteContentHash = remoteContentHash
                )
            ) {
                is CausalComparisonOutcome.IdempotentSameRevision,
                is CausalComparisonOutcome.IdempotentSameContent -> PlannedEntityDecision.NoOp(
                    entityType = type,
                    localSyncUuid = localEntry.syncUuid,
                    incoming = item,
                    advanceMetadataToRemote = false,
                    mergeAliasIntoLocal = resolvedViaAlias
                )

                is CausalComparisonOutcome.IdenticalContentAdvanceMetadata -> PlannedEntityDecision.NoOp(
                    entityType = type,
                    localSyncUuid = localEntry.syncUuid,
                    incoming = item,
                    advanceMetadataToRemote = !resolvedViaAlias,
                    mergeAliasIntoLocal = resolvedViaAlias
                )

                is CausalComparisonOutcome.LocalStrictlyNewer -> PlannedEntityDecision.NoOp(
                    entityType = type,
                    localSyncUuid = localEntry.syncUuid,
                    incoming = item,
                    advanceMetadataToRemote = false,
                    mergeAliasIntoLocal = resolvedViaAlias
                )

                is CausalComparisonOutcome.RemoteStrictlyNewer -> PlannedEntityDecision.AutoUpdate(
                    localSyncUuid = localEntry.syncUuid,
                    localRowId = localEntry.rowId,
                    incoming = item,
                    resolvedViaAlias = resolvedViaAlias
                )

                is CausalComparisonOutcome.Conflict -> {
                    val reason = when (cmp.conflictType) {
                        BackupConflictType.ANCESTRY_UNPROVEN_OR_TRUNCATED ->
                            "O histórico de revisões excedeu a janela máxima de ancestralidade e não permite provar precedência automática."
                        else -> if (resolvedViaAlias) {
                            "Registro vinculado por alias recebeu edição independente em outro aparelho sem ancestralidade causal compartilhada."
                        } else {
                            "Este registro foi editado de forma independente neste aparelho e no backup recebido."
                        }
                    }
                    val conflict = BackupMergeConflict(
                        conflictId = "cmp_${type.name}_${localEntry.syncUuid}_${item.syncUuid}",
                        entityType = type,
                        conflictType = cmp.conflictType,
                        localSyncUuid = localEntry.syncUuid,
                        incomingSyncUuid = item.syncUuid,
                        resolvedViaAlias = resolvedViaAlias,
                        title = summaryTitle,
                        localSummary = localSummaryProvider(localEntry.entity as T),
                        backupSummary = remoteSummary,
                        reasonDescription = reason
                    )
                    PlannedEntityDecision.PendingConflict(
                        conflict = conflict,
                        localSyncUuid = localEntry.syncUuid,
                        localRowId = localEntry.rowId,
                        incoming = item
                    )
                }
            }
        }

        // Step 2: Check Local Tombstones of the EXACT SAME SyncEntityType (Prevent Silent Resurrection!)
        val matchedTombstone = localSnapshot.findTombstoneMatch(
            entityType = type,
            incomingUuid = item.syncUuid,
            incomingOriginSourceId = item.originSourceId,
            incomingAliases = incomingAliases
        )
        if (matchedTombstone != null) {
            val tombStrictAncestors = CausalLineageEngine.parseStrictAncestors(
                matchedTombstone.ancestorTokensJson,
                matchedTombstone.deleteToken
            )
            val tombAliases = LinkedAliasesPayload.fromJsonString(matchedTombstone.linkedAliasesJson)
            val remoteToken = item.revision?.currentToken.orEmpty()
            val ackByOrigin = item.originSourceId?.let { tombAliases.acknowledgedLegacyHashes["origin:$it"] }
            val ackByUuid = tombAliases.acknowledgedLegacyHashes["uuid:${item.syncUuid}"]

            if ((remoteToken.isNotEmpty() && remoteToken in tombStrictAncestors) ||
                ackByOrigin == remoteContentHash ||
                ackByUuid == remoteContentHash
            ) {
                // Causally proven deleted after remoteToken (or already acknowledged before/after deletion) -> stay deleted!
                return PlannedEntityDecision.NoOp(
                    entityType = type,
                    localSyncUuid = matchedTombstone.syncUuid,
                    incoming = item
                )
            }

            val conflictType = if (item.hasProvenCausalRevision) {
                BackupConflictType.DELETE_VS_EDIT_CONFLICT
            } else {
                BackupConflictType.DELETED_LOCALLY_VS_PRESENT_IN_BACKUP
            }
            val conflict = BackupMergeConflict(
                conflictId = "restomb_${type.name}_${matchedTombstone.syncUuid}_${item.syncUuid}",
                entityType = type,
                conflictType = conflictType,
                localSyncUuid = matchedTombstone.syncUuid,
                incomingSyncUuid = item.syncUuid,
                resolvedViaAlias = matchedTombstone.syncUuid != item.syncUuid,
                title = summaryTitle,
                localSummary = "Excluído neste aparelho",
                backupSummary = remoteSummary,
                reasonDescription = if (conflictType == BackupConflictType.DELETE_VS_EDIT_CONFLICT) {
                    "Este registro foi excluído neste aparelho, mas possui uma edição concorrente no backup."
                } else {
                    "Este registro foi excluído anteriormente neste aparelho, mas ainda consta no backup legado."
                }
            )
            return PlannedEntityDecision.PendingConflict(
                conflict = conflict,
                localSyncUuid = matchedTombstone.syncUuid,
                localRowId = null,
                incoming = item,
                localTombstone = matchedTombstone
            )
        }

        // Step 3: Natural-Signature Inspection for Catalogs vs Unlinked Legacy Financial Records
        val natCandidates = localSnapshot.findNaturalSignatureCandidates(type, item.naturalSignature)
        if (natCandidates.isNotEmpty()) {
            if (isCatalogType) {
                val primaryCat = natCandidates.first()
                val localRev = primaryCat.revision
                val localIsSeed = localRev.writerDeviceId == "seed" && localRev.rev == 1L
                val remoteIsSeed = item.revision?.writerDeviceId == "seed" && item.revision.rev == 1L

                if (primaryCat.contentHash == remoteContentHash || remoteIsSeed) {
                    resolutionTable.registerAliasResolution(
                        entityType = type,
                        incomingSyncUuid = item.syncUuid,
                        canonicalLocalSyncUuid = primaryCat.syncUuid,
                        localRowId = primaryCat.rowId
                    )
                    return PlannedEntityDecision.NoOp(
                        entityType = type,
                        localSyncUuid = primaryCat.syncUuid,
                        incoming = item,
                        mergeAliasIntoLocal = true
                    )
                }
                if (localIsSeed && item.hasProvenCausalRevision) {
                    resolutionTable.registerAliasResolution(
                        entityType = type,
                        incomingSyncUuid = item.syncUuid,
                        canonicalLocalSyncUuid = primaryCat.syncUuid,
                        localRowId = primaryCat.rowId
                    )
                    return PlannedEntityDecision.AutoUpdate(
                        localSyncUuid = primaryCat.syncUuid,
                        localRowId = primaryCat.rowId,
                        incoming = item,
                        resolvedViaAlias = true
                    )
                }
                if (type == SyncEntityType.PAYMENT_METHOD) {
                    resolutionTable.registerAliasResolution(
                        entityType = type,
                        incomingSyncUuid = item.syncUuid,
                        canonicalLocalSyncUuid = primaryCat.syncUuid,
                        localRowId = primaryCat.rowId
                    )
                    val conflict = BackupMergeConflict(
                        conflictId = "pmcode_${primaryCat.syncUuid}_${item.syncUuid}",
                        entityType = type,
                        conflictType = BackupConflictType.CONCURRENT_MODIFICATION,
                        localSyncUuid = primaryCat.syncUuid,
                        incomingSyncUuid = item.syncUuid,
                        resolvedViaAlias = true,
                        title = summaryTitle,
                        localSummary = localSummaryProvider(primaryCat.entity as T),
                        backupSummary = remoteSummary,
                        reasonDescription = "A configuração deste meio de pagamento difere entre o aparelho e o backup."
                    )
                    return PlannedEntityDecision.PendingConflict(
                        conflict = conflict,
                        localSyncUuid = primaryCat.syncUuid,
                        localRowId = primaryCat.rowId,
                        incoming = item
                    )
                }
            }

            // Financial records (or customized legacy catalogs) from an unlinked legacy origin NEVER auto-associate!
            if (!item.hasProvenCausalRevision || item.wasDerivedFromLegacySnapshot) {
                val options = natCandidates.map { cand ->
                    ExistingCandidateOption(
                        localSyncUuid = cand.syncUuid,
                        localRowId = cand.rowId,
                        summaryTitle = summaryTitle,
                        summaryDetails = localSummaryProvider(cand.entity as T)
                    )
                }
                val conflict = BackupMergeConflict(
                    conflictId = "ambleg_${type.name}_${item.syncUuid}",
                    entityType = type,
                    conflictType = BackupConflictType.AMBIGUOUS_LEGACY_MATCH,
                    localSyncUuid = natCandidates.first().syncUuid,
                    incomingSyncUuid = item.syncUuid,
                    resolvedViaAlias = false,
                    title = summaryTitle,
                    localSummary = localSummaryProvider(natCandidates.first().entity as T),
                    backupSummary = remoteSummary,
                    reasonDescription = "Encontramos registro(s) local(is) com dados semelhantes, mas o arquivo legado não possui vínculo de identidade comprovado. Escolha se deseja vincular ao existente ou importar separadamente.",
                    candidateOptions = options
                )
                return PlannedEntityDecision.PendingConflict(
                    conflict = conflict,
                    localSyncUuid = natCandidates.first().syncUuid,
                    localRowId = natCandidates.first().rowId,
                    incoming = item
                )
            }
        }

        // Step 4: Brand-new record -> AutoInsert!
        return PlannedEntityDecision.AutoInsert(incoming = item)
    }

    // =========================================================================
    // PHASE 2: ATOMIC TRANSACTIONAL EXECUTION WITH TOCTOU VERIFICATION
    // =========================================================================

    suspend fun executeMergePlan(
        plan: BackupMergePlan,
        resolutions: Map<String, ConflictResolutionChoice>
    ) {
        val session = plan.internalSession as? InternalMergeSession
            ?: throw IllegalArgumentException("Plano de mesclagem inválido ou incompatível.")

        // Require explicit choices for 100% of conflicts before opening write transaction
        for (conflict in plan.conflicts) {
            val choice = resolutions[conflict.conflictId]
                ?: throw IllegalArgumentException("Resolução ausente para o conflito '${conflict.title}' (${conflict.conflictId}).")
            validateChoiceForConflict(conflict, choice)
        }

        db.withTransaction {
            val tracker = SyncRevisionTracker(db)
            tracker.ensureMetadataInTransaction()
            val syncDao = db.syncMetadataDao()

            // TOCTOU verification: ensure ZERO local active rows or tombstones mutated since Phase 1!
            val currentLocalSnapshot = captureLocalStateSnapshot()
            if (currentLocalSnapshot.expectedItemStateMap != session.expectedLocalItemStates) {
                throw ConcurrentLocalModificationException(
                    "Os dados locais foram alterados enquanto o backup estava em análise. Nenhuma alteração foi gravada; reabra o backup para mesclar com segurança."
                )
            }

            // Rebuild TypedIdentityResolutionTable inside transaction so newly inserted rows & user LinkToExisting choices populate exact IDs
            val resolutionTable = TypedIdentityResolutionTable()
            currentLocalSnapshot.populateInitialResolutionTable(resolutionTable)

            val touchedGoalIds = mutableSetOf<Long>()

            // Helper for convergent revision creation inside the active transaction
            suspend fun writeConvergentRevision(
                entityType: SyncEntityType,
                primaryLocalUuid: String,
                finalContentHash: String,
                localRev: EntityRevisionEntity?,
                remoteRev: EntityRevisionEntity?,
                incomingUuid: String?,
                incomingOriginSourceId: String?,
                acknowledgeRemoteHash: String? = null,
                overrideOnlyThisRecurrence: Boolean? = null,
                overrideRecurrenceRuleState: String? = null,
                overrideRecurrenceResumeMinDateMillis: Long? = null,
                useOverrideRecurrenceFields: Boolean = false
            ) {
                val (localDeviceId, allocatedSeq) = tracker.allocateNextOpSeqInTransaction()
                val baseLocalRev = localRev?.rev ?: 0L
                val baseRemoteRev = remoteRev?.rev ?: 0L
                val newRev = maxOf(baseLocalRev, baseRemoteRev) + 1L
                val newToken = CausalLineageEngine.formatToken(newRev, localDeviceId, allocatedSeq)

                val candidateAncestors = buildList {
                    if (localRev != null) {
                        addAll(CausalLineageEngine.parseStrictAncestors(localRev.ancestorTokensJson, localRev.currentToken))
                        if (localRev.currentToken.isNotBlank()) add(localRev.currentToken)
                    }
                    if (remoteRev != null) {
                        addAll(CausalLineageEngine.parseStrictAncestors(remoteRev.ancestorTokensJson, remoteRev.currentToken))
                        if (remoteRev.currentToken.isNotBlank()) add(remoteRev.currentToken)
                    }
                }
                val (encodedAncestors, evicted) = CausalLineageEngine.encodeStrictAncestors(
                    candidateAncestors = candidateAncestors,
                    newToken = newToken
                )

                var aliases = LinkedAliasesPayload.fromJsonString(localRev?.linkedAliasesJson)
                if (remoteRev != null) {
                    aliases = aliases.mergeWith(
                        LinkedAliasesPayload.fromJsonString(remoteRev.linkedAliasesJson),
                        excludePrimaryUuid = primaryLocalUuid,
                        overrideOnlyThisRecurrence = overrideOnlyThisRecurrence,
                        overrideRecurrenceRuleState = overrideRecurrenceRuleState,
                        overrideRecurrenceResumeMinDateMillis = overrideRecurrenceResumeMinDateMillis,
                        useOverrideRecurrenceFields = useOverrideRecurrenceFields
                    )
                }
                val extraUuids = buildSet {
                    if (!incomingUuid.isNullOrBlank() && incomingUuid != primaryLocalUuid) add(incomingUuid)
                }
                val extraOrigins = buildSet {
                    if (!incomingOriginSourceId.isNullOrBlank() && incomingOriginSourceId != localRev?.originSourceId) {
                        add(incomingOriginSourceId)
                    }
                }
                val extraAck = buildMap {
                    if (acknowledgeRemoteHash != null) {
                        if (!incomingUuid.isNullOrBlank()) put("uuid:$incomingUuid", acknowledgeRemoteHash)
                        if (!incomingOriginSourceId.isNullOrBlank()) put("origin:$incomingOriginSourceId", acknowledgeRemoteHash)
                    }
                }
                aliases = aliases.mergeWith(
                    LinkedAliasesPayload(
                        syncUuids = extraUuids,
                        originSourceIds = extraOrigins,
                        acknowledgedLegacyHashes = extraAck
                    ),
                    excludePrimaryUuid = primaryLocalUuid,
                    overrideOnlyThisRecurrence = overrideOnlyThisRecurrence ?: aliases.onlyThisRecurrenceOverride,
                    overrideRecurrenceRuleState = if (useOverrideRecurrenceFields) overrideRecurrenceRuleState else aliases.recurrenceRuleState,
                    overrideRecurrenceResumeMinDateMillis = if (useOverrideRecurrenceFields) overrideRecurrenceResumeMinDateMillis else aliases.recurrenceResumeMinDateMillis,
                    useOverrideRecurrenceFields = true
                )

                syncDao.deleteTombstone(entityType.name, primaryLocalUuid)
                if (!incomingUuid.isNullOrBlank() && incomingUuid != primaryLocalUuid) {
                    syncDao.deleteTombstone(entityType.name, incomingUuid)
                }
                syncDao.upsertRevision(
                    EntityRevisionEntity(
                        entityType = entityType.name,
                        syncUuid = primaryLocalUuid,
                        rev = newRev,
                        writerDeviceId = localDeviceId,
                        writerOpSeq = allocatedSeq,
                        currentToken = newToken,
                        ancestorTokensJson = encodedAncestors,
                        historyTruncated = (localRev?.historyTruncated == true) ||
                            (remoteRev?.historyTruncated == true) ||
                            evicted,
                        contentHash = finalContentHash,
                        updatedAtMillis = System.currentTimeMillis(),
                        localModOpSeq = allocatedSeq,
                        originSourceId = localRev?.originSourceId ?: incomingOriginSourceId,
                        linkedAliasesJson = aliases.toJsonString()
                    )
                )
            }

            /**
             * Links an unlinked legacy record to `targetLocalUuid` WITHOUT injecting the legacy origin token
             * into `ancestorTokensJson` (shared identity != shared causal history!).
             */
            suspend fun recordLinkToExistingMetadata(
                entityType: SyncEntityType,
                targetLocalUuid: String,
                finalContentHash: String,
                localRev: EntityRevisionEntity,
                incomingUuid: String,
                incomingOriginSourceId: String?,
                remoteLegacyHash: String,
                appliedBackupFields: Boolean
            ) {
                val (localDeviceId, allocatedSeq) = tracker.allocateNextOpSeqInTransaction()
                val ackMap = buildMap {
                    put("uuid:$incomingUuid", remoteLegacyHash)
                    if (!incomingOriginSourceId.isNullOrBlank()) {
                        put("origin:$incomingOriginSourceId", remoteLegacyHash)
                    }
                }
                val updatedAliases = LinkedAliasesPayload.fromJsonString(localRev.linkedAliasesJson)
                    .mergeWith(
                        LinkedAliasesPayload(
                            syncUuids = if (incomingUuid != targetLocalUuid) setOf(incomingUuid) else emptySet(),
                            originSourceIds = incomingOriginSourceId?.let { setOf(it) } ?: emptySet(),
                            acknowledgedLegacyHashes = ackMap
                        ),
                        excludePrimaryUuid = targetLocalUuid
                    )

                if (appliedBackupFields && finalContentHash != localRev.contentHash) {
                    val nextRev = localRev.rev + 1L
                    val nextToken = CausalLineageEngine.formatToken(nextRev, localDeviceId, allocatedSeq)
                    val prevStrict = CausalLineageEngine.parseStrictAncestors(localRev.ancestorTokensJson, localRev.currentToken)
                    val (encodedAncestors, evicted) = CausalLineageEngine.encodeStrictAncestors(
                        candidateAncestors = prevStrict + localRev.currentToken,
                        newToken = nextToken
                    )
                    syncDao.upsertRevision(
                        localRev.copy(
                            rev = nextRev,
                            writerDeviceId = localDeviceId,
                            writerOpSeq = allocatedSeq,
                            currentToken = nextToken,
                            ancestorTokensJson = encodedAncestors,
                            historyTruncated = localRev.historyTruncated || evicted,
                            contentHash = finalContentHash,
                            updatedAtMillis = System.currentTimeMillis(),
                            localModOpSeq = allocatedSeq,
                            linkedAliasesJson = updatedAliases.toJsonString()
                        )
                    )
                } else {
                    // Preserve local token & strict ancestors untouched — only attach linkedAliasesJson!
                    syncDao.upsertRevision(
                        localRev.copy(
                            localModOpSeq = allocatedSeq,
                            linkedAliasesJson = updatedAliases.toJsonString()
                        )
                    )
                }
            }

            suspend fun persistImportedRevisionForInsert(
                item: ResolvedIncomingItem<*>,
                finalSyncUuid: String,
                finalContentHash: String
            ) {
                val (_, allocatedSeq) = tracker.allocateNextOpSeqInTransaction()
                val srcRev = item.revision
                syncDao.deleteTombstone(item.entityType.name, finalSyncUuid)
                if (srcRev != null) {
                    val strictAncestors = CausalLineageEngine.parseStrictAncestors(
                        srcRev.ancestorTokensJson,
                        srcRev.currentToken
                    )
                    val (encodedAncestors, evicted) = CausalLineageEngine.encodeStrictAncestors(
                        candidateAncestors = strictAncestors,
                        newToken = srcRev.currentToken
                    )
                    val cleanedAliases = LinkedAliasesPayload.fromJsonString(srcRev.linkedAliasesJson)
                        .mergeWith(LinkedAliasesPayload(), excludePrimaryUuid = finalSyncUuid)
                    syncDao.upsertRevision(
                        srcRev.copy(
                            entityType = item.entityType.name,
                            syncUuid = finalSyncUuid,
                            ancestorTokensJson = encodedAncestors,
                            historyTruncated = srcRev.historyTruncated || evicted,
                            contentHash = finalContentHash,
                            localModOpSeq = allocatedSeq,
                            originSourceId = item.originSourceId ?: srcRev.originSourceId,
                            linkedAliasesJson = cleanedAliases.toJsonString()
                        )
                    )
                } else {
                    val meta = tracker.ensureMetadataInTransaction()
                    val token = CausalLineageEngine.formatToken(1L, meta.deviceId, allocatedSeq)
                    syncDao.upsertRevision(
                        EntityRevisionEntity(
                            entityType = item.entityType.name,
                            syncUuid = finalSyncUuid,
                            rev = 1L,
                            writerDeviceId = meta.deviceId,
                            writerOpSeq = allocatedSeq,
                            currentToken = token,
                            ancestorTokensJson = "[]",
                            historyTruncated = false,
                            contentHash = finalContentHash,
                            updatedAtMillis = System.currentTimeMillis(),
                            localModOpSeq = allocatedSeq,
                            originSourceId = item.originSourceId,
                            linkedAliasesJson = "{}"
                        )
                    )
                }
            }

            suspend fun adoptRemoteRevisionInPlace(
                entityType: SyncEntityType,
                primaryLocalUuid: String,
                finalContentHash: String,
                localRev: EntityRevisionEntity?,
                incoming: ResolvedIncomingItem<*>
            ) {
                val remoteRev = incoming.revision
                val remotePayload = remoteRev?.let { LinkedAliasesPayload.fromJsonString(it.linkedAliasesJson) }
                val localPayload = LinkedAliasesPayload.fromJsonString(localRev?.linkedAliasesJson)
                if (remoteRev == null || primaryLocalUuid != incoming.syncUuid) {
                    // Resolved via alias or legacy: write convergent revision preserving primaryLocalUuid!
                    writeConvergentRevision(
                        entityType = entityType,
                        primaryLocalUuid = primaryLocalUuid,
                        finalContentHash = finalContentHash,
                        localRev = localRev,
                        remoteRev = remoteRev,
                        incomingUuid = incoming.syncUuid,
                        incomingOriginSourceId = incoming.originSourceId,
                        acknowledgeRemoteHash = if (!incoming.hasProvenCausalRevision) finalContentHash else null,
                        overrideOnlyThisRecurrence = remotePayload?.onlyThisRecurrenceOverride
                            ?: localPayload.onlyThisRecurrenceOverride,
                        overrideRecurrenceRuleState = if (remotePayload != null) remotePayload.recurrenceRuleState else localPayload.recurrenceRuleState,
                        overrideRecurrenceResumeMinDateMillis = if (remotePayload != null) remotePayload.recurrenceResumeMinDateMillis else localPayload.recurrenceResumeMinDateMillis,
                        useOverrideRecurrenceFields = true
                    )
                    return
                }
                val (_, allocatedSeq) = tracker.allocateNextOpSeqInTransaction()
                val strictAncestors = CausalLineageEngine.parseStrictAncestors(
                    remoteRev.ancestorTokensJson,
                    remoteRev.currentToken
                )
                val (encodedAncestors, evicted) = CausalLineageEngine.encodeStrictAncestors(
                    candidateAncestors = strictAncestors,
                    newToken = remoteRev.currentToken
                )
                val remoteAliasesPayload = LinkedAliasesPayload.fromJsonString(remoteRev.linkedAliasesJson)
                val mergedAliases = LinkedAliasesPayload.fromJsonString(localRev?.linkedAliasesJson)
                    .mergeWith(
                        remoteAliasesPayload,
                        excludePrimaryUuid = primaryLocalUuid,
                        overrideOnlyThisRecurrence = remoteAliasesPayload.onlyThisRecurrenceOverride,
                        overrideRecurrenceRuleState = remoteAliasesPayload.recurrenceRuleState,
                        overrideRecurrenceResumeMinDateMillis = remoteAliasesPayload.recurrenceResumeMinDateMillis,
                        useOverrideRecurrenceFields = true
                    )
                syncDao.deleteTombstone(entityType.name, primaryLocalUuid)
                syncDao.upsertRevision(
                    remoteRev.copy(
                        entityType = entityType.name,
                        syncUuid = primaryLocalUuid,
                        ancestorTokensJson = encodedAncestors,
                        historyTruncated = (localRev?.historyTruncated == true) || remoteRev.historyTruncated || evicted,
                        contentHash = finalContentHash,
                        localModOpSeq = allocatedSeq,
                        originSourceId = localRev?.originSourceId ?: remoteRev.originSourceId ?: incoming.originSourceId,
                        linkedAliasesJson = mergedAliases.toJsonString()
                    )
                )
            }

            suspend fun handleNoOpMetadataIfNeeded(decision: PlannedEntityDecision.NoOp<*>, remoteHash: String) {
                if (!decision.advanceMetadataToRemote && !decision.mergeAliasIntoLocal) return
                val localRev = syncDao.getRevision(decision.entityType.name, decision.localSyncUuid) ?: return
                val (_, allocatedSeq) = tracker.allocateNextOpSeqInTransaction()
                var mergedAliases = LinkedAliasesPayload.fromJsonString(localRev.linkedAliasesJson)
                if (decision.mergeAliasIntoLocal && decision.incoming.syncUuid != decision.localSyncUuid) {
                    mergedAliases = mergedAliases.mergeWith(
                        LinkedAliasesPayload(
                            syncUuids = setOf(decision.incoming.syncUuid),
                            originSourceIds = decision.incoming.originSourceId?.let { setOf(it) } ?: emptySet(),
                            acknowledgedLegacyHashes = if (!decision.incoming.hasProvenCausalRevision) {
                                buildMap {
                                    put("uuid:${decision.incoming.syncUuid}", remoteHash)
                                    decision.incoming.originSourceId?.let { put("origin:$it", remoteHash) }
                                }
                            } else emptyMap()
                        ),
                        excludePrimaryUuid = decision.localSyncUuid
                    )
                }
                val remoteRev = decision.incoming.revision
                if (decision.advanceMetadataToRemote && remoteRev != null && decision.localSyncUuid == decision.incoming.syncUuid) {
                    val strictAnc = CausalLineageEngine.parseStrictAncestors(remoteRev.ancestorTokensJson, remoteRev.currentToken)
                    val (encoded, evicted) = CausalLineageEngine.encodeStrictAncestors(strictAnc, remoteRev.currentToken)
                    val remotePayload = LinkedAliasesPayload.fromJsonString(remoteRev.linkedAliasesJson)
                    syncDao.upsertRevision(
                        remoteRev.copy(
                            ancestorTokensJson = encoded,
                            historyTruncated = localRev.historyTruncated || remoteRev.historyTruncated || evicted,
                            contentHash = localRev.contentHash,
                            localModOpSeq = allocatedSeq,
                            originSourceId = localRev.originSourceId ?: remoteRev.originSourceId,
                            linkedAliasesJson = mergedAliases.copy(
                                onlyThisRecurrenceOverride = remotePayload.onlyThisRecurrenceOverride,
                                recurrenceRuleState = remotePayload.recurrenceRuleState,
                                recurrenceResumeMinDateMillis = remotePayload.recurrenceResumeMinDateMillis
                            ).toJsonString()
                        )
                    )
                } else {
                    syncDao.upsertRevision(
                        localRev.copy(
                            localModOpSeq = allocatedSeq,
                            linkedAliasesJson = mergedAliases.toJsonString()
                        )
                    )
                }
            }

            // Unified executor for an entity decision list in strict topological order
            suspend fun <T> processEntityDecisions(
                decisions: List<PlannedEntityDecision<T>>,
                computeHashForIncoming: (ResolvedIncomingItem<T>) -> String,
                computeHashForLocal: suspend (String) -> String?,
                insertNewRow: suspend (ResolvedIncomingItem<T>, String) -> Long?,
                updateExistingRow: suspend (Long, String, ResolvedIncomingItem<T>) -> Boolean
            ) {
                for (decision in decisions) {
                    when (decision) {
                        is PlannedEntityDecision.NoOp -> {
                            val rHash = computeHashForIncoming(decision.incoming)
                            if (decision.localSyncUuid != decision.incoming.syncUuid) {
                                val locId = resolutionTable.resolveLocalRowId(decision.entityType, decision.localSyncUuid)
                                resolutionTable.registerAliasResolution(
                                    decision.entityType,
                                    decision.incoming.syncUuid,
                                    decision.localSyncUuid,
                                    locId
                                )
                            }
                            handleNoOpMetadataIfNeeded(decision, rHash)
                        }

                        is PlannedEntityDecision.AutoInsert -> {
                            val item = decision.incoming
                            val newId = insertNewRow(item, item.syncUuid)
                            if (newId != null && newId > 0L) {
                                resolutionTable.registerCanonicalLocalId(item.entityType, item.syncUuid, newId)
                                val finalHash = computeHashForLocal(item.syncUuid) ?: computeHashForIncoming(item)
                                persistImportedRevisionForInsert(item, item.syncUuid, finalHash)
                            }
                        }

                        is PlannedEntityDecision.AutoUpdate -> {
                            val item = decision.incoming
                            if (decision.resolvedViaAlias) {
                                resolutionTable.registerAliasResolution(
                                    item.entityType,
                                    item.syncUuid,
                                    decision.localSyncUuid,
                                    decision.localRowId
                                )
                            }
                            val localRev = syncDao.getRevision(item.entityType.name, decision.localSyncUuid)
                            val updatedOk = updateExistingRow(decision.localRowId, decision.localSyncUuid, item)
                            if (updatedOk) {
                                val finalHash = computeHashForLocal(decision.localSyncUuid) ?: computeHashForIncoming(item)
                                adoptRemoteRevisionInPlace(
                                    entityType = item.entityType,
                                    primaryLocalUuid = decision.localSyncUuid,
                                    finalContentHash = finalHash,
                                    localRev = localRev,
                                    incoming = item
                                )
                            }
                        }

                        is PlannedEntityDecision.PendingConflict -> {
                            val item = decision.incoming ?: continue
                            val choice = resolutions.getValue(decision.conflict.conflictId)
                            val remoteHash = computeHashForIncoming(item)

                            when (choice) {
                                is ConflictResolutionChoice.KeepLocal -> {
                                    if (decision.localTombstone != null) {
                                        // Keep deleted locally, acknowledging remote hash / token so it won't nag again
                                        val tomb = syncDao.getTombstone(item.entityType.name, decision.localTombstone.syncUuid)
                                            ?: decision.localTombstone
                                        val (devId, seq) = tracker.allocateNextOpSeqInTransaction()
                                        val newDelRev = maxOf(tomb.deletedRev, item.revision?.rev ?: 0L) + 1L
                                        val newDelToken = CausalLineageEngine.formatToken(newDelRev, devId, seq)
                                        val candAnc = buildList {
                                            addAll(CausalLineageEngine.parseStrictAncestors(tomb.ancestorTokensJson, tomb.deleteToken))
                                            if (tomb.deleteToken.isNotBlank()) add(tomb.deleteToken)
                                            item.revision?.let { r ->
                                                addAll(CausalLineageEngine.parseStrictAncestors(r.ancestorTokensJson, r.currentToken))
                                                if (r.currentToken.isNotBlank()) add(r.currentToken)
                                            }
                                        }
                                        val (encAnc, evicted) = CausalLineageEngine.encodeStrictAncestors(candAnc, newDelToken)
                                        val mergedAliases = LinkedAliasesPayload.fromJsonString(tomb.linkedAliasesJson)
                                            .mergeWith(
                                                LinkedAliasesPayload(
                                                    syncUuids = if (item.syncUuid != tomb.syncUuid) setOf(item.syncUuid) else emptySet(),
                                                    originSourceIds = item.originSourceId?.let { setOf(it) } ?: emptySet(),
                                                    acknowledgedLegacyHashes = buildMap {
                                                        put("uuid:${item.syncUuid}", remoteHash)
                                                        item.originSourceId?.let { put("origin:$it", remoteHash) }
                                                    }
                                                ),
                                                excludePrimaryUuid = tomb.syncUuid
                                            )
                                        syncDao.upsertTombstone(
                                            tomb.copy(
                                                deletedRev = newDelRev,
                                                deletedByDeviceId = devId,
                                                deletedWriterOpSeq = seq,
                                                deleteToken = newDelToken,
                                                ancestorTokensJson = encAnc,
                                                historyTruncated = tomb.historyTruncated || evicted,
                                                linkedAliasesJson = mergedAliases.toJsonString(),
                                                deleteOpSeq = seq
                                            )
                                        )
                                    } else if (decision.localSyncUuid != null) {
                                        if (decision.localSyncUuid != item.syncUuid) {
                                            resolutionTable.registerAliasResolution(
                                                item.entityType,
                                                item.syncUuid,
                                                decision.localSyncUuid,
                                                decision.localRowId
                                            )
                                        }
                                        val localRev = syncDao.getRevision(item.entityType.name, decision.localSyncUuid)
                                        val localHash = computeHashForLocal(decision.localSyncUuid) ?: localRev?.contentHash ?: remoteHash
                                        if (item.hasProvenCausalRevision) {
                                            val localPayload = LinkedAliasesPayload.fromJsonString(localRev?.linkedAliasesJson)
                                            writeConvergentRevision(
                                                entityType = item.entityType,
                                                primaryLocalUuid = decision.localSyncUuid,
                                                finalContentHash = localHash,
                                                localRev = localRev,
                                                remoteRev = item.revision,
                                                incomingUuid = item.syncUuid,
                                                incomingOriginSourceId = item.originSourceId,
                                                overrideOnlyThisRecurrence = localPayload.onlyThisRecurrenceOverride,
                                                overrideRecurrenceRuleState = localPayload.recurrenceRuleState,
                                                overrideRecurrenceResumeMinDateMillis = localPayload.recurrenceResumeMinDateMillis,
                                                useOverrideRecurrenceFields = true
                                            )
                                        } else if (localRev != null) {
                                            recordLinkToExistingMetadata(
                                                entityType = item.entityType,
                                                targetLocalUuid = decision.localSyncUuid,
                                                finalContentHash = localHash,
                                                localRev = localRev,
                                                incomingUuid = item.syncUuid,
                                                incomingOriginSourceId = item.originSourceId,
                                                remoteLegacyHash = remoteHash,
                                                appliedBackupFields = false
                                            )
                                        }
                                    }
                                }

                                is ConflictResolutionChoice.ApplyBackup -> {
                                    if (decision.localTombstone != null) {
                                        // User explicitly chose to resurrect a locally deleted item from backup!
                                        val primaryUuid = decision.localTombstone.syncUuid
                                        syncDao.deleteTombstone(item.entityType.name, primaryUuid)
                                        syncDao.deleteTombstone(item.entityType.name, item.syncUuid)
                                        val newId = insertNewRow(item, primaryUuid)
                                        if (newId != null && newId > 0L) {
                                            resolutionTable.registerAliasResolution(item.entityType, item.syncUuid, primaryUuid, newId)
                                            val finalHash = computeHashForLocal(primaryUuid) ?: remoteHash
                                            val fakePriorRev = EntityRevisionEntity(
                                                entityType = item.entityType.name,
                                                syncUuid = primaryUuid,
                                                rev = decision.localTombstone.deletedRev,
                                                writerDeviceId = decision.localTombstone.deletedByDeviceId,
                                                writerOpSeq = decision.localTombstone.deletedWriterOpSeq,
                                                currentToken = decision.localTombstone.deleteToken,
                                                ancestorTokensJson = decision.localTombstone.ancestorTokensJson,
                                                historyTruncated = decision.localTombstone.historyTruncated,
                                                contentHash = finalHash,
                                                updatedAtMillis = decision.localTombstone.deletedAtMillis,
                                                localModOpSeq = decision.localTombstone.deleteOpSeq,
                                                originSourceId = decision.localTombstone.originSourceId,
                                                linkedAliasesJson = decision.localTombstone.linkedAliasesJson
                                            )
                                            val remotePayload = LinkedAliasesPayload.fromJsonString(item.revision?.linkedAliasesJson)
                                            writeConvergentRevision(
                                                entityType = item.entityType,
                                                primaryLocalUuid = primaryUuid,
                                                finalContentHash = finalHash,
                                                localRev = fakePriorRev,
                                                remoteRev = item.revision,
                                                incomingUuid = item.syncUuid,
                                                incomingOriginSourceId = item.originSourceId,
                                                acknowledgeRemoteHash = if (!item.hasProvenCausalRevision) remoteHash else null,
                                                overrideOnlyThisRecurrence = remotePayload.onlyThisRecurrenceOverride,
                                                overrideRecurrenceRuleState = remotePayload.recurrenceRuleState,
                                                overrideRecurrenceResumeMinDateMillis = remotePayload.recurrenceResumeMinDateMillis,
                                                useOverrideRecurrenceFields = true
                                            )
                                        }
                                    } else if (decision.localSyncUuid != null && decision.localRowId != null) {
                                        val primaryUuid = decision.localSyncUuid
                                        resolutionTable.registerAliasResolution(
                                            item.entityType,
                                            item.syncUuid,
                                            primaryUuid,
                                            decision.localRowId
                                        )
                                        val localRev = syncDao.getRevision(item.entityType.name, primaryUuid)
                                        val ok = updateExistingRow(decision.localRowId, primaryUuid, item)
                                        if (ok) {
                                            val finalHash = computeHashForLocal(primaryUuid) ?: remoteHash
                                            if (item.hasProvenCausalRevision) {
                                                val remotePayload = LinkedAliasesPayload.fromJsonString(item.revision?.linkedAliasesJson)
                                                writeConvergentRevision(
                                                    entityType = item.entityType,
                                                    primaryLocalUuid = primaryUuid,
                                                    finalContentHash = finalHash,
                                                    localRev = localRev,
                                                    remoteRev = item.revision,
                                                    incomingUuid = item.syncUuid,
                                                    incomingOriginSourceId = item.originSourceId,
                                                    overrideOnlyThisRecurrence = remotePayload.onlyThisRecurrenceOverride,
                                                    overrideRecurrenceRuleState = remotePayload.recurrenceRuleState,
                                                    overrideRecurrenceResumeMinDateMillis = remotePayload.recurrenceResumeMinDateMillis,
                                                    useOverrideRecurrenceFields = true
                                                )
                                            } else if (localRev != null) {
                                                recordLinkToExistingMetadata(
                                                    entityType = item.entityType,
                                                    targetLocalUuid = primaryUuid,
                                                    finalContentHash = finalHash,
                                                    localRev = localRev,
                                                    incomingUuid = item.syncUuid,
                                                    incomingOriginSourceId = item.originSourceId,
                                                    remoteLegacyHash = remoteHash,
                                                    appliedBackupFields = true
                                                )
                                            }
                                        }
                                    }
                                }

                                is ConflictResolutionChoice.LinkToExisting -> {
                                    val targetUuid = choice.targetLocalSyncUuid
                                    val targetRowId = resolutionTable.resolveLocalRowId(item.entityType, targetUuid)
                                        ?: throw IllegalStateException("Registro local de destino não encontrado para vínculo ($targetUuid).")
                                    resolutionTable.registerAliasResolution(
                                        entityType = item.entityType,
                                        incomingSyncUuid = item.syncUuid,
                                        canonicalLocalSyncUuid = targetUuid,
                                        localRowId = targetRowId
                                    )
                                    val localRev = syncDao.getRevision(item.entityType.name, targetUuid)
                                        ?: throw IllegalStateException("Revisão local não encontrada para vínculo ($targetUuid).")
                                    if (choice.applyBackupFields) {
                                        updateExistingRow(targetRowId, targetUuid, item)
                                    }
                                    val finalHash = computeHashForLocal(targetUuid) ?: localRev.contentHash
                                    recordLinkToExistingMetadata(
                                        entityType = item.entityType,
                                        targetLocalUuid = targetUuid,
                                        finalContentHash = finalHash,
                                        localRev = localRev,
                                        incomingUuid = item.syncUuid,
                                        incomingOriginSourceId = item.originSourceId,
                                        remoteLegacyHash = remoteHash,
                                        appliedBackupFields = choice.applyBackupFields
                                    )
                                }

                                is ConflictResolutionChoice.ImportAsSeparate -> {
                                    // If incoming syncUuid somehow collides with an active row, mint a fresh UUID;
                                    // otherwise keep its deterministic legacy syncUuid so future re-imports are idempotent!
                                    val existingIdForUuid = resolutionTable.resolveLocalRowId(item.entityType, item.syncUuid)
                                    val separateUuid = if (existingIdForUuid != null) UUID.randomUUID().toString() else item.syncUuid
                                    val newId = insertNewRow(item, separateUuid)
                                    if (newId != null && newId > 0L) {
                                        resolutionTable.registerAliasResolution(item.entityType, item.syncUuid, separateUuid, newId)
                                        val finalHash = computeHashForLocal(separateUuid) ?: remoteHash
                                        persistImportedRevisionForInsert(item, separateUuid, finalHash)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // --- EXECUTE ENTITIES IN STRICT TOPOLOGICAL ORDER ---

            // 1. Payment Methods
            processEntityDecisions(
                decisions = session.paymentMethodDecisions,
                computeHashForIncoming = { CanonicalEntityHasher.hashPaymentMethod(it.entity) },
                computeHashForLocal = { uuid ->
                    db.paymentMethodDao().getBySyncUuid(uuid)?.let { CanonicalEntityHasher.hashPaymentMethod(it) }
                },
                insertNewRow = { item, finalUuid ->
                    db.paymentMethodDao().insertPaymentMethod(item.entity.copy(id = 0L, syncUuid = finalUuid))
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    db.paymentMethodDao().updatePaymentMethod(item.entity.copy(id = rowId, syncUuid = primaryUuid))
                    true
                }
            )

            // 2. Credit Cards
            processEntityDecisions(
                decisions = session.cardDecisions,
                computeHashForIncoming = { CanonicalEntityHasher.hashCreditCard(it.entity) },
                computeHashForLocal = { uuid ->
                    db.creditCardDao().getCreditCardBySyncUuid(uuid)?.let { CanonicalEntityHasher.hashCreditCard(it) }
                },
                insertNewRow = { item, finalUuid ->
                    db.creditCardDao().insertCreditCard(item.entity.copy(id = 0L, syncUuid = finalUuid))
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    db.creditCardDao().updateCreditCard(item.entity.copy(id = rowId, syncUuid = primaryUuid))
                    true
                }
            )

            // 3. Categories
            processEntityDecisions(
                decisions = session.categoryDecisions,
                computeHashForIncoming = { item ->
                    val pUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.CATEGORY, item.parentRefs["parentCategory"])
                    CanonicalEntityHasher.hashCategory(item.entity, pUuid)
                },
                computeHashForLocal = { uuid ->
                    val cat = db.categoryDao().getCategoryBySyncUuid(uuid) ?: return@processEntityDecisions null
                    val pUuid = cat.parentId?.let { db.categoryDao().getCategoryById(it)?.syncUuid }
                    CanonicalEntityHasher.hashCategory(cat, pUuid)
                },
                insertNewRow = { item, finalUuid ->
                    val parentRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["parentCategory"])
                    db.categoryDao().insertCategory(item.entity.copy(id = 0L, parentId = parentRowId, syncUuid = finalUuid))
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    val parentRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["parentCategory"])
                        ?.takeIf { it != rowId }
                    db.categoryDao().updateCategory(item.entity.copy(id = rowId, parentId = parentRowId, syncUuid = primaryUuid))
                    true
                }
            )

            // 4. Financial Goals
            processEntityDecisions(
                decisions = session.goalDecisions,
                computeHashForIncoming = { CanonicalEntityHasher.hashFinancialGoal(it.entity) },
                computeHashForLocal = { uuid ->
                    db.financialGoalDao().getGoalBySyncUuid(uuid)?.let { CanonicalEntityHasher.hashFinancialGoal(it) }
                },
                insertNewRow = { item, finalUuid ->
                    val newId = db.financialGoalDao().insertGoal(item.entity.copy(id = 0L, syncUuid = finalUuid))
                    touchedGoalIds.add(newId)
                    newId
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    db.financialGoalDao().updateGoal(item.entity.copy(id = rowId, syncUuid = primaryUuid))
                    touchedGoalIds.add(rowId)
                    true
                }
            )

            // 5. Budgets
            processEntityDecisions(
                decisions = session.budgetDecisions,
                computeHashForIncoming = { item ->
                    val catUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    CanonicalEntityHasher.hashBudget(item.entity, catUuid)
                },
                computeHashForLocal = { uuid ->
                    val b = db.budgetDao().getBudgetBySyncUuid(uuid) ?: return@processEntityDecisions null
                    val catUuid = b.categoryId?.let { db.categoryDao().getCategoryById(it)?.syncUuid }
                    CanonicalEntityHasher.hashBudget(b, catUuid)
                },
                insertNewRow = { item, finalUuid ->
                    val catRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    db.budgetDao().insertBudget(item.entity.copy(id = 0L, categoryId = catRowId, syncUuid = finalUuid))
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    val catRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    db.budgetDao().updateBudget(item.entity.copy(id = rowId, categoryId = catRowId, syncUuid = primaryUuid))
                    true
                }
            )

            // Fallback expense category in case a legacy backup referenced a missing category
            val fallbackExpenseCatId = db.categoryDao().getAllCategories().first()
                .firstOrNull { it.type == "expense" }?.id
                ?: db.categoryDao().insertCategory(
                    Category(
                        name = "Outros",
                        icon = "📦",
                        color = "#FF78909C",
                        type = "expense",
                        syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Outros")
                    )
                ).also { newCatId ->
                    val outCat = db.categoryDao().getCategoryById(newCatId)!!
                    resolutionTable.registerCanonicalLocalId(SyncEntityType.CATEGORY, outCat.syncUuid, newCatId)
                    tracker.recordCreationInTransaction(
                        SyncEntityType.CATEGORY,
                        outCat.syncUuid,
                        CanonicalEntityHasher.hashCategory(outCat, null),
                        fixedInitialWriterAndToken = "seed" to (0L to "1:seed:0")
                    )
                }

            // 6. Expenses (strictly resolving category via CATEGORY, card via CREDIT_CARD, master/recurring via EXPENSE)
            val selfMasterExpenseIdsToPatch = mutableListOf<Long>()
            processEntityDecisions(
                decisions = session.expenseDecisions,
                computeHashForIncoming = { item ->
                    val catUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    val cardUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.CREDIT_CARD, item.parentRefs["card"])
                    val rawMaster = item.parentRefs["masterExpense"]
                    val masterUuid = if (rawMaster == "SELF") null else resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.EXPENSE, rawMaster)
                    val origRecUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.EXPENSE, item.parentRefs["originalRecurringExpense"])
                    CanonicalEntityHasher.hashExpense(
                        expense = item.entity,
                        categoryRef = catUuid,
                        cardRef = cardUuid ?: item.entity.creditCardName?.lowercase(),
                        masterExpenseRef = masterUuid,
                        originalRecurringExpenseRef = origRecUuid
                    )
                },
                computeHashForLocal = { uuid ->
                    val exp = db.expenseDao().getExpenseBySyncUuid(uuid) ?: return@processEntityDecisions null
                    val catUuid = db.categoryDao().getCategoryById(exp.categoryId)?.syncUuid
                    val cardUuid = exp.creditCardId?.let { db.creditCardDao().getCreditCardById(it)?.syncUuid }
                        ?: exp.creditCardName?.lowercase()
                    val masterUuid = exp.masterExpenseId?.takeIf { it != exp.id }?.let { db.expenseDao().getExpenseById(it)?.syncUuid }
                    val origRecUuid = exp.originalRecurringExpenseId?.takeIf { it != exp.id }?.let { db.expenseDao().getExpenseById(it)?.syncUuid }
                    CanonicalEntityHasher.hashExpense(exp, catUuid, cardUuid, masterUuid, origRecUuid)
                },
                insertNewRow = { item, finalUuid ->
                    val catRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                        ?: fallbackExpenseCatId
                    val cardRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CREDIT_CARD, item.parentRefs["card"])
                    val rawMaster = item.parentRefs["masterExpense"]
                    val masterRowId = if (rawMaster == "SELF") {
                        null
                    } else {
                        resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, rawMaster)
                    }
                    val origRecRowId = resolutionTable.resolveLocalRowId(
                        SyncEntityType.EXPENSE,
                        item.parentRefs["originalRecurringExpense"]
                    )
                    val cents = item.entity.effectiveCents
                    val newId = db.expenseDao().insertExpense(
                        item.entity.copy(
                            id = 0L,
                            amount = MoneyFormatter.centsToDouble(cents),
                            amountCents = cents,
                            categoryId = catRowId,
                            creditCardId = cardRowId,
                            masterExpenseId = masterRowId,
                            originalRecurringExpenseId = origRecRowId,
                            syncUuid = finalUuid
                        )
                    )
                    if (rawMaster == "SELF" && newId > 0L) {
                        val ins = db.expenseDao().getExpenseById(newId)
                        if (ins != null) {
                            db.expenseDao().updateExpense(ins.copy(masterExpenseId = newId))
                            selfMasterExpenseIdsToPatch.add(newId)
                        }
                    }
                    newId
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    val existingLocal = db.expenseDao().getExpenseById(rowId) ?: return@processEntityDecisions false
                    val catRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                        ?: existingLocal.categoryId
                    val cardRowId = if (item.parentRefs["card"] != null) {
                        resolutionTable.resolveLocalRowId(SyncEntityType.CREDIT_CARD, item.parentRefs["card"])
                    } else null
                    val rawMaster = item.parentRefs["masterExpense"]
                    val masterRowId = when (rawMaster) {
                        "SELF" -> rowId
                        null -> null
                        else -> resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, rawMaster)
                    }
                    val origRecRowId = resolutionTable.resolveLocalRowId(
                        SyncEntityType.EXPENSE,
                        item.parentRefs["originalRecurringExpense"]
                    )
                    val cents = item.entity.effectiveCents
                    db.expenseDao().updateExpense(
                        item.entity.copy(
                            id = rowId,
                            amount = MoneyFormatter.centsToDouble(cents),
                            amountCents = cents,
                            categoryId = catRowId,
                            creditCardId = cardRowId,
                            masterExpenseId = masterRowId,
                            originalRecurringExpenseId = origRecRowId,
                            syncUuid = primaryUuid
                        )
                    )
                    true
                }
            )

            // 7. Incomes (strictly resolving category via CATEGORY and originalRecurringIncome via INCOME)
            processEntityDecisions(
                decisions = session.incomeDecisions,
                computeHashForIncoming = { item ->
                    val catUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    val origRecUuid = resolutionTable.resolveCanonicalUuidOrNull(SyncEntityType.INCOME, item.parentRefs["originalRecurringIncome"])
                    CanonicalEntityHasher.hashIncome(item.entity, catUuid, origRecUuid)
                },
                computeHashForLocal = { uuid ->
                    val inc = db.incomeDao().getIncomeBySyncUuid(uuid) ?: return@processEntityDecisions null
                    val catUuid = inc.categoryId?.let { db.categoryDao().getCategoryById(it)?.syncUuid }
                    val origRecUuid = inc.originalRecurringIncomeId?.takeIf { it != inc.id }?.let { db.incomeDao().getIncomeById(it)?.syncUuid }
                    CanonicalEntityHasher.hashIncome(inc, catUuid, origRecUuid)
                },
                insertNewRow = { item, finalUuid ->
                    val catRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    val origRecRowId = resolutionTable.resolveLocalRowId(SyncEntityType.INCOME, item.parentRefs["originalRecurringIncome"])
                    val cents = item.entity.effectiveCents
                    db.incomeDao().insertIncome(
                        item.entity.copy(
                            id = 0L,
                            amount = MoneyFormatter.centsToDouble(cents),
                            amountCents = cents,
                            categoryId = catRowId,
                            originalRecurringIncomeId = origRecRowId,
                            syncUuid = finalUuid
                        )
                    )
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    val catRowId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    val origRecRowId = resolutionTable.resolveLocalRowId(SyncEntityType.INCOME, item.parentRefs["originalRecurringIncome"])
                    val cents = item.entity.effectiveCents
                    db.incomeDao().updateIncome(
                        item.entity.copy(
                            id = rowId,
                            amount = MoneyFormatter.centsToDouble(cents),
                            amountCents = cents,
                            categoryId = catRowId,
                            originalRecurringIncomeId = origRecRowId,
                            syncUuid = primaryUuid
                        )
                    )
                    true
                }
            )

            // 8. Split Participants (strictly resolving expenseId via SyncEntityType.EXPENSE)
            processEntityDecisions(
                decisions = session.splitDecisions,
                computeHashForIncoming = { item ->
                    val expUuid = resolutionTable.resolveCanonicalUuid(SyncEntityType.EXPENSE, item.parentRefs["expense"].orEmpty())
                    CanonicalEntityHasher.hashSplitParticipant(item.entity, expUuid)
                },
                computeHashForLocal = { uuid ->
                    val sp = db.expenseSplitDao().getParticipantBySyncUuid(uuid) ?: return@processEntityDecisions null
                    val expUuid = db.expenseDao().getExpenseById(sp.expenseId)?.syncUuid ?: return@processEntityDecisions null
                    CanonicalEntityHasher.hashSplitParticipant(sp, expUuid)
                },
                insertNewRow = { item, finalUuid ->
                    val expRowId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, item.parentRefs["expense"])
                        ?: return@processEntityDecisions null
                    db.expenseSplitDao().insertParticipant(
                        item.entity.copy(id = 0L, expenseId = expRowId, syncUuid = finalUuid)
                    )
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    val expRowId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, item.parentRefs["expense"])
                        ?: return@processEntityDecisions false
                    db.expenseSplitDao().updateParticipant(
                        item.entity.copy(id = rowId, expenseId = expRowId, syncUuid = primaryUuid)
                    )
                    true
                }
            )

            // 9. Expense Reminders (strictly resolving expenseId via SyncEntityType.EXPENSE)
            processEntityDecisions(
                decisions = session.reminderDecisions,
                computeHashForIncoming = { item ->
                    val expUuid = resolutionTable.resolveCanonicalUuid(SyncEntityType.EXPENSE, item.parentRefs["expense"].orEmpty())
                    CanonicalEntityHasher.hashReminder(item.entity, expUuid)
                },
                computeHashForLocal = { expUuid ->
                    val expRowId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, expUuid)
                        ?: db.expenseDao().getExpenseBySyncUuid(expUuid)?.id
                        ?: return@processEntityDecisions null
                    val rem = db.reminderDao().getReminderForExpense(expRowId) ?: return@processEntityDecisions null
                    CanonicalEntityHasher.hashReminder(rem, expUuid)
                },
                insertNewRow = { item, finalExpUuid ->
                    val expRowId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, finalExpUuid)
                        ?: resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, item.parentRefs["expense"])
                        ?: return@processEntityDecisions null
                    db.reminderDao().insertReminder(item.entity.copy(expenseId = expRowId))
                    expRowId
                },
                updateExistingRow = { _, primaryExpUuid, item ->
                    val expRowId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, primaryExpUuid)
                        ?: db.expenseDao().getExpenseBySyncUuid(primaryExpUuid)?.id
                        ?: return@processEntityDecisions false
                    db.reminderDao().insertReminder(item.entity.copy(expenseId = expRowId))
                    true
                }
            )

            // 10. Goal Contributions (strictly resolving goalId via SyncEntityType.FINANCIAL_GOAL)
            processEntityDecisions(
                decisions = session.contributionDecisions,
                computeHashForIncoming = { item ->
                    val gUuid = resolutionTable.resolveCanonicalUuid(SyncEntityType.FINANCIAL_GOAL, item.parentRefs["goal"].orEmpty())
                    CanonicalEntityHasher.hashGoalContribution(item.entity, gUuid)
                },
                computeHashForLocal = { uuid ->
                    val gc = db.goalContributionDao().getContributionBySyncUuid(uuid) ?: return@processEntityDecisions null
                    val gUuid = db.financialGoalDao().getGoalById(gc.goalId)?.syncUuid ?: return@processEntityDecisions null
                    CanonicalEntityHasher.hashGoalContribution(gc, gUuid)
                },
                insertNewRow = { item, finalUuid ->
                    val goalRowId = resolutionTable.resolveLocalRowId(SyncEntityType.FINANCIAL_GOAL, item.parentRefs["goal"])
                        ?: return@processEntityDecisions null
                    val newId = db.goalContributionDao().insertContribution(
                        item.entity.copy(id = 0L, goalId = goalRowId, syncUuid = finalUuid)
                    )
                    touchedGoalIds.add(goalRowId)
                    newId
                },
                updateExistingRow = { rowId, primaryUuid, item ->
                    val goalRowId = resolutionTable.resolveLocalRowId(SyncEntityType.FINANCIAL_GOAL, item.parentRefs["goal"])
                        ?: return@processEntityDecisions false
                    db.goalContributionDao().updateContribution(
                        item.entity.copy(id = rowId, goalId = goalRowId, syncUuid = primaryUuid)
                    )
                    touchedGoalIds.add(goalRowId)
                    true
                }
            )

            // 11. Auto-adopt non-conflicting remote tombstones (never deleting active rows silently!)
            for (tomb in session.autoAdoptedTombstones) {
                val (_, seq) = tracker.allocateNextOpSeqInTransaction()
                val strictAnc = CausalLineageEngine.parseStrictAncestors(tomb.ancestorTokensJson, tomb.deleteToken)
                val (encAnc, evicted) = CausalLineageEngine.encodeStrictAncestors(strictAnc, tomb.deleteToken)
                syncDao.upsertTombstone(
                    tomb.copy(
                        ancestorTokensJson = encAnc,
                        historyTruncated = tomb.historyTruncated || evicted,
                        deleteOpSeq = seq
                    )
                )
            }

            // 12. Process incoming tombstone conflicts (reverse topological order for ApplyBackup deletions)
            val orderedTombDecisions = session.tombstoneDecisions.sortedByDescending {
                val cType = (it as? PlannedEntityDecision.PendingConflict)?.conflict?.entityType
                when (cType) {
                    SyncEntityType.GOAL_CONTRIBUTION,
                    SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                    SyncEntityType.EXPENSE_REMINDER -> 3
                    SyncEntityType.BUDGET,
                    SyncEntityType.EXPENSE,
                    SyncEntityType.INCOME -> 2
                    SyncEntityType.FINANCIAL_GOAL -> 1
                    else -> 0
                }
            }

            for (dec in orderedTombDecisions) {
                val pending = dec as? PlannedEntityDecision.PendingConflict ?: continue
                val remoteTomb = pending.remoteTombstone ?: continue
                val localUuid = pending.localSyncUuid ?: continue
                val type = pending.conflict.entityType
                val choice = resolutions.getValue(pending.conflict.conflictId)

                when (choice) {
                    is ConflictResolutionChoice.KeepLocal -> {
                        // Keep local active entity alive and record remote deleteToken in strict ancestors!
                        val localRev = syncDao.getRevision(type.name, localUuid) ?: continue
                        val (devId, seq) = tracker.allocateNextOpSeqInTransaction()
                        val newRev = maxOf(localRev.rev, remoteTomb.deletedRev) + 1L
                        val newToken = CausalLineageEngine.formatToken(newRev, devId, seq)
                        val candAnc = buildList {
                            addAll(CausalLineageEngine.parseStrictAncestors(localRev.ancestorTokensJson, localRev.currentToken))
                            if (localRev.currentToken.isNotBlank()) add(localRev.currentToken)
                            addAll(CausalLineageEngine.parseStrictAncestors(remoteTomb.ancestorTokensJson, remoteTomb.deleteToken))
                            if (remoteTomb.deleteToken.isNotBlank()) add(remoteTomb.deleteToken)
                        }
                        val (encAnc, evicted) = CausalLineageEngine.encodeStrictAncestors(candAnc, newToken)
                        val mergedAliases = LinkedAliasesPayload.fromJsonString(localRev.linkedAliasesJson)
                            .mergeWith(
                                LinkedAliasesPayload.fromJsonString(remoteTomb.linkedAliasesJson),
                                excludePrimaryUuid = localUuid
                            )
                            .mergeWith(
                                LinkedAliasesPayload(
                                    syncUuids = if (remoteTomb.syncUuid != localUuid) setOf(remoteTomb.syncUuid) else emptySet(),
                                    originSourceIds = remoteTomb.originSourceId?.let { setOf(it) } ?: emptySet()
                                ),
                                excludePrimaryUuid = localUuid
                            )
                        syncDao.upsertRevision(
                            localRev.copy(
                                rev = newRev,
                                writerDeviceId = devId,
                                writerOpSeq = seq,
                                currentToken = newToken,
                                ancestorTokensJson = encAnc,
                                historyTruncated = localRev.historyTruncated || remoteTomb.historyTruncated || evicted,
                                updatedAtMillis = System.currentTimeMillis(),
                                localModOpSeq = seq,
                                linkedAliasesJson = mergedAliases.toJsonString()
                            )
                        )
                    }

                    is ConflictResolutionChoice.ApplyBackup -> {
                        // User explicitly confirmed deletion -> delete local row + cascade children cleanly and write convergent tombstone
                        deleteLocalEntityWithCascadeInTransaction(
                            type = type,
                            localUuid = localUuid,
                            localRowId = pending.localRowId,
                            remoteTomb = remoteTomb,
                            tracker = tracker,
                            touchedGoalIds = touchedGoalIds
                        )
                        resolutionTable.removeCanonicalLocalId(type, localUuid)
                    }

                    else -> Unit
                }
            }

            // 13. Recalculate exact balances (initialSavedCents + SUM(contributions)) for all touched FinancialGoals
            for (gid in touchedGoalIds) {
                val goal = db.financialGoalDao().getGoalById(gid) ?: continue
                val sumContribs = db.goalContributionDao().sumContributionsForGoal(gid)
                val exactSaved = (goal.initialSavedCents + sumContribs).coerceAtLeast(0L)
                db.financialGoalDao().updateGoal(
                    goal.copy(
                        savedCents = exactSaved,
                        isCompleted = exactSaved >= goal.targetCents && goal.targetCents > 0L
                    )
                )
            }
        }
    }

    // =========================================================================
    // FULL RESTORE (replaceExisting = true): IMMUTABLE DEVICE ID & MONOTONIC OPSEQ
    // =========================================================================

    suspend fun executeFullRestore(raw: ParsedBackupSnapshot) {
        val bundle = normalizeSnapshot(raw)

        db.withTransaction {
            val tracker = SyncRevisionTracker(db)
            val existingMeta = tracker.ensureMetadataInTransaction()
            val permanentLocalDeviceId = existingMeta.deviceId // NEVER overwritten by exporterDeviceId!
            val syncDao = db.syncMetadataDao()
            val existingTombstones = syncDao.getAllTombstones()

            // Calculate monotonic floor so localOpSeq NEVER regresses even if restoring an older backup of this same device
            var maxOwnOpSeqInBackup = 0L
            if (bundle.exporterDeviceId == permanentLocalDeviceId && bundle.exporterOpSeq != null) {
                maxOwnOpSeqInBackup = maxOf(maxOwnOpSeqInBackup, bundle.exporterOpSeq)
            }
            for (item in bundle.allResolvedItems()) {
                val r = item.revision ?: continue
                if (r.writerDeviceId == permanentLocalDeviceId) {
                    maxOwnOpSeqInBackup = maxOf(maxOwnOpSeqInBackup, r.writerOpSeq)
                }
                if (bundle.exporterDeviceId == permanentLocalDeviceId) {
                    maxOwnOpSeqInBackup = maxOf(maxOwnOpSeqInBackup, r.localModOpSeq)
                }
            }
            for (t in bundle.incomingTombstones) {
                if (t.deletedByDeviceId == permanentLocalDeviceId) {
                    maxOwnOpSeqInBackup = maxOf(maxOwnOpSeqInBackup, t.deletedWriterOpSeq)
                }
                if (bundle.exporterDeviceId == permanentLocalDeviceId) {
                    maxOwnOpSeqInBackup = maxOf(maxOwnOpSeqInBackup, t.deleteOpSeq)
                }
            }
            var opSeqCursor = maxOf(existingMeta.localOpSeq, maxOwnOpSeqInBackup) + 1L

            // Clear active financial tables in child-first order
            db.reminderDao().deleteAllReminders()
            db.expenseSplitDao().deleteAllSplitParticipants()
            db.goalContributionDao().deleteAllContributions()
            db.expenseDao().deleteAllExpenses()
            db.incomeDao().deleteAllIncomes()
            db.budgetDao().deleteAllBudgets()
            db.financialGoalDao().deleteAllGoals()
            if (bundle.paymentMethods.isNotEmpty()) db.paymentMethodDao().deleteAllPaymentMethods()
            if (bundle.categories.isNotEmpty()) db.categoryDao().deleteAllCategories()
            if (bundle.creditCards.isNotEmpty()) db.creditCardDao().deleteAllCreditCards()
            syncDao.deleteAllRevisions()

            val resolutionTable = TypedIdentityResolutionTable()

            // Restore catalogs & entities preserving explicit positive IDs when unique, or generating clean IDs,
            // while mapping every relational FK through TypedIdentityResolutionTable so PRAGMA foreign_key_check is 100% clean.
            for (item in bundle.paymentMethods) {
                val insertedId = db.paymentMethodDao().insertPaymentMethod(item.entity)
                resolutionTable.registerCanonicalLocalId(SyncEntityType.PAYMENT_METHOD, item.syncUuid, insertedId)
            }
            for (item in bundle.creditCards) {
                val insertedId = db.creditCardDao().insertCreditCard(item.entity)
                resolutionTable.registerCanonicalLocalId(SyncEntityType.CREDIT_CARD, item.syncUuid, insertedId)
            }
            for (item in bundle.categories) {
                val parentId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["parentCategory"])
                val insertedId = db.categoryDao().insertCategory(item.entity.copy(parentId = parentId))
                resolutionTable.registerCanonicalLocalId(SyncEntityType.CATEGORY, item.syncUuid, insertedId)
            }

            // Ensure at least one valid expense category exists if backup had none
            val fallbackExpenseCatId = db.categoryDao().getAllCategories().first()
                .firstOrNull { it.type == "expense" }?.id
                ?: db.categoryDao().insertCategory(
                    Category(
                        name = "Outros",
                        icon = "📦",
                        color = "#FF78909C",
                        type = "expense",
                        syncUuid = CanonicalEntityHasher.seedSyncUuid("cat:expense:Outros")
                    )
                )

            for (item in bundle.goals) {
                val insertedId = db.financialGoalDao().insertGoal(item.entity)
                resolutionTable.registerCanonicalLocalId(SyncEntityType.FINANCIAL_GOAL, item.syncUuid, insertedId)
            }
            for (item in bundle.budgets) {
                val catId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                val insertedId = db.budgetDao().insertBudget(item.entity.copy(categoryId = catId))
                resolutionTable.registerCanonicalLocalId(SyncEntityType.BUDGET, item.syncUuid, insertedId)
            }

            for (item in bundle.expenses) {
                val catId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                    ?: fallbackExpenseCatId
                val cardId = resolutionTable.resolveLocalRowId(SyncEntityType.CREDIT_CARD, item.parentRefs["card"])
                val rawMaster = item.parentRefs["masterExpense"]
                val masterId = if (rawMaster == "SELF") null else resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, rawMaster)
                val origRecId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, item.parentRefs["originalRecurringExpense"])
                val insertedId = db.expenseDao().insertExpense(
                    item.entity.copy(
                        categoryId = catId,
                        creditCardId = cardId,
                        masterExpenseId = masterId,
                        originalRecurringExpenseId = origRecId
                    )
                )
                if (rawMaster == "SELF" && insertedId > 0L) {
                    db.expenseDao().getExpenseById(insertedId)?.let { ins ->
                        db.expenseDao().updateExpense(ins.copy(masterExpenseId = insertedId))
                    }
                }
                resolutionTable.registerCanonicalLocalId(SyncEntityType.EXPENSE, item.syncUuid, insertedId)
            }

            for (item in bundle.incomes) {
                val catId = resolutionTable.resolveLocalRowId(SyncEntityType.CATEGORY, item.parentRefs["category"])
                val origRecId = resolutionTable.resolveLocalRowId(SyncEntityType.INCOME, item.parentRefs["originalRecurringIncome"])
                val insertedId = db.incomeDao().insertIncome(
                    item.entity.copy(
                        categoryId = catId,
                        originalRecurringIncomeId = origRecId
                    )
                )
                resolutionTable.registerCanonicalLocalId(SyncEntityType.INCOME, item.syncUuid, insertedId)
            }

            for (item in bundle.splitParticipants) {
                val expId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, item.parentRefs["expense"]) ?: continue
                val insertedId = db.expenseSplitDao().insertParticipant(item.entity.copy(expenseId = expId))
                resolutionTable.registerCanonicalLocalId(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, item.syncUuid, insertedId)
            }

            for (item in bundle.reminders) {
                val expId = resolutionTable.resolveLocalRowId(SyncEntityType.EXPENSE, item.parentRefs["expense"]) ?: continue
                db.reminderDao().insertReminder(item.entity.copy(expenseId = expId))
                resolutionTable.registerCanonicalLocalId(SyncEntityType.EXPENSE_REMINDER, item.syncUuid, expId)
            }

            val restoredContributionGoalIds = mutableSetOf<Long>()
            for (item in bundle.goalContributions) {
                val goalId = resolutionTable.resolveLocalRowId(SyncEntityType.FINANCIAL_GOAL, item.parentRefs["goal"]) ?: continue
                val insertedId = db.goalContributionDao().insertContribution(item.entity.copy(goalId = goalId))
                resolutionTable.registerCanonicalLocalId(SyncEntityType.GOAL_CONTRIBUTION, item.syncUuid, insertedId)
                restoredContributionGoalIds.add(goalId)
            }

            // Ensure restored goals with contributions have exact savedCents = initialSavedCents + SUM(contributions)
            for (gid in restoredContributionGoalIds) {
                val g = db.financialGoalDao().getGoalById(gid) ?: continue
                val sumContribs = db.goalContributionDao().sumContributionsForGoal(gid)
                val exactSaved = (g.initialSavedCents + sumContribs).coerceAtLeast(0L)
                db.financialGoalDao().updateGoal(
                    g.copy(
                        savedCents = exactSaved,
                        isCompleted = exactSaved >= g.targetCents && g.targetCents > 0L
                    )
                )
            }

            // Persist revisions for all restored entities
            val activeRestoredKeys = mutableSetOf<String>()
            val revisionsToInsert = mutableListOf<EntityRevisionEntity>()
            for (item in bundle.allResolvedItems()) {
                // Skip child items that were skipped due to missing parent
                if (resolutionTable.resolveLocalRowId(item.entityType, item.syncUuid) == null) continue
                activeRestoredKeys.add("${item.entityType.name}:${item.syncUuid}")
                val r = item.revision
                if (r != null) {
                    val strictAnc = CausalLineageEngine.parseStrictAncestors(r.ancestorTokensJson, r.currentToken)
                    val (encAnc, evicted) = CausalLineageEngine.encodeStrictAncestors(strictAnc, r.currentToken)
                    revisionsToInsert.add(
                        r.copy(
                            entityType = item.entityType.name,
                            syncUuid = item.syncUuid,
                            ancestorTokensJson = encAnc,
                            historyTruncated = r.historyTruncated || evicted,
                            localModOpSeq = opSeqCursor,
                            originSourceId = item.originSourceId ?: r.originSourceId
                        )
                    )
                }
            }
            if (revisionsToInsert.isNotEmpty()) {
                syncDao.upsertRevisions(revisionsToInsert)
            }

            // Reconcile tombstones: remove tombstones for restored active items, keep tombstones for absent items + incoming tombstones
            syncDao.deleteAllTombstones()
            val mergedTombMap = LinkedHashMap<String, SyncTombstoneEntity>()
            for (oldTomb in existingTombstones) {
                val key = "${oldTomb.entityType}:${oldTomb.syncUuid}"
                if (!activeRestoredKeys.contains(key)) {
                    mergedTombMap[key] = oldTomb
                }
            }
            for (inTomb in bundle.incomingTombstones) {
                val key = "${inTomb.entityType}:${inTomb.syncUuid}"
                if (!activeRestoredKeys.contains(key)) {
                    val strictAnc = CausalLineageEngine.parseStrictAncestors(inTomb.ancestorTokensJson, inTomb.deleteToken)
                    val (encAnc, evicted) = CausalLineageEngine.encodeStrictAncestors(strictAnc, inTomb.deleteToken)
                    mergedTombMap[key] = inTomb.copy(
                        ancestorTokensJson = encAnc,
                        historyTruncated = inTomb.historyTruncated || evicted,
                        deleteOpSeq = opSeqCursor
                    )
                }
            }
            if (mergedTombMap.isNotEmpty()) {
                syncDao.upsertTombstones(mergedTombMap.values.toList())
            }

            // Update sync_metadata preserving permanentLocalDeviceId and strictly monotonic opSeqCursor
            syncDao.upsertMetadata(
                existingMeta.copy(
                    id = 1,
                    deviceId = permanentLocalDeviceId,
                    localOpSeq = opSeqCursor
                )
            )

            // Guarantee 100% baseline revision coverage (e.g. if fallback category or v7/v8 record lacked explicit revision)
            tracker.ensureBaselineRevisionsInTransaction()
        }
    }

    // =========================================================================
    // INTERNAL HELPERS: CASCADE DELETE, CHOICE VALIDATION & READ SNAPSHOT
    // =========================================================================

    private fun validateChoiceForConflict(
        conflict: BackupMergeConflict,
        choice: ConflictResolutionChoice
    ) {
        when (conflict.conflictType) {
            BackupConflictType.AMBIGUOUS_LEGACY_MATCH -> {
                require(
                    choice is ConflictResolutionChoice.LinkToExisting ||
                        choice is ConflictResolutionChoice.ImportAsSeparate
                ) {
                    "Conflito de correspondência legada exige Vincular ao Existente ou Importar Separadamente."
                }
            }
            else -> {
                require(
                    choice is ConflictResolutionChoice.KeepLocal ||
                        choice is ConflictResolutionChoice.ApplyBackup
                ) {
                    "Conflito de revisão exige Manter Local ou Aplicar Backup."
                }
            }
        }
    }

    private suspend fun deleteLocalEntityWithCascadeInTransaction(
        type: SyncEntityType,
        localUuid: String,
        localRowId: Long?,
        remoteTomb: SyncTombstoneEntity,
        tracker: SyncRevisionTracker,
        touchedGoalIds: MutableSet<Long>
    ) {
        val syncDao = db.syncMetadataDao()
        val localRev = syncDao.getRevision(type.name, localUuid)

        when (type) {
            SyncEntityType.EXPENSE -> {
                val exp = localRowId?.let { db.expenseDao().getExpenseById(it) }
                    ?: db.expenseDao().getExpenseBySyncUuid(localUuid)
                if (exp != null) {
                    val splits = db.expenseSplitDao().getParticipantsForExpenseOnce(exp.id)
                    for (sp in splits) {
                        tracker.recordDeletionInTransaction(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, sp.syncUuid)
                    }
                    db.expenseSplitDao().deleteParticipantsForExpense(exp.id)
                    if (db.reminderDao().getReminderForExpense(exp.id) != null) {
                        db.reminderDao().deleteReminderForExpense(exp.id)
                        tracker.recordDeletionInTransaction(SyncEntityType.EXPENSE_REMINDER, exp.syncUuid)
                    }
                    db.expenseDao().deleteExpenseById(exp.id)
                }
            }

            SyncEntityType.EXPENSE_SPLIT_PARTICIPANT -> {
                val sp = localRowId?.let { db.expenseSplitDao().getParticipantById(it) }
                    ?: db.expenseSplitDao().getParticipantBySyncUuid(localUuid)
                if (sp != null) db.expenseSplitDao().deleteParticipantById(sp.id)
            }

            SyncEntityType.EXPENSE_REMINDER -> {
                val exp = db.expenseDao().getExpenseBySyncUuid(localUuid)
                val rowId = localRowId ?: exp?.id
                if (rowId != null) db.reminderDao().deleteReminderForExpense(rowId)
            }

            SyncEntityType.INCOME -> {
                val inc = localRowId?.let { db.incomeDao().getIncomeById(it) }
                    ?: db.incomeDao().getIncomeBySyncUuid(localUuid)
                if (inc != null) db.incomeDao().deleteIncomeById(inc.id)
            }

            SyncEntityType.BUDGET -> {
                val b = db.budgetDao().getBudgetBySyncUuid(localUuid)
                val idToDel = localRowId ?: b?.id
                if (idToDel != null) db.budgetDao().deleteBudgetById(idToDel)
            }

            SyncEntityType.FINANCIAL_GOAL -> {
                val g = localRowId?.let { db.financialGoalDao().getGoalById(it) }
                    ?: db.financialGoalDao().getGoalBySyncUuid(localUuid)
                if (g != null) {
                    val contribs = db.goalContributionDao().getContributionsForGoalOnce(g.id)
                    for (c in contribs) {
                        tracker.recordDeletionInTransaction(SyncEntityType.GOAL_CONTRIBUTION, c.syncUuid)
                    }
                    db.goalContributionDao().deleteContributionsForGoal(g.id)
                    db.financialGoalDao().deleteGoalById(g.id)
                    touchedGoalIds.remove(g.id)
                }
            }

            SyncEntityType.GOAL_CONTRIBUTION -> {
                val gc = localRowId?.let { db.goalContributionDao().getContributionById(it) }
                    ?: db.goalContributionDao().getContributionBySyncUuid(localUuid)
                if (gc != null) {
                    db.goalContributionDao().deleteContributionById(gc.id)
                    touchedGoalIds.add(gc.goalId)
                }
            }

            SyncEntityType.CREDIT_CARD -> {
                val card = localRowId?.let { db.creditCardDao().getCreditCardById(it) }
                    ?: db.creditCardDao().getCreditCardBySyncUuid(localUuid)
                if (card != null) {
                    // Detach expenses referencing this card so no dangling FK remains
                    val exps = db.expenseDao().getAllExpenses().first().filter { it.creditCardId == card.id }
                    for (e in exps) {
                        db.expenseDao().updateExpense(e.copy(creditCardId = null))
                    }
                    db.creditCardDao().deleteCreditCardById(card.id)
                }
            }

            SyncEntityType.CATEGORY -> {
                val cat = localRowId?.let { db.categoryDao().getCategoryById(it) }
                    ?: db.categoryDao().getCategoryBySyncUuid(localUuid)
                if (cat != null && db.expenseDao().countExpensesByCategory(cat.id) == 0) {
                    db.categoryDao().deleteCategoryById(cat.id)
                }
            }

            SyncEntityType.PAYMENT_METHOD -> {
                val pm = db.paymentMethodDao().getBySyncUuid(localUuid)
                if (pm != null) db.paymentMethodDao().deletePaymentMethodById(pm.id)
            }
        }

        // Write convergent tombstone preserving localUuid + aliases + strict ancestors
        val (devId, seq) = tracker.allocateNextOpSeqInTransaction()
        val delRev = maxOf(localRev?.rev ?: 0L, remoteTomb.deletedRev) + 1L
        val delToken = CausalLineageEngine.formatToken(delRev, devId, seq)
        val candAnc = buildList {
            if (localRev != null) {
                addAll(CausalLineageEngine.parseStrictAncestors(localRev.ancestorTokensJson, localRev.currentToken))
                if (localRev.currentToken.isNotBlank()) add(localRev.currentToken)
            }
            addAll(CausalLineageEngine.parseStrictAncestors(remoteTomb.ancestorTokensJson, remoteTomb.deleteToken))
            if (remoteTomb.deleteToken.isNotBlank()) add(remoteTomb.deleteToken)
        }
        val (encAnc, evicted) = CausalLineageEngine.encodeStrictAncestors(candAnc, delToken)
        val mergedAliases = LinkedAliasesPayload.fromJsonString(localRev?.linkedAliasesJson)
            .mergeWith(LinkedAliasesPayload.fromJsonString(remoteTomb.linkedAliasesJson), excludePrimaryUuid = localUuid)
            .mergeWith(
                LinkedAliasesPayload(
                    syncUuids = if (remoteTomb.syncUuid != localUuid) setOf(remoteTomb.syncUuid) else emptySet(),
                    originSourceIds = remoteTomb.originSourceId?.let { setOf(it) } ?: emptySet()
                ),
                excludePrimaryUuid = localUuid
            )

        syncDao.deleteRevision(type.name, localUuid)
        if (remoteTomb.syncUuid != localUuid) {
            syncDao.deleteRevision(type.name, remoteTomb.syncUuid)
        }
        syncDao.upsertTombstone(
            SyncTombstoneEntity(
                entityType = type.name,
                syncUuid = localUuid,
                naturalSignatureHash = remoteTomb.naturalSignatureHash,
                deletedRev = delRev,
                deletedByDeviceId = devId,
                deletedWriterOpSeq = seq,
                deleteToken = delToken,
                ancestorTokensJson = encAnc,
                historyTruncated = (localRev?.historyTruncated == true) || remoteTomb.historyTruncated || evicted,
                originSourceId = localRev?.originSourceId ?: remoteTomb.originSourceId,
                linkedAliasesJson = mergedAliases.toJsonString(),
                dismissedCandidateKeysJson = remoteTomb.dismissedCandidateKeysJson,
                deletedAtMillis = System.currentTimeMillis(),
                deleteOpSeq = seq
            )
        )
    }

    private fun NormalizedBackupBundle.allResolvedItems(): List<ResolvedIncomingItem<*>> = buildList {
        addAll(paymentMethods)
        addAll(creditCards)
        addAll(categories)
        addAll(goals)
        addAll(budgets)
        addAll(expenses)
        addAll(incomes)
        addAll(splitParticipants)
        addAll(reminders)
        addAll(goalContributions)
    }

    private data class LocalActiveEntry(
        val entityType: SyncEntityType,
        val syncUuid: String,
        val rowId: Long,
        val entity: Any,
        val contentHash: String,
        val naturalSignature: String,
        val revision: EntityRevisionEntity,
        val summaryTitle: String,
        val summaryDetails: String
    )

    private class LocalDatabaseReadSnapshot(
        val activeByType: Map<SyncEntityType, List<LocalActiveEntry>>,
        val tombstonesByType: Map<SyncEntityType, List<SyncTombstoneEntity>>,
        val expectedItemStateMap: Map<String, String>
    ) {
        fun populateInitialResolutionTable(table: TypedIdentityResolutionTable) {
            for ((type, entries) in activeByType) {
                for (e in entries) {
                    table.registerCanonicalLocalId(type, e.syncUuid, e.rowId)
                    val aliases = LinkedAliasesPayload.fromJsonString(e.revision.linkedAliasesJson)
                    for (aliasUuid in aliases.syncUuids) {
                        table.registerAliasResolution(type, aliasUuid, e.syncUuid, e.rowId)
                    }
                }
            }
        }

        fun exportInitialResolutionSnapshot(): Map<SyncEntityType, Map<String, Pair<String, Long?>>> {
            return activeByType.mapValues { (_, entries) ->
                entries.associate { it.syncUuid to (it.syncUuid to it.rowId) }
            }
        }

        fun findActiveMatches(
            entityType: SyncEntityType,
            incomingUuid: String,
            incomingOriginSourceId: String?,
            incomingAliases: LinkedAliasesPayload
        ): List<LocalActiveEntry> {
            val candidates = activeByType[entityType].orEmpty()
            // 1. Direct primary syncUuid match
            candidates.firstOrNull { it.syncUuid == incomingUuid }?.let { return listOf(it) }

            // 2. Bidirectional alias / originSourceId match strictly within this SyncEntityType
            return candidates.filter { local ->
                val localAliases = LinkedAliasesPayload.fromJsonString(local.revision.linkedAliasesJson)
                val matchByUuidAlias = incomingUuid in localAliases.syncUuids ||
                    local.syncUuid in incomingAliases.syncUuids ||
                    localAliases.syncUuids.any { it in incomingAliases.syncUuids }
                val matchByOrigin = (!incomingOriginSourceId.isNullOrBlank() && (
                    local.revision.originSourceId == incomingOriginSourceId ||
                        incomingOriginSourceId in localAliases.originSourceIds
                )) || (!local.revision.originSourceId.isNullOrBlank() &&
                    local.revision.originSourceId in incomingAliases.originSourceIds)
                matchByUuidAlias || matchByOrigin
            }
        }

        fun findTombstoneMatch(
            entityType: SyncEntityType,
            incomingUuid: String,
            incomingOriginSourceId: String?,
            incomingAliases: LinkedAliasesPayload
        ): SyncTombstoneEntity? {
            val tombs = tombstonesByType[entityType].orEmpty()
            tombs.firstOrNull { it.syncUuid == incomingUuid }?.let { return it }
            return tombs.firstOrNull { t ->
                val tAliases = LinkedAliasesPayload.fromJsonString(t.linkedAliasesJson)
                val byUuid = incomingUuid in tAliases.syncUuids || t.syncUuid in incomingAliases.syncUuids
                val byOrigin = !incomingOriginSourceId.isNullOrBlank() && (
                    t.originSourceId == incomingOriginSourceId || incomingOriginSourceId in tAliases.originSourceIds
                )
                byUuid || byOrigin
            }
        }

        fun findActiveMatchForTombstone(
            entityType: SyncEntityType,
            remoteTomb: SyncTombstoneEntity
        ): LocalActiveEntry? {
            val rAliases = LinkedAliasesPayload.fromJsonString(remoteTomb.linkedAliasesJson)
            return findActiveMatches(
                entityType = entityType,
                incomingUuid = remoteTomb.syncUuid,
                incomingOriginSourceId = remoteTomb.originSourceId,
                incomingAliases = rAliases
            ).firstOrNull()
        }

        fun findNaturalSignatureCandidates(
            entityType: SyncEntityType,
            naturalSignature: String
        ): List<LocalActiveEntry> {
            return activeByType[entityType].orEmpty().filter { it.naturalSignature == naturalSignature }
        }
    }

    private suspend fun captureLocalStateSnapshot(): LocalDatabaseReadSnapshot {
        val syncDao = db.syncMetadataDao()
        val meta = syncDao.getMetadata() ?: SyncMetadataEntity(id = 1, deviceId = "init", localOpSeq = 0L)
        val revisionsMap = syncDao.getAllRevisions().associateBy { "${it.entityType}:${it.syncUuid}" }
        val allTombstones = syncDao.getAllTombstones()

        val categories = db.categoryDao().getAllCategories().first()
        val catById = categories.associateBy { it.id }
        val cards = db.creditCardDao().getAllCreditCards().first()
        val cardById = cards.associateBy { it.id }
        val pms = db.paymentMethodDao().getAllPaymentMethods().first()
        val goals = db.financialGoalDao().getAllGoals().first()
        val goalById = goals.associateBy { it.id }
        val budgets = db.budgetDao().getAllBudgets().first()
        val expenses = db.expenseDao().getAllExpenses().first()
        val expById = expenses.associateBy { it.id }
        val incomes = db.incomeDao().getAllIncomes().first()
        val incById = incomes.associateBy { it.id }
        val splits = db.expenseSplitDao().getAllSplitParticipants().first()
        val reminders = db.reminderDao().getAllReminders().first()
        val contributions = db.goalContributionDao().getAllContributions().first()

        fun revOrFallback(type: SyncEntityType, uuid: String, hash: String): EntityRevisionEntity {
            return revisionsMap["${type.name}:$uuid"] ?: EntityRevisionEntity(
                entityType = type.name,
                syncUuid = uuid,
                rev = 1L,
                writerDeviceId = meta.deviceId,
                writerOpSeq = meta.localOpSeq,
                currentToken = CausalLineageEngine.formatToken(1L, meta.deviceId, meta.localOpSeq),
                ancestorTokensJson = "[]",
                historyTruncated = false,
                contentHash = hash,
                updatedAtMillis = 0L,
                localModOpSeq = meta.localOpSeq
            )
        }

        val activeByType = mutableMapOf<SyncEntityType, MutableList<LocalActiveEntry>>()
        val stateMap = LinkedHashMap<String, String>()

        fun register(entry: LocalActiveEntry) {
            activeByType.getOrPut(entry.entityType) { mutableListOf() }.add(entry)
            stateMap["ACTIVE:${entry.entityType.name}:${entry.syncUuid}"] =
                "${entry.rowId}|${entry.contentHash}|${entry.revision.currentToken}|${entry.revision.ancestorTokensJson}|${entry.revision.linkedAliasesJson}"
        }

        for (pm in pms) {
            val h = CanonicalEntityHasher.hashPaymentMethod(pm)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.PAYMENT_METHOD,
                    syncUuid = pm.syncUuid,
                    rowId = pm.id,
                    entity = pm,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignaturePaymentMethod(pm),
                    revision = revOrFallback(SyncEntityType.PAYMENT_METHOD, pm.syncUuid, h),
                    summaryTitle = pm.label,
                    summaryDetails = "${pm.label} (${pm.code})"
                )
            )
        }

        for (card in cards) {
            val h = CanonicalEntityHasher.hashCreditCard(card)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.CREDIT_CARD,
                    syncUuid = card.syncUuid,
                    rowId = card.id,
                    entity = card,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureCreditCard(card),
                    revision = revOrFallback(SyncEntityType.CREDIT_CARD, card.syncUuid, h),
                    summaryTitle = "Cartão ${card.name}",
                    summaryDetails = "Cartão ${card.name}"
                )
            )
        }

        for (cat in categories) {
            val pUuid = cat.parentId?.let { catById[it]?.syncUuid }
            val h = CanonicalEntityHasher.hashCategory(cat, pUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.CATEGORY,
                    syncUuid = cat.syncUuid,
                    rowId = cat.id,
                    entity = cat,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureCategory(cat),
                    revision = revOrFallback(SyncEntityType.CATEGORY, cat.syncUuid, h),
                    summaryTitle = "Categoria ${cat.name}",
                    summaryDetails = "${cat.icon} ${cat.name} (${cat.type})"
                )
            )
        }

        for (g in goals) {
            val h = CanonicalEntityHasher.hashFinancialGoal(g)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.FINANCIAL_GOAL,
                    syncUuid = g.syncUuid,
                    rowId = g.id,
                    entity = g,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureFinancialGoal(g),
                    revision = revOrFallback(SyncEntityType.FINANCIAL_GOAL, g.syncUuid, h),
                    summaryTitle = "Meta: ${g.title}",
                    summaryDetails = "${g.title} • Alvo ${MoneyFormatter.formatCents(g.targetCents)}"
                )
            )
        }

        for (b in budgets) {
            val catUuid = b.categoryId?.let { catById[it]?.syncUuid }
            val h = CanonicalEntityHasher.hashBudget(b, catUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.BUDGET,
                    syncUuid = b.syncUuid,
                    rowId = b.id,
                    entity = b,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureBudget(b, catUuid),
                    revision = revOrFallback(SyncEntityType.BUDGET, b.syncUuid, h),
                    summaryTitle = "Orçamento ${b.yearMonth}",
                    summaryDetails = "Período ${b.yearMonth} • ${MoneyFormatter.formatCents(b.limitCents)}"
                )
            )
        }

        for (exp in expenses) {
            val catUuid = catById[exp.categoryId]?.syncUuid
            val cardUuid = exp.creditCardId?.let { cardById[it]?.syncUuid } ?: exp.creditCardName?.lowercase()
            val masterUuid = exp.masterExpenseId?.takeIf { it != exp.id }?.let { expById[it]?.syncUuid }
            val origRecUuid = exp.originalRecurringExpenseId?.takeIf { it != exp.id }?.let { expById[it]?.syncUuid }
            val h = CanonicalEntityHasher.hashExpense(exp, catUuid, cardUuid, masterUuid, origRecUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.EXPENSE,
                    syncUuid = exp.syncUuid,
                    rowId = exp.id,
                    entity = exp,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureExpense(exp),
                    revision = revOrFallback(SyncEntityType.EXPENSE, exp.syncUuid, h),
                    summaryTitle = exp.description.ifBlank { "Despesa" },
                    summaryDetails = "${exp.description} • ${MoneyFormatter.formatCents(exp.effectiveCents)} • ${PtBrDateUtils.formatDdMmYyyy(exp.date)}"
                )
            )
        }

        for (inc in incomes) {
            val catUuid = inc.categoryId?.let { catById[it]?.syncUuid }
            val origRecUuid = inc.originalRecurringIncomeId?.takeIf { it != inc.id }?.let { incById[it]?.syncUuid }
            val h = CanonicalEntityHasher.hashIncome(inc, catUuid, origRecUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.INCOME,
                    syncUuid = inc.syncUuid,
                    rowId = inc.id,
                    entity = inc,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureIncome(inc),
                    revision = revOrFallback(SyncEntityType.INCOME, inc.syncUuid, h),
                    summaryTitle = inc.description.ifBlank { "Receita" },
                    summaryDetails = "${inc.description} • ${MoneyFormatter.formatCents(inc.effectiveCents)} • ${PtBrDateUtils.formatDdMmYyyy(inc.date)}"
                )
            )
        }

        for (sp in splits) {
            val expUuid = expById[sp.expenseId]?.syncUuid ?: continue
            val h = CanonicalEntityHasher.hashSplitParticipant(sp, expUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.EXPENSE_SPLIT_PARTICIPANT,
                    syncUuid = sp.syncUuid,
                    rowId = sp.id,
                    entity = sp,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureSplitParticipant(sp, expUuid),
                    revision = revOrFallback(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT, sp.syncUuid, h),
                    summaryTitle = "Rateio: ${sp.participantName}",
                    summaryDetails = "${sp.participantName} • ${MoneyFormatter.formatCents(sp.amountCents)}"
                )
            )
        }

        for (rem in reminders) {
            val expUuid = expById[rem.expenseId]?.syncUuid ?: continue
            val h = CanonicalEntityHasher.hashReminder(rem, expUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.EXPENSE_REMINDER,
                    syncUuid = expUuid,
                    rowId = rem.expenseId,
                    entity = rem,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureReminder(expUuid),
                    revision = revOrFallback(SyncEntityType.EXPENSE_REMINDER, expUuid, h),
                    summaryTitle = "Lembrete de vencimento",
                    summaryDetails = "Dia ${rem.reminderDay} às %02d:%02d".format(rem.reminderHour, rem.reminderMinute)
                )
            )
        }

        for (gc in contributions) {
            val goalUuid = goalById[gc.goalId]?.syncUuid ?: continue
            val h = CanonicalEntityHasher.hashGoalContribution(gc, goalUuid)
            register(
                LocalActiveEntry(
                    entityType = SyncEntityType.GOAL_CONTRIBUTION,
                    syncUuid = gc.syncUuid,
                    rowId = gc.id,
                    entity = gc,
                    contentHash = h,
                    naturalSignature = CanonicalEntityHasher.naturalSignatureGoalContribution(gc, goalUuid),
                    revision = revOrFallback(SyncEntityType.GOAL_CONTRIBUTION, gc.syncUuid, h),
                    summaryTitle = "Aporte em meta",
                    summaryDetails = "${MoneyFormatter.formatCents(gc.amountCents)} em ${PtBrDateUtils.formatDdMmYyyy(gc.timestampMillis)}"
                )
            )
        }

        val tombsByType = mutableMapOf<SyncEntityType, MutableList<SyncTombstoneEntity>>()
        for (t in allTombstones) {
            val type = SyncEntityType.fromNameOrNull(t.entityType) ?: continue
            tombsByType.getOrPut(type) { mutableListOf() }.add(t)
            stateMap["TOMB:${type.name}:${t.syncUuid}"] =
                "${t.deleteToken}|${t.ancestorTokensJson}|${t.linkedAliasesJson}"
        }

        return LocalDatabaseReadSnapshot(
            activeByType = activeByType,
            tombstonesByType = tombsByType,
            expectedItemStateMap = stateMap
        )
    }
}
