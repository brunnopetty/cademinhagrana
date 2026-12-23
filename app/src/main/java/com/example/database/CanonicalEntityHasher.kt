package com.example.database

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

enum class SyncEntityType {
    CATEGORY,
    CREDIT_CARD,
    PAYMENT_METHOD,
    EXPENSE,
    EXPENSE_SPLIT_PARTICIPANT,
    INCOME,
    BUDGET,
    FINANCIAL_GOAL,
    GOAL_CONTRIBUTION,
    EXPENSE_REMINDER;

    companion object {
        fun fromNameOrNull(raw: String?): SyncEntityType? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

/**
 * Deterministic, versioned ("ch1") canonical hashing and legacy identity derivation.
 *
 * Guarantees:
 * - Excludes all SQLite auto-generated integer IDs/FKs, Double representations, syncUuid,
 *   and derived fields (FinancialGoal.savedCents, FinancialGoal.isCompleted).
 * - Uses exact Long cents and length-prefixed UTF-8 + Unicode NFC normalized tokens.
 */
object CanonicalEntityHasher {

    private val LEGACY_V6_PLACEHOLDER_REGEX = Regex(
        pattern = "^(cat|card|exp|inc)-v6-\\d+$",
        option = RegexOption.IGNORE_CASE
    )

    fun isAuthoritativeSyncUuid(uuid: String?): Boolean {
        val clean = uuid?.trim() ?: return false
        if (clean.isEmpty()) return false
        if (LEGACY_V6_PLACEHOLDER_REGEX.matches(clean)) return false
        return true
    }

    fun normalizeText(value: String): String {
        return Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
    }

    fun normalizeOptionalText(value: String?): String? {
        val trimmed = value?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return Normalizer.normalize(trimmed, Normalizer.Form.NFC)
    }

    fun seedSyncUuid(seedKey: String): String {
        val normalized = "cmg-seed-v1:${normalizeText(seedKey).lowercase(Locale.ROOT)}"
        return UUID.nameUUIDFromBytes(normalized.toByteArray(StandardCharsets.UTF_8)).toString()
    }

    fun spawnRecurringSyncUuid(
        kind: String,
        masterSyncUuid: String,
        month: String,
        occurrenceIndex: Int
    ): String {
        val seed = "cmg-spawn-v1:${kind.lowercase(Locale.ROOT)}:${normalizeText(masterSyncUuid)}:${normalizeText(month)}:$occurrenceIndex"
        return UUID.nameUUIDFromBytes(seed.toByteArray(StandardCharsets.UTF_8)).toString()
    }

    fun buildOriginSourceId(
        backupSnapshotId: String,
        entityType: SyncEntityType,
        naturalSignature: String,
        ordinal: Int
    ): String {
        return "${normalizeText(backupSnapshotId)}|${entityType.name}|${normalizeText(naturalSignature)}#ord=$ordinal"
    }

    fun deriveLegacySyncUuid(originSourceId: String): String {
        val seed = "cmg-origin-v1:${normalizeText(originSourceId)}"
        return UUID.nameUUIDFromBytes(seed.toByteArray(StandardCharsets.UTF_8)).toString()
    }

    fun initialLegacyOriginToken(backupSnapshotId: String): Pair<String, String> {
        val shortSnap = backupSnapshotId.removePrefix("snap-v1:").take(16).ifBlank { "legacy" }
        val writerId = "origin:$shortSnap"
        val token = "1:$writerId:0"
        return writerId to token
    }

    fun hashCategory(
        category: Category,
        parentCategorySyncUuid: String?
    ): String = buildCh1Hash(SyncEntityType.CATEGORY) {
        appendStr(category.type.lowercase(Locale.ROOT))
        appendStr(category.name)
        appendStr(category.icon)
        appendStr(category.color.uppercase(Locale.ROOT))
        appendOptStr(parentCategorySyncUuid)
    }

    fun naturalSignatureCategory(category: Category): String = buildCh1Sig("NAT_CATEGORY") {
        appendStr(category.type.lowercase(Locale.ROOT))
        appendStr(category.name.lowercase(Locale.ROOT))
    }

    fun hashCreditCard(card: CreditCard): String = buildCh1Hash(SyncEntityType.CREDIT_CARD) {
        appendStr(card.name)
        appendStr(card.color.uppercase(Locale.ROOT))
        appendOptInt(card.closingDay)
        appendOptInt(card.dueDay)
        appendOptLong(card.creditLimitCents)
    }

    fun naturalSignatureCreditCard(card: CreditCard): String = buildCh1Sig("NAT_CREDIT_CARD") {
        appendStr(card.name.lowercase(Locale.ROOT))
    }

    fun hashPaymentMethod(pm: PaymentMethodConfig): String = buildCh1Hash(SyncEntityType.PAYMENT_METHOD) {
        appendStr(pm.code.lowercase(Locale.ROOT))
        appendStr(pm.label)
        appendStr(pm.icon)
        appendBool(pm.isCardBased)
        appendBool(pm.isSplitPartner)
        appendBool(pm.isEnabled)
    }

    fun naturalSignaturePaymentMethod(pm: PaymentMethodConfig): String = buildCh1Sig("NAT_PAYMENT_METHOD") {
        appendStr(pm.code.lowercase(Locale.ROOT))
    }

    fun hashExpense(
        expense: Expense,
        categoryRef: String?,
        cardRef: String?,
        masterExpenseRef: String?,
        originalRecurringExpenseRef: String?
    ): String = buildCh1Hash(SyncEntityType.EXPENSE) {
        val resolvedMasterRef = when {
            expense.isInstallment && (expense.masterExpenseId == null || (expense.id > 0L && expense.masterExpenseId == expense.id) || expense.currentInstallment == 1) ->
                "SELF_INSTALLMENT_MASTER"
            masterExpenseRef != null -> "MASTER:$masterExpenseRef"
            else -> null
        }
        val resolvedOrigRecRef = when {
            expense.originalRecurringExpenseId == null -> null
            expense.id > 0L && expense.originalRecurringExpenseId == expense.id -> null
            originalRecurringExpenseRef != null -> "REC_MASTER:$originalRecurringExpenseRef"
            else -> null
        }
        appendStr(expense.description)
        appendOptStr(expense.invoiceName)
        appendLong(expense.effectiveCents)
        appendOptStr(categoryRef)
        appendStr(expense.paymentMethod.lowercase(Locale.ROOT))
        appendLong(expense.date)
        appendStr(expense.month)
        appendBool(expense.isInstallment)
        appendBool(expense.isRecurring)
        appendBool(expense.isFixed)
        appendStr(expense.recurrenceFrequency.lowercase(Locale.ROOT))
        appendOptInt(expense.currentInstallment)
        appendOptInt(expense.totalInstallments)
        appendOptStr(resolvedMasterRef)
        appendOptStr(resolvedOrigRecRef)
        appendOptStr(cardRef)
        appendOptStr(expense.creditCardName)
        appendOptStr(expense.notes)
        appendOptStr(expense.splitWithPerson)
        appendOptInt(expense.splitSharePercent)
        appendOptStr(expense.paidByName)
        appendOptStr(expense.originId)
    }

    fun naturalSignatureExpense(expense: Expense): String = buildCh1Sig("NAT_EXPENSE") {
        appendStr(expense.description.lowercase(Locale.ROOT))
        appendLong(expense.effectiveCents)
        appendLong(expense.date)
        appendStr(expense.month)
        appendStr(expense.paymentMethod.lowercase(Locale.ROOT))
        appendOptInt(expense.currentInstallment)
        appendOptInt(expense.totalInstallments)
        appendBool(expense.isRecurring)
    }

    fun hashSplitParticipant(
        participant: ExpenseSplitParticipant,
        expenseSyncUuid: String
    ): String = buildCh1Hash(SyncEntityType.EXPENSE_SPLIT_PARTICIPANT) {
        appendStr(expenseSyncUuid)
        appendStr(participant.participantName)
        appendBool(participant.isPayer)
        appendInt(participant.shareBasisPoints)
        appendLong(participant.amountCents)
        appendBool(participant.isSettled)
        appendOptLong(if (!participant.isPayer && participant.isSettled) participant.settledAtMillis else null)
        appendOptStr(participant.notes)
    }

    fun naturalSignatureSplitParticipant(
        participant: ExpenseSplitParticipant,
        expenseRef: String
    ): String = buildCh1Sig("NAT_SPLIT_PARTICIPANT") {
        appendStr(expenseRef)
        appendStr(participant.participantName.lowercase(Locale.ROOT))
        appendLong(participant.amountCents)
        appendBool(participant.isPayer)
    }

    fun hashIncome(
        income: Income,
        categoryRef: String?,
        originalRecurringIncomeRef: String?
    ): String = buildCh1Hash(SyncEntityType.INCOME) {
        val resolvedOrigRec = when {
            income.originalRecurringIncomeId == null -> null
            income.id > 0L && income.originalRecurringIncomeId == income.id -> null
            originalRecurringIncomeRef != null -> "REC_MASTER:$originalRecurringIncomeRef"
            else -> null
        }
        appendStr(income.description)
        appendLong(income.effectiveCents)
        appendLong(income.date)
        appendStr(income.month)
        appendStr(income.category.lowercase(Locale.ROOT))
        appendOptStr(categoryRef)
        appendStr(income.frequency.lowercase(Locale.ROOT))
        appendBool(income.isRecurring)
        appendOptStr(resolvedOrigRec)
        appendOptStr(income.notes)
        appendOptStr(income.originId)
    }

    fun naturalSignatureIncome(income: Income): String = buildCh1Sig("NAT_INCOME") {
        appendStr(income.description.lowercase(Locale.ROOT))
        appendLong(income.effectiveCents)
        appendLong(income.date)
        appendStr(income.month)
        appendStr(income.category.lowercase(Locale.ROOT))
        appendStr(income.frequency.lowercase(Locale.ROOT))
        appendBool(income.isRecurring)
    }

    fun hashBudget(
        budget: Budget,
        categoryRef: String?
    ): String = buildCh1Hash(SyncEntityType.BUDGET) {
        appendStr(budget.yearMonth)
        appendOptStr(categoryRef ?: "GLOBAL")
        appendLong(budget.limitCents)
        appendInt(budget.alertThresholdPercent)
    }

    fun naturalSignatureBudget(
        budget: Budget,
        categoryRef: String?
    ): String = buildCh1Sig("NAT_BUDGET") {
        appendStr(budget.yearMonth)
        appendOptStr(categoryRef ?: "GLOBAL")
    }

    fun hashFinancialGoal(goal: FinancialGoal): String = buildCh1Hash(SyncEntityType.FINANCIAL_GOAL) {
        appendStr(goal.title)
        appendLong(goal.targetCents)
        appendLong(goal.initialSavedCents)
        appendOptLong(goal.deadlineDate)
        appendStr(goal.icon)
        appendStr(goal.color.uppercase(Locale.ROOT))
        appendOptStr(goal.notes)
    }

    fun naturalSignatureFinancialGoal(goal: FinancialGoal): String = buildCh1Sig("NAT_GOAL") {
        appendStr(goal.title.lowercase(Locale.ROOT))
        appendLong(goal.targetCents)
    }

    fun hashGoalContribution(
        contribution: GoalContribution,
        goalSyncUuid: String
    ): String = buildCh1Hash(SyncEntityType.GOAL_CONTRIBUTION) {
        appendStr(goalSyncUuid)
        appendLong(contribution.amountCents)
        appendLong(contribution.timestampMillis)
        appendOptStr(contribution.notes)
        appendLong(contribution.createdAtMillis)
    }

    fun naturalSignatureGoalContribution(
        contribution: GoalContribution,
        goalRef: String
    ): String = buildCh1Sig("NAT_GOAL_CONTRIB") {
        appendStr(goalRef)
        appendLong(contribution.amountCents)
        appendLong(contribution.timestampMillis)
    }

    fun hashReminder(
        reminder: ExpenseReminder,
        expenseSyncUuid: String
    ): String = buildCh1Hash(SyncEntityType.EXPENSE_REMINDER) {
        appendStr(expenseSyncUuid)
        appendInt(reminder.reminderDay)
        appendInt(reminder.reminderHour)
        appendInt(reminder.reminderMinute)
        appendBool(reminder.isEnabled)
    }

    fun naturalSignatureReminder(expenseRef: String): String = buildCh1Sig("NAT_REMINDER") {
        appendStr(expenseRef)
    }

    /**
     * Computes a deterministic snapshot ID over the normalized payload of a legacy backup file
     * so two independent devices importing the exact same legacy file derive identical
     * backupSnapshotId and syncUuids, whereas distinct legacy files produce distinct IDs.
     */
    fun computeLegacySnapshotId(
        schemaVersion: Int,
        exportedAt: Long?,
        exportedDate: String?,
        orderedRecordDigestEntries: List<String>
    ): String {
        val builder = CanonicalPayloadBuilder("SNAP_V1")
        builder.appendInt(schemaVersion)
        builder.appendOptLong(exportedAt)
        builder.appendOptStr(exportedDate)
        builder.appendInt(orderedRecordDigestEntries.size)
        for (entry in orderedRecordDigestEntries) {
            builder.appendStr(entry)
        }
        return "snap-v1:${sha256HexLower(builder.build())}"
    }

    fun sha256HexLower(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    private inline fun buildCh1Hash(
        type: SyncEntityType,
        block: CanonicalPayloadBuilder.() -> Unit
    ): String {
        val builder = CanonicalPayloadBuilder("ch1|${type.name}")
        builder.block()
        return "ch1:${sha256HexLower(builder.build())}"
    }

    private inline fun buildCh1Sig(
        domain: String,
        block: CanonicalPayloadBuilder.() -> Unit
    ): String {
        val builder = CanonicalPayloadBuilder("ch1|$domain")
        builder.block()
        return "ch1:${sha256HexLower(builder.build())}"
    }

    class CanonicalPayloadBuilder(prefix: String) {
        private val sb = StringBuilder(256).apply {
            append(prefix)
            append('|')
        }

        fun appendStr(value: String) {
            val norm = normalizeText(value)
            val byteLen = norm.toByteArray(StandardCharsets.UTF_8).size
            sb.append("S:").append(byteLen).append(':').append(norm).append('|')
        }

        fun appendOptStr(value: String?) {
            val norm = normalizeOptionalText(value)
            if (norm == null) {
                sb.append("N|")
            } else {
                val byteLen = norm.toByteArray(StandardCharsets.UTF_8).size
                sb.append("S:").append(byteLen).append(':').append(norm).append('|')
            }
        }

        fun appendLong(value: Long) {
            sb.append("I:").append(value).append('|')
        }

        fun appendOptLong(value: Long?) {
            if (value == null) sb.append("N|") else sb.append("I:").append(value).append('|')
        }

        fun appendInt(value: Int) {
            sb.append("I:").append(value).append('|')
        }

        fun appendOptInt(value: Int?) {
            if (value == null) sb.append("N|") else sb.append("I:").append(value).append('|')
        }

        fun appendBool(value: Boolean) {
            sb.append("B:").append(if (value) 1 else 0).append('|')
        }

        fun build(): String = sb.toString()
    }
}
