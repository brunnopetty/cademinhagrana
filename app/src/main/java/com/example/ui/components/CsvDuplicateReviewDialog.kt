package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.database.CreditCard
import com.example.database.CsvImportAnalysis
import com.example.database.Expense
import com.example.database.effectiveCents
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.ui.theme.LocalFinanceColors

@Composable
fun CsvDuplicateReviewDialog(
    analysis: CsvImportAnalysis,
    onIgnoreDuplicates: () -> Unit,
    onImportWithSelection: (importAllDuplicates: Boolean, selectedRowNumbers: Set<Int>) -> Unit,
    onDismiss: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    var selectedRows by remember(analysis) { mutableStateOf(emptySet<Int>()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("csv_duplicate_review_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Revisão de Importação CSV", fontWeight = FontWeight.ExtraBold)
                Text(
                    text = "${analysis.uniqueRecords.size} inédito(s) • ${analysis.duplicateCandidates.size} possível(is) duplicado(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Identificamos registros que já parecem constar no histórico. Nenhum lançamento existente será apagado. Marque abaixo apenas os itens que você deseja importar mesmo assim, ou ignore os duplicados.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                analysis.duplicateCandidates.take(30).forEach { candidate ->
                    val checked = selectedRows.contains(candidate.rowNumber)
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = financeColors.subtleSurface),
                        border = BorderStroke(1.dp, financeColors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedRows = if (checked) selectedRows - candidate.rowNumber else selectedRows + candidate.rowNumber
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedRows = if (isChecked) selectedRows + candidate.rowNumber else selectedRows - candidate.rowNumber
                                }
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = candidate.description,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "${MoneyFormatter.formatCents(candidate.amountCents)} • ${PtBrDateUtils.formatDdMmYyyy(candidate.dateMillis)} • ${candidate.paymentLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                candidate.duplicateReason?.let { reason ->
                                    Text(
                                        text = reason.labelPtBr,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = financeColors.warning
                                    )
                                }
                            }
                        }
                    }
                }

                if (analysis.duplicateCandidates.size > 30) {
                    Text(
                        text = "...e mais ${analysis.duplicateCandidates.size - 30} registro(s) semelhante(s).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onIgnoreDuplicates,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("csv_ignore_duplicates_btn")
                ) {
                    Text(
                        text = if (analysis.uniqueRecords.isNotEmpty()) {
                            "Ignorar duplicados (importar ${analysis.uniqueRecords.size})"
                        } else {
                            "Ignorar duplicados"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (selectedRows.isNotEmpty()) {
                            onImportWithSelection(false, selectedRows)
                        } else {
                            onImportWithSelection(true, emptySet())
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("csv_import_anyway_btn")
                ) {
                    Text(
                        text = if (selectedRows.isNotEmpty()) {
                            "Importar inéditos + ${selectedRows.size} selecionado(s)"
                        } else {
                            "Importar todos mesmo assim"
                        },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Cancelar")
                }
            }
        }
    )
}

@Composable
fun UnassignedCreditExpensesReviewDialog(
    unassignedExpenses: List<Expense>,
    creditCards: List<CreditCard>,
    hidden: Boolean,
    onAssignCard: (expenseId: Long, card: CreditCard?) -> Unit,
    onDismiss: () -> Unit
) {
    val financeColors = LocalFinanceColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("unassigned_cards_review_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Revisão de Compras sem Cartão", fontWeight = FontWeight.ExtraBold)
                Text(
                    text = "Atribua individualmente apenas se desejar — o histórico nunca é alterado em massa",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (unassignedExpenses.isEmpty()) {
                    Text(
                        text = "Todas as compras no crédito revisadas!",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    unassignedExpenses.take(30).forEach { exp ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = financeColors.subtleSurface),
                            border = BorderStroke(1.dp, financeColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = exp.description,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "${PtBrDateUtils.formatDdMmYyyy(exp.date)} • Competência ${exp.month}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = MoneyFormatter.formatCents(exp.effectiveCents, hidden),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.ExtraBold),
                                        color = financeColors.expense
                                    )
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    creditCards.forEach { card ->
                                        AssistChip(
                                            onClick = { onAssignCard(exp.id, card) },
                                            leadingIcon = {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(parseCategoryColor(card.color))
                                                )
                                            },
                                            label = { Text("Vincular ${card.name}", fontSize = 11.sp) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Concluir", fontWeight = FontWeight.Bold)
            }
        }
    )
}
