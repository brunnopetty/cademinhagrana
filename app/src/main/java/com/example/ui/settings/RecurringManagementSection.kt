package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.database.RecurrenceRuleStatus
import com.example.database.RecurrenceScheduleCalculator
import com.example.database.RecurringOccurrenceHistoryItem
import com.example.database.RecurringRuleKind
import com.example.database.RecurringRuleOverview
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.ui.designsystem.SectionCard
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalValuesHidden

@Composable
fun RecurringManagementSectionCard(
    activeRules: List<RecurringRuleOverview>,
    pausedRules: List<RecurringRuleOverview>,
    feedbackMessage: String?,
    onDismissFeedback: () -> Unit,
    onOpenDetails: (RecurringRuleOverview) -> Unit,
    onEditRule: (RecurringRuleOverview) -> Unit,
    onRequestPause: (RecurringRuleOverview) -> Unit,
    onRequestResume: (RecurringRuleOverview) -> Unit,
    onRequestDelete: (RecurringRuleOverview) -> Unit
) {
    val totalCount = activeRules.size + pausedRules.size
    val subtitleText = when {
        totalCount == 0 -> "Nenhuma ainda"
        pausedRules.isEmpty() -> if (activeRules.size == 1) "1 ativa" else "${activeRules.size} ativas"
        else -> "Ativas: ${activeRules.size} · Pausadas: ${pausedRules.size}"
    }

    SectionCard(
        title = "Recorrências",
        subtitle = subtitleText,
        icon = Icons.Filled.Repeat,
        iconColor = Color(0xFF0B7F55),
        modifier = Modifier.testTag("settings_recurring_section_card")
    ) {
        if (!feedbackMessage.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("recurring_feedback_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = feedbackMessage,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissFeedback) {
                        Text("OK", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (totalCount == 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(14.dp)
                    .testTag("recurring_empty_state"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Repeat,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Marque um lançamento como recorrente para acompanhar, pausar ou encerrar por aqui.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            if (activeRules.isNotEmpty()) {
                RecurringGroupHeader(
                    title = "Ativas (${activeRules.size})",
                    isPausedGroup = false,
                    modifier = Modifier.testTag("recurring_section_active")
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    activeRules.forEach { rule ->
                        RecurringRuleRow(
                            rule = rule,
                            onOpenDetails = { onOpenDetails(rule) },
                            onEditRule = { onEditRule(rule) },
                            onTogglePause = { onRequestPause(rule) },
                            onDeleteRule = { onRequestDelete(rule) }
                        )
                    }
                }
            }

            if (pausedRules.isNotEmpty()) {
                if (activeRules.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                }
                RecurringGroupHeader(
                    title = "Pausadas (${pausedRules.size})",
                    isPausedGroup = true,
                    modifier = Modifier.testTag("recurring_section_paused")
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    pausedRules.forEach { rule ->
                        RecurringRuleRow(
                            rule = rule,
                            onOpenDetails = { onOpenDetails(rule) },
                            onEditRule = { onEditRule(rule) },
                            onTogglePause = { onRequestResume(rule) },
                            onDeleteRule = { onRequestDelete(rule) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecurringGroupHeader(
    title: String,
    isPausedGroup: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    if (isPausedGroup) MaterialTheme.colorScheme.outline
                    else MaterialTheme.colorScheme.primary
                )
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = if (isPausedGroup) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecurringRuleRow(
    rule: RecurringRuleOverview,
    onOpenDetails: () -> Unit,
    onEditRule: () -> Unit,
    onTogglePause: () -> Unit,
    onDeleteRule: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current
    val kindKey = rule.kind.name.lowercase()
    val isPaused = rule.status == RecurrenceRuleStatus.PAUSED
    val isExpense = rule.kind == RecurringRuleKind.EXPENSE

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetails)
            .testTag("recurring_rule_card_${kindKey}_${rule.masterId}"),
        shape = RoundedCornerShape(16.dp),
        color = if (isPaused) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        } else {
            financeColors.subtleSurface
        },
        border = BorderStroke(
            0.dp, Color.Transparent
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = rule.description,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val nextInfo = if (isPaused) {
                        "Pausada • sem novas gerações"
                    } else if (rule.nextExpectedDateMillis != null && rule.nextExpectedMonth != null) {
                        "Próxima: ${PtBrDateUtils.formatDdMmYyyy(rule.nextExpectedDateMillis)}"
                    } else {
                        "Início: ${PtBrDateUtils.formatDdMmYyyy(rule.startDateMillis)}"
                    }
                    Text(
                        text = "${RecurrenceScheduleCalculator.formatFrequencyLabelPtBr(rule.frequency)} • $nextInfo",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = if (isExpense) {
                        MoneyFormatter.formatCents(-rule.amountCents, hidden)
                    } else {
                        MoneyFormatter.formatCents(rule.amountCents, hidden, showPlusSign = true)
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                    color = if (isExpense) MaterialTheme.colorScheme.onSurface else financeColors.income
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    RecurringBadge(
                        text = if (isExpense) "Despesa" else "Receita",
                        containerColor = if (isExpense) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                        } else {
                            financeColors.incomeContainer.copy(alpha = 0.8f)
                        },
                        contentColor = if (isExpense) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            financeColors.onIncomeContainer
                        }
                    )
                    RecurringBadge(
                        text = if (isPaused) "Pausada" else "Ativa",
                        containerColor = if (isPaused) {
                            MaterialTheme.colorScheme.surfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        contentColor = if (isPaused) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        }
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenDetails,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("recurring_details_btn_${kindKey}_${rule.masterId}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "Detalhes de ${rule.description}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onEditRule,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("recurring_edit_btn_${kindKey}_${rule.masterId}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "Editar regra ${rule.description}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("recurring_toggle_pause_btn_${kindKey}_${rule.masterId}")
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Filled.PlayCircleOutline else Icons.Filled.PauseCircleOutline,
                            contentDescription = if (isPaused) "Reativar ${rule.description}" else "Pausar ${rule.description}",
                            tint = if (isPaused) financeColors.income else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onDeleteRule,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("recurring_delete_rule_btn_${kindKey}_${rule.masterId}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Excluir regra ${rule.description}",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecurringBadge(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        contentColor = contentColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun RecurringPauseConfirmDialog(
    rule: RecurringRuleOverview,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("recurring_confirm_pause_dialog"),
        title = { Text("Pausar recorrência?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "Ao pausar \"${rule.description}\", nenhum lançamento futuro será gerado automaticamente nem entrará em projeções futuras. Todos os lançamentos já existentes no histórico permanecem intactos."
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("recurring_confirm_pause_action")
            ) {
                Text("Pausar regra", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}

@Composable
fun RecurringResumeConfirmDialog(
    rule: RecurringRuleOverview,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val templateDateMillis = rule.templateExpense?.date ?: rule.templateIncome?.date ?: rule.startDateMillis
    val templateMonth = rule.templateExpense?.month ?: rule.templateIncome?.month ?: rule.startMonth
    val materializedMonths = rule.occurrences.map { it.month }.toSet()
    val todayFloor = PtBrDateUtils.startOfDayMillis(System.currentTimeMillis())
    val previewNext = RecurrenceScheduleCalculator.computeNextRecurringOccurrence(
        masterMonth = rule.startMonth,
        templateDateMillis = templateDateMillis,
        templateMonth = templateMonth,
        frequency = rule.frequency,
        materializedMonths = materializedMonths,
        resumeMinDateMillis = todayFloor,
        referenceNowMillis = System.currentTimeMillis()
    )

    val nextDesc = if (previewNext != null) {
        "Próxima ocorrência prevista: ${PtBrDateUtils.formatDdMmYyyy(previewNext.first)} (${PtBrDateUtils.formatMonthYearShort(previewNext.second)})."
    } else {
        "A regra voltará a gerar ocorrências a partir do próximo ciclo elegível."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("recurring_confirm_resume_dialog"),
        title = { Text("Reativar recorrência?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "Ao reativar \"${rule.description}\", os meses que ficaram pausados não serão criados retroativamente e não haverá duplicidade. $nextDesc"
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("recurring_confirm_resume_action")
            ) {
                Text("Reativar regra", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}

@Composable
fun RecurringDeleteRuleConfirmDialog(
    rule: RecurringRuleOverview,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("recurring_confirm_delete_dialog"),
        title = { Text("Excluir regra recorrente?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "A regra \"${rule.description}\" será removida e encerrada para não gerar nenhuma ocorrência futura. Todos os lançamentos históricos já registrados no aplicativo serão preservados integralmente."
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("recurring_confirm_delete_action")
            ) {
                Text("Excluir regra", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}

@Composable
fun RecurringRuleDetailsDialog(
    rule: RecurringRuleOverview,
    onEditRule: () -> Unit,
    onTogglePause: () -> Unit,
    onDeleteRule: () -> Unit,
    onSelectOccurrence: (RecurringOccurrenceHistoryItem) -> Unit,
    onDismiss: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current
    val isExpense = rule.kind == RecurringRuleKind.EXPENSE
    val isPaused = rule.status == RecurrenceRuleStatus.PAUSED

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 560.dp)
                .heightIn(max = 640.dp)
                .testTag("recurring_rule_details_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, financeColors.cardBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = rule.description,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)
                        )
                        Text(
                            text = if (isExpense) "Despesa Recorrente" else "Receita Recorrente",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Fechar detalhes"
                        )
                    }
                }

                HorizontalDivider()

                DetailKeyValueRow(
                    label = "Valor atual",
                    value = if (isExpense) {
                        MoneyFormatter.formatCents(-rule.amountCents, hidden)
                    } else {
                        MoneyFormatter.formatCents(rule.amountCents, hidden, showPlusSign = true)
                    }
                )
                DetailKeyValueRow(
                    label = "Frequência",
                    value = RecurrenceScheduleCalculator.formatFrequencyLabelPtBr(rule.frequency)
                )
                DetailKeyValueRow(
                    label = "Data de início",
                    value = "${PtBrDateUtils.formatDdMmYyyy(rule.startDateMillis)} (${PtBrDateUtils.formatMonthYearShort(rule.startMonth)})"
                )
                DetailKeyValueRow(
                    label = "Estado atual",
                    value = if (isPaused) "Pausada" else "Ativa"
                )
                DetailKeyValueRow(
                    label = "Próxima ocorrência",
                    value = if (isPaused) {
                        "Regra pausada"
                    } else if (rule.nextExpectedDateMillis != null && rule.nextExpectedMonth != null) {
                        "${PtBrDateUtils.formatDdMmYyyy(rule.nextExpectedDateMillis)} (${PtBrDateUtils.formatMonthYearShort(rule.nextExpectedMonth)})"
                    } else {
                        "Não programada"
                    }
                )

                HorizontalDivider()

                Text(
                    text = "Histórico materializado (${rule.occurrences.size})",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )

                if (rule.occurrences.isEmpty()) {
                    Text(
                        text = "Nenhuma ocorrência registrada ainda.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    rule.occurrences.forEach { occ ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectOccurrence(occ) }
                                .testTag("recurring_history_item_${occ.entityId}"),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${PtBrDateUtils.formatMonthYearShort(occ.month)} • ${PtBrDateUtils.formatDdMmYyyy(occ.dateMillis)}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    val subTag = when {
                                        occ.isOnlyThisOverride -> "Edição pontual (só este mês)"
                                        occ.isMaster -> "Lançamento inicial • Toque para editar"
                                        else -> "Ocorrência gerada • Toque para editar"
                                    }
                                    Text(
                                        text = subTag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = if (isExpense) {
                                        MoneyFormatter.formatCents(-occ.amountCents, hidden)
                                    } else {
                                        MoneyFormatter.formatCents(occ.amountCents, hidden, showPlusSign = true)
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (isExpense) financeColors.expense else financeColors.income
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onEditRule,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("recurring_details_edit_btn")
                    ) {
                        Text("Editar regra", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("recurring_details_toggle_pause_btn")
                    ) {
                        Text(if (isPaused) "Reativar" else "Pausar", fontSize = 12.sp)
                    }
                }
                TextButton(
                    onClick = onDeleteRule,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("recurring_details_delete_btn")
                ) {
                    Text(
                        text = "Excluir regra (preservar histórico)",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Fechar", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailKeyValueRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 8.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
            textAlign = TextAlign.End
        )
    }
}
