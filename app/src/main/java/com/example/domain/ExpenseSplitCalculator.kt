package com.example.domain

import com.example.database.ExpenseSplitParticipant
import kotlin.math.roundToInt

data class SplitParticipantDraft(
    val name: String,
    val isPayer: Boolean = false,
    val shareBasisPoints: Int = 0, // 10000 = 100.00%
    val customAmountCents: Long? = null,
    val isSettled: Boolean = false,
    val settledAtMillis: Long? = null,
    val notes: String? = null
)

data class SharedExpenseSummary(
    val totalCents: Long,
    val payerName: String,
    val participantsCount: Int,
    val settledCents: Long,
    val pendingReimbursementCents: Long,
    val pendingParticipantsCount: Int,
    val isAllSettled: Boolean
)

/**
 * Pure Long-cents engine for multi-participant expense splitting.
 * Guarantees mathematically that the sum of participant shares ALWAYS equals [totalCents],
 * distributing remainder cents deterministically in participant order without mutating [totalCents].
 */
object ExpenseSplitCalculator {

    /**
     * Splits [totalCents] equally among [participantNames] (minimum 1, typically 2..N).
     * Example: R$ 300,00 (30_000L) / 3 -> [10_000L, 10_000L, 10_000L].
     * Example: R$ 100,00 (10_000L) / 3 -> [3_334L, 3_333L, 3_333L] (exact sum = 10_000L).
     */
    fun buildEqualSplit(
        expenseId: Long = 0L,
        totalCents: Long,
        participantNames: List<String>,
        payerIndex: Int = 0,
        existingSettlementByName: Map<String, Pair<Boolean, Long?>> = emptyMap(),
        notesByName: Map<String, String?> = emptyMap()
    ): List<ExpenseSplitParticipant> {
        val cleanNames = participantNames.map { it.trim() }.filter { it.isNotEmpty() }
        require(cleanNames.isNotEmpty()) { "Informe ao menos um participante para a divisão." }
        require(totalCents >= 0L) { "O valor total da despesa não pode ser negativo." }

        val count = cleanNames.size
        val safePayerIndex = payerIndex.coerceIn(0, count - 1)

        val baseCents = totalCents / count
        val remainderCents = (totalCents % count).toInt()

        val baseBp = 10_000 / count
        val remainderBp = 10_000 % count

        return cleanNames.mapIndexed { idx, name ->
            val shareCents = if (idx < remainderCents) baseCents + 1L else baseCents
            val shareBp = if (idx < remainderBp) baseBp + 1 else baseBp
            val isPayer = idx == safePayerIndex
            val prevSettlement = existingSettlementByName[name.lowercase(PtBrLocale)]
            val settled = if (isPayer) true else (prevSettlement?.first ?: false)
            val settledAt = if (isPayer) {
                null
            } else if (settled) {
                prevSettlement?.second ?: System.currentTimeMillis()
            } else {
                null
            }

            ExpenseSplitParticipant(
                expenseId = expenseId,
                participantName = name,
                isPayer = isPayer,
                shareBasisPoints = shareBp,
                amountCents = shareCents,
                isSettled = settled,
                settledAtMillis = settledAt,
                notes = notesByName[name.lowercase(PtBrLocale)]
            )
        }
    }

    /**
     * Splits [totalCents] by basis points (10_000 = 100.00%) using Largest Remainder / deterministic index tie-break
     * so the sum of `amountCents` equals [totalCents] to the exact cent.
     */
    fun buildPercentageSplit(
        expenseId: Long = 0L,
        totalCents: Long,
        drafts: List<SplitParticipantDraft>
    ): List<ExpenseSplitParticipant> {
        val valid = drafts.filter { it.name.trim().isNotEmpty() }
        require(valid.isNotEmpty()) { "Informe ao menos um participante." }
        require(totalCents >= 0L) { "O valor total não pode ser negativo." }

        val totalBp = valid.sumOf { it.shareBasisPoints }
        require(totalBp == 10_000) {
            "A soma dos percentuais deve ser exatamente 100% (atual: ${formatBasisPointsPercent(totalBp)})."
        }

        val exactNumerators = valid.map { totalCents * it.shareBasisPoints.toLong() }
        val floorShares = exactNumerators.map { it / 10_000L }.toMutableList()
        val remainders = exactNumerators.mapIndexed { index, num -> index to (num % 10_000L) }
        var missingCents = (totalCents - floorShares.sum()).toInt()

        // Distribute remainder cents deterministically: highest fractional remainder first, then stable index order
        val sortedByRemainder = remainders.sortedWith(
            compareByDescending<Pair<Int, Long>> { it.second }.thenBy { it.first }
        )
        var cursor = 0
        while (missingCents > 0 && sortedByRemainder.isNotEmpty()) {
            val targetIdx = sortedByRemainder[cursor % sortedByRemainder.size].first
            floorShares[targetIdx] = floorShares[targetIdx] + 1L
            missingCents--
            cursor++
        }

        val payerIdx = valid.indexOfFirst { it.isPayer }.let { if (it >= 0) it else 0 }

        return valid.mapIndexed { idx, draft ->
            val isPayer = idx == payerIdx
            val settled = if (isPayer) true else draft.isSettled
            ExpenseSplitParticipant(
                expenseId = expenseId,
                participantName = draft.name.trim(),
                isPayer = isPayer,
                shareBasisPoints = draft.shareBasisPoints,
                amountCents = floorShares[idx],
                isSettled = settled,
                settledAtMillis = if (!isPayer && settled) (draft.settledAtMillis ?: System.currentTimeMillis()) else null,
                notes = draft.notes?.trim()?.ifBlank { null }
            )
        }
    }

