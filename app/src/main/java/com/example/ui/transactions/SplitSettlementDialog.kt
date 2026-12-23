package com.example.ui.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.database.Expense
import com.example.database.ExpenseSplitParticipant
import com.example.database.effectiveCents
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.ui.theme.LocalFinanceColors

@Composable
fun SplitSettlementDialog(
    expense: Expense,
    participants: List<ExpenseSplitParticipant>,
    hidden: Boolean,
    onToggleSettled: (participantId: Long, settled: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val summary = remember(expense.effectiveCents, participants) {
        ExpenseSplitCalculator.summarize(expense.effectiveCents, participants)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("split_settlement_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Divisão: ${expense.description}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)
                )
                Text(
                    text = "Quem pagou: ${summary.payerName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Summary Box
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = financeColors.subtleSurface),
                    border = BorderStroke(1.dp, financeColors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Valor total:", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = MoneyFormatter.formatCents(summary.totalCents, hidden),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.ExtraBold)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Pendente de acerto:", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = MoneyFormatter.formatCents(summary.pendingReimbursementCents, hidden),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = if (summary.isAllSettled) financeColors.income else financeColors.warning,
                                modifier = Modifier.testTag("split_pending_amount_value")
                            )
                        }
                    }
                }

                participants.forEach { p ->
                    val pctStr = ExpenseSplitCalculator.formatBasisPointsPercent(p.shareBasisPoints)
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, financeColors.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "${p.participantName} ($pctStr)",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = MoneyFormatter.formatCents(p.amountCents, hidden),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.ExtraBold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (p.isPayer) {
                                    Text(
                                        text = "Realizou o pagamento integral",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = financeColors.income
                                    )
                                } else if (p.isSettled) {
                                    val datePart = p.settledAtMillis?.let { " em ${PtBrDateUtils.formatDdMmYyyy(it)}" }.orEmpty()
                                    Text(
                                        text = "Acerto realizado$datePart",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = financeColors.income
                                    )
                                } else {
                                    Text(
                                        text = "Acerto pendente",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = financeColors.warning
                                    )
                                }
                                if (!p.notes.isNullOrBlank()) {
                                    Text(
                                        text = p.notes,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (p.isPayer) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(financeColors.incomeContainer)
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "Pagou",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = financeColors.onIncomeContainer
                                    )
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { onToggleSettled(p.id, !p.isSettled) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 40.dp)
                                        .testTag("toggle_settle_participant_${p.id}")
                                ) {
                                    Icon(
                                        imageVector = if (p.isSettled) Icons.Filled.CheckCircle else Icons.Filled.Schedule,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (p.isSettled) "Acertado" else "Acertar",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Fechar", fontWeight = FontWeight.Bold)
            }
        }
    )
}
