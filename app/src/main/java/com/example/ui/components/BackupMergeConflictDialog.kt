package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.database.BackupConflictType
import com.example.database.BackupMergeConflict
import com.example.database.BackupMergePlan
import com.example.database.ConflictResolutionChoice
import com.example.ui.theme.LocalFinanceColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupMergeConflictDialog(
    plan: BackupMergePlan,
    isBusy: Boolean = false,
    onConfirmMerge: (Map<String, ConflictResolutionChoice>) -> Unit,
    onCancel: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val resolutions = remember(plan.planId) {
        mutableStateMapOf<String, ConflictResolutionChoice>()
    }

    val allResolved = resolutions.size == plan.conflicts.size && plan.conflicts.all { resolutions.containsKey(it.conflictId) }
    val hasKeepOrApplyConflicts = plan.conflicts.any { it.supportsKeepOrApply }

    Dialog(
        onDismissRequest = { if (!isBusy) onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 580.dp)
                .heightIn(max = 740.dp)
                .testTag("backup_merge_conflict_dialog"),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, financeColors.cardBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MergeType,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Revisar Conflitos da Mesclagem",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${plan.conflicts.size} item(ns) aguardando decisão • ${plan.autoInsertCount} novos • ${plan.autoUpdateCount} atualizações",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(
                        onClick = { if (!isBusy) onCancel() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("close_backup_merge_conflict_dialog_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Cancelar mesclagem",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = "Nenhum dado foi alterado ainda. Escolha como tratar cada divergência abaixo para concluir a mesclagem em uma transação segura.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Batch selection helpers (fill choices visibly without auto-submitting)
                if (hasKeepOrApplyConflicts && plan.conflicts.size > 1) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                plan.conflicts.filter { it.supportsKeepOrApply }.forEach { c ->
                                    resolutions[c.conflictId] = ConflictResolutionChoice.KeepLocal
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("batch_select_keep_local_btn")
                        ) {
                            Text("Marcar todos: Manter deste aparelho")
                        }
                        OutlinedButton(
                            onClick = {
                                plan.conflicts.filter { it.supportsKeepOrApply }.forEach { c ->
                                    resolutions[c.conflictId] = ConflictResolutionChoice.ApplyBackup
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("batch_select_apply_backup_btn")
                        ) {
                            Text("Marcar todos: Aplicar do backup")
                        }
                    }
                }

                HorizontalDivider(color = financeColors.cardBorder)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(
                        items = plan.conflicts,
                        key = { _, c -> c.conflictId }
                    ) { idx, conflict ->
                        ConflictItemCard(
                            index = idx + 1,
                            conflict = conflict,
                            selectedChoice = resolutions[conflict.conflictId],
                            enabled = !isBusy,
                            onSelectChoice = { choice ->
                                resolutions[conflict.conflictId] = choice
                            }
                        )
                    }
                }

                HorizontalDivider(color = financeColors.cardBorder)

                // Footer actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onCancel,
                        enabled = !isBusy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cancel_backup_merge_conflicts_btn")
                    ) {
                        Text("Cancelar")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirmMerge(resolutions.toMap()) },
                        enabled = allResolved && !isBusy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_backup_merge_conflicts_btn")
                    ) {
                        Text(
                            text = if (isBusy) "Aplicando..." else "Confirmar Mesclagem (${resolutions.size}/${plan.conflicts.size})",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConflictItemCard(
    index: Int,
    conflict: BackupMergeConflict,
    selectedChoice: ConflictResolutionChoice?,
    enabled: Boolean,
    onSelectChoice: (ConflictResolutionChoice) -> Unit
) {
    val financeColors = LocalFinanceColors.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(financeColors.subtleSurface)
            .border(1.dp, financeColors.cardBorder, RoundedCornerShape(16.dp))
            .padding(14.dp)
            .testTag("conflict_card_${conflict.conflictId}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$index. ${conflict.title}",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = conflictTypeLabelPtBr(conflict.conflictType),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        Text(
            text = conflict.reasonDescription,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Neste aparelho: ${conflict.localSummary}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "No backup: ${conflict.backupSummary}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (conflict.supportsKeepOrApply) {
            ConflictRadioOptionRow(
                label = "Manter versão deste aparelho",
                selected = selectedChoice is ConflictResolutionChoice.KeepLocal,
                enabled = enabled,
                testTag = "choice_keep_local_${conflict.conflictId}",
                onClick = { onSelectChoice(ConflictResolutionChoice.KeepLocal) }
            )
            ConflictRadioOptionRow(
                label = "Aplicar versão do backup",
                selected = selectedChoice is ConflictResolutionChoice.ApplyBackup,
                enabled = enabled,
                testTag = "choice_apply_backup_${conflict.conflictId}",
                onClick = { onSelectChoice(ConflictResolutionChoice.ApplyBackup) }
            )
        } else if (conflict.supportsLegacyLinkOrSeparate) {
            conflict.candidateOptions.forEachIndexed { optIdx, opt ->
                val isSelected = (selectedChoice as? ConflictResolutionChoice.LinkToExisting)?.targetLocalSyncUuid == opt.localSyncUuid
                ConflictRadioOptionRow(
                    label = "Vincular ao registro existente (${opt.summaryDetails})",
                    selected = isSelected,
                    enabled = enabled,
                    testTag = "choice_link_existing_${conflict.conflictId}_$optIdx",
                    onClick = {
                        onSelectChoice(
                            ConflictResolutionChoice.LinkToExisting(
                                targetLocalSyncUuid = opt.localSyncUuid,
                                applyBackupFields = false
                            )
                        )
                    }
                )
            }
            ConflictRadioOptionRow(
                label = "Importar como lançamento separado",
                selected = selectedChoice is ConflictResolutionChoice.ImportAsSeparate,
                enabled = enabled,
                testTag = "choice_import_separate_${conflict.conflictId}",
                onClick = { onSelectChoice(ConflictResolutionChoice.ImportAsSeparate) }
            )
        }
    }
}

@Composable
private fun ConflictRadioOptionRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun conflictTypeLabelPtBr(type: BackupConflictType): String = when (type) {
    BackupConflictType.CONCURRENT_MODIFICATION -> "Edição Concorrente"
    BackupConflictType.ANCESTRY_UNPROVEN_OR_TRUNCATED -> "Ancestralidade Truncada"
    BackupConflictType.UNVERIFIED_LEGACY_REVISION -> "Revisão Legada"
    BackupConflictType.AMBIGUOUS_LEGACY_MATCH -> "Correspondência Legada"
    BackupConflictType.DELETE_VS_EDIT_CONFLICT -> "Exclusão vs Edição"
    BackupConflictType.DELETED_LOCALLY_VS_PRESENT_IN_BACKUP -> "Excluído Localmente"
    BackupConflictType.REMOTE_DELETION_CONFIRMATION -> "Exclusão no Backup"
}