    /**
     * Builds participants from explicit per-participant cent amounts, enforcing exact equality with [totalCents].
     */
    fun buildCustomAmountSplit(
        expenseId: Long = 0L,
        totalCents: Long,
        drafts: List<SplitParticipantDraft>
    ): List<ExpenseSplitParticipant> {
        val valid = drafts.filter { it.name.trim().isNotEmpty() }
        require(valid.isNotEmpty()) { "Informe ao menos um participante." }
        val amounts = valid.map { (it.customAmountCents ?: 0L).coerceAtLeast(0L) }
        val sum = amounts.sum()
        require(sum == totalCents) {
            "A soma das partes (${MoneyFormatter.formatCents(sum)}) deve corresponder exatamente ao total (${MoneyFormatter.formatCents(totalCents)})."
        }

        val payerIdx = valid.indexOfFirst { it.isPayer }.let { if (it >= 0) it else 0 }
        val rawBps = if (totalCents > 0L) {
            amounts.map { ((it * 10_000.0) / totalCents.toDouble()).roundToInt() }.toMutableList()
        } else {
            MutableList(valid.size) { 0 }
        }
        if (totalCents > 0L && rawBps.isNotEmpty()) {
            val bpDiff = 10_000 - rawBps.sum()
            rawBps[0] = (rawBps[0] + bpDiff).coerceIn(0, 10_000)
        }

        return valid.mapIndexed { idx, draft ->
            val isPayer = idx == payerIdx
            val settled = if (isPayer) true else draft.isSettled
            ExpenseSplitParticipant(
                expenseId = expenseId,
                participantName = draft.name.trim(),
                isPayer = isPayer,
                shareBasisPoints = rawBps[idx],
                amountCents = amounts[idx],
                isSettled = settled,
                settledAtMillis = if (!isPayer && settled) (draft.settledAtMillis ?: System.currentTimeMillis()) else null,
                notes = draft.notes?.trim()?.ifBlank { null }
            )
        }
    }

    /**
     * Rescales an existing split template proportionally to [targetInstallmentCents] (e.g. for individual installments)
     * while preserving exact cent totals.
     */
    fun rescaleParticipantsToTotal(
        template: List<ExpenseSplitParticipant>,
        targetExpenseId: Long,
        targetTotalCents: Long
    ): List<ExpenseSplitParticipant> {
        if (template.isEmpty()) return emptyList()
        val bpSum = template.sumOf { it.shareBasisPoints }
        if (bpSum == 10_000) {
            return buildPercentageSplit(
                expenseId = targetExpenseId,
                totalCents = targetTotalCents,
                drafts = template.map {
                    SplitParticipantDraft(
                        name = it.participantName,
                        isPayer = it.isPayer,
                        shareBasisPoints = it.shareBasisPoints,
                        isSettled = it.isSettled,
                        settledAtMillis = it.settledAtMillis,
                        notes = it.notes
                    )
                }
            )
        }
        val payerIndex = template.indexOfFirst { it.isPayer }.coerceAtLeast(0)
        return buildEqualSplit(
            expenseId = targetExpenseId,
            totalCents = targetTotalCents,
            participantNames = template.map { it.participantName },
            payerIndex = payerIndex
        )
    }

    /**
     * Computes exact reimbursement status:
     * Example: R$ 300,00 paid by Participante 1, split equally among 3 (R$ 100,00 each):
     * - Payer: Participante 1
     * - Pending reimbursement: R$ 200,00 (2 pending participants).
     */
    fun summarize(totalCents: Long, participants: List<ExpenseSplitParticipant>): SharedExpenseSummary {
        val payer = participants.firstOrNull { it.isPayer }?.participantName
            ?: participants.firstOrNull()?.participantName
            ?: "Você"
        val nonPayers = participants.filter { !it.isPayer }
        val pendingList = nonPayers.filter { !it.isSettled && it.amountCents > 0L }
        val pendingCents = pendingList.sumOf { it.amountCents }
        val settledCents = participants.filter { it.isPayer || it.isSettled }.sumOf { it.amountCents }

        return SharedExpenseSummary(
            totalCents = totalCents,
            payerName = payer,
            participantsCount = participants.size,
            settledCents = settledCents,
            pendingReimbursementCents = pendingCents,
            pendingParticipantsCount = pendingList.size,
            isAllSettled = pendingCents == 0L
        )
    }

    fun formatBasisPointsPercent(basisPoints: Int): String {
        val whole = basisPoints / 100
        val frac = basisPoints % 100
        return if (frac == 0) "$whole%" else String.format(PtBrLocale, "%d,%02d%%", whole, frac)
    }
}
