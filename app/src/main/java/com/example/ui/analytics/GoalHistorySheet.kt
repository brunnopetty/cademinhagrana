package com.example.ui.analytics

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.database.FinancialGoal
import com.example.database.GoalContribution
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.ui.theme.LocalFinanceColors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalHistorySheet(
    goal: FinancialGoal,
    contributions: List<GoalContribution>,
    hidden: Boolean,
    onAddContribution: (amountCents: Long, timestampMillis: Long, notes: String?) -> Unit,
    onUpdateContribution: (GoalContribution) -> Unit,
    onDeleteContribution: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    var showAddDialog by remember { mutableStateOf(false) }
    var editingContribution by remember { mutableStateOf<GoalContribution?>(null) }
    var deletingContribution by remember { mutableStateOf<GoalContribution?>(null) }

    val progress = if (goal.targetCents > 0L) {
        (goal.savedCents.toFloat() / goal.targetCents.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val pct = (progress * 100f).roundToInt()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("goal_history_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${goal.icon} ${goal.title}",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)
                    )
                    Text(
                        text = "Histórico auditável de aportes individuais",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Fechar histórico da meta")
                }
            }

            // Summary Card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = financeColors.subtleSurface),
                border = BorderStroke(1.dp, financeColors.cardBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Total acumulado",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = MoneyFormatter.formatCents(goal.savedCents, hidden),
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = financeColors.income,
                                modifier = Modifier.testTag("goal_history_total_value")
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "$pct% da meta",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Text(
                        text = "Meta: ${MoneyFormatter.formatCents(goal.targetCents, hidden)} • ${contributions.size} aporte(s) registrado(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }
            }

            Button(
                onClick = { showAddDialog = true },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("goal_history_new_contrib_btn")
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Registrar Novo Aporte", fontWeight = FontWeight.Bold)
            }

            if (goal.initialSavedCents > 0L) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Saldo inicial preservado",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Valor acumulado anterior mantido integralmente sem criar aportes fictícios",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = MoneyFormatter.formatCents(goal.initialSavedCents, hidden),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.ExtraBold)
                        )
                    }
                }
            }

            if (contributions.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(financeColors.subtleSurface)
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "Nenhum aporte individual registrado ainda",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Cada novo depósito nesta meta ficará salvo aqui com data, horário e observação.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = "Aportes Realizados (${contributions.size})",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    contributions.forEach { contrib ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, financeColors.cardBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("goal_contrib_item_${contrib.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = MoneyFormatter.formatCents(contrib.amountCents, hidden, showPlusSign = true),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                                        color = financeColors.income
                                    )
                                    Text(
                                        text = PtBrDateUtils.formatDateTime(contrib.timestampMillis),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (!contrib.notes.isNullOrBlank()) {
                                        Text(
                                            text = contrib.notes,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { editingContribution = contrib },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("edit_goal_contrib_${contrib.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Edit,
                                            contentDescription = "Editar aporte",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { deletingContribution = contrib },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("delete_goal_contrib_${contrib.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = "Excluir aporte",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        GoalContributionEditorDialog(
            goalTitle = goal.title,
            editingContribution = null,
            onDismiss = { showAddDialog = false },
            onConfirm = { amountCents, timestampMillis, notes ->
                onAddContribution(amountCents, timestampMillis, notes)
                showAddDialog = false
            }
        )
    }

    editingContribution?.let { current ->
        GoalContributionEditorDialog(
            goalTitle = goal.title,
            editingContribution = current,
            onDismiss = { editingContribution = null },
            onConfirm = { amountCents, timestampMillis, notes ->
                onUpdateContribution(
                    current.copy(
                        amountCents = amountCents,
                        timestampMillis = timestampMillis,
                        notes = notes
                    )
                )
                editingContribution = null
            }
        )
    }

    deletingContribution?.let { current ->
        AlertDialog(
            onDismissRequest = { deletingContribution = null },
            title = { Text("Excluir Aporte?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "O valor de ${MoneyFormatter.formatCents(current.amountCents, hidden)} será descontado automaticamente do saldo acumulado da meta '${goal.title}'."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteContribution(current.id)
                        deletingContribution = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Excluir Aporte", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingContribution = null }) {
                    Text("Cancelar")
                }
            }
        )
    }
}

@Composable
fun GoalContributionEditorDialog(
    goalTitle: String,
    editingContribution: GoalContribution?,
    onDismiss: () -> Unit,
    onConfirm: (amountCents: Long, timestampMillis: Long, notes: String?) -> Unit
) {
    val context = LocalContext.current
    var amountText by remember(editingContribution?.id) {
        mutableStateOf(
            editingContribution?.let { MoneyFormatter.formatPlainNumberFromCents(it.amountCents) } ?: ""
        )
    }
    var dateText by remember(editingContribution?.id) {
        mutableStateOf(
            PtBrDateUtils.formatDdMmYyyy(editingContribution?.timestampMillis ?: System.currentTimeMillis())
        )
    }
    var notesText by remember(editingContribution?.id) {
        mutableStateOf(editingContribution?.notes.orEmpty())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (editingContribution != null) "Editar Aporte" else "Guardar em $goalTitle",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Valor do aporte (R$)") },
                    placeholder = { Text("Ex: 250,00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("goal_contrib_amount_input")
                )
                OutlinedTextField(
                    value = dateText,
                    onValueChange = { dateText = it },
                    label = { Text("Data (DD-MM-AAAA)") },
                    placeholder = { Text("04-11-2026") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("goal_contrib_date_input")
                )
                OutlinedTextField(
                    value = notesText,
                    onValueChange = { notesText = it },
                    label = { Text("Observação (opcional)") },
                    placeholder = { Text("Ex: Décimo terceiro, rendimento extra") },
                    maxLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("goal_contrib_notes_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = MoneyFormatter.parseFlexibleToCents(amountText) ?: 0L
                    if (cents <= 0L) {
                        Toast.makeText(context, "Informe um valor maior que zero.", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val parsedDate = PtBrDateUtils.parseDdMmYyyy(dateText)
                        ?: editingContribution?.timestampMillis
                        ?: System.currentTimeMillis()
                    onConfirm(cents, parsedDate, notesText.trim().ifBlank { null })
                },
                modifier = Modifier.testTag("goal_contrib_confirm_btn")
            ) {
                Text(
                    text = if (editingContribution != null) "Salvar" else "Confirmar Aporte",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}
