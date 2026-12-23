package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.database.FinanceViewModel
import com.example.database.GoogleDriveBackupState
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalIsDarkTheme
import com.example.utils.CrashDiagnostics

private enum class PendingDriveUserAction {
    CONNECT,
    BACKUP_NOW,
    RESTORE_REPLACE,
    RESTORE_MERGE
}

@Composable
fun GoogleDriveAutoBackupCard(
    viewModel: FinanceViewModel
) {
    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current

    val isConnected by viewModel.isDriveConnected.collectAsState()
    val connectedEmail by viewModel.driveConnectedEmail.collectAsState()
    val isAutoEnabled by viewModel.isDriveAutoBackupEnabled.collectAsState()
    val isOnChangeEnabled by viewModel.isDriveBackupOnChangeEnabled.collectAsState()
    val backupFrequency by viewModel.driveBackupFrequency.collectAsState()
    val isDriveSyncing by viewModel.isDriveSyncing.collectAsState()
    val lastDriveBackupInfo by viewModel.lastDriveBackupInfo.collectAsState()
    val driveStatusError by viewModel.driveStatusError.collectAsState()

    var pendingAction by remember { mutableStateOf<PendingDriveUserAction?>(null) }
    var isAuthorizing by remember { mutableStateOf(false) }
    var showRestoreConfirmDialog by remember { mutableStateOf(false) }
    var replaceExistingOnRestore by remember { mutableStateOf(true) }

    val authIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val actionToResume = pendingAction
        pendingAction = null
        viewModel.handleGoogleDriveAuthIntentResult(
            data = activityResult.data,
            onAuthorized = { token ->
                isAuthorizing = false
                when (actionToResume) {
                    PendingDriveUserAction.CONNECT, PendingDriveUserAction.BACKUP_NOW, null -> {
                        viewModel.completeDriveConnectionAndBackup(token) { _, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                    PendingDriveUserAction.RESTORE_REPLACE -> {
                        viewModel.restoreFromGoogleDriveWithToken(token, replaceExisting = true) { res ->
                            Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                        }
                    }
                    PendingDriveUserAction.RESTORE_MERGE -> {
                        viewModel.restoreFromGoogleDriveWithToken(token, replaceExisting = false) { res ->
                            Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
            onError = { message, isCancelled ->
                isAuthorizing = false
                if (!isCancelled) {
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("google_drive_auto_backup_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(com.example.ui.designsystem.GroupCornerRadius),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Card Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(androidx.compose.ui.graphics.Color(0xFF2F6FED), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when {
                                isDriveSyncing -> Icons.Filled.CloudSync
                                isConnected -> Icons.Filled.CloudDone
                                else -> Icons.Filled.CloudQueue
                            },
                            contentDescription = stringResource(R.string.drive_auto_backup_card_title),
                            tint = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.drive_auto_backup_card_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.drive_auto_backup_card_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (isDriveSyncing || isAuthorizing) {
                    Spacer(modifier = Modifier.width(8.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (!isConnected) {
                // Disconnected state: privacy info + Connect button
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(financeColors.subtleSurface)
                        .border(1.dp, financeColors.cardBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.drive_privacy_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 17.sp
                    )
                }

                if (!driveStatusError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(financeColors.expenseContainer)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = financeColors.expense,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = driveStatusError ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = financeColors.onExpenseContainer
                        )
                    }
                }

                Button(
                    onClick = {
                        isAuthorizing = true
                        viewModel.connectGoogleDrive(
                            onNeedsResolution = { pendingIntent ->
                                pendingAction = PendingDriveUserAction.CONNECT
                                try {
                                    authIntentLauncher.launch(
                                        IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                    )
                                } catch (e: Exception) {
                                    isAuthorizing = false
                                    pendingAction = null
                                    CrashDiagnostics.recordNonFatal(context, "GoogleDriveAutoBackupCard.connectLaunch", e)
                                    Toast.makeText(context, "Não foi possível abrir a janela de login do Google.", Toast.LENGTH_LONG).show()
                                }
                            },
                            onResult = { _, msg ->
                                isAuthorizing = false
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        )
                    },
                    enabled = !isAuthorizing && !isDriveSyncing,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("drive_connect_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudUpload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.drive_connect_button),
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                // Connected Account Banner
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(financeColors.subtleSurface)
                        .border(1.dp, financeColors.cardBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = financeColors.income,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = connectedEmail ?: stringResource(R.string.drive_connected_label),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.drive_folder_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    TextButton(
                        onClick = {
                            viewModel.disconnectGoogleDrive()
                            Toast.makeText(context, "Conta do Google Drive desconectada.", Toast.LENGTH_SHORT).show()
                        },
                        enabled = !isDriveSyncing,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("drive_disconnect_button")
                    ) {
                        Text(
                            text = stringResource(R.string.drive_disconnect_button),
                            color = financeColors.expense,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                    }
                }

                // Last Backup / Error Status Banner
                if (!driveStatusError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(financeColors.expenseContainer)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = financeColors.expense,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = driveStatusError ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = financeColors.onExpenseContainer
                        )
                    }
                } else if (!lastDriveBackupInfo.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(financeColors.incomeContainer)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudDone,
                            contentDescription = null,
                            tint = financeColors.income,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = lastDriveBackupInfo ?: "",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = financeColors.onIncomeContainer
                        )
                    }
                }

                HorizontalDivider(color = financeColors.cardBorder.copy(alpha = 0.7f))

                // Master Auto-Backup Toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.drive_auto_toggle_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.drive_auto_toggle_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = isAutoEnabled,
                        onCheckedChange = { viewModel.setDriveAutoBackupEnabled(it) },
                        modifier = Modifier.testTag("drive_auto_backup_switch")
                    )
                }

                // Frequency & On-Change Triggers
                AnimatedVisibility(visible = isAutoEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = isOnChangeEnabled,
                            onClick = { viewModel.setDriveBackupOnChangeEnabled(!isOnChangeEnabled) },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isOnChangeEnabled) Icons.Filled.Check else Icons.Filled.Schedule,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = "${stringResource(R.string.drive_on_change_label)} (automático após salvar)",
                                    fontSize = 12.sp
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("drive_on_change_chip")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = backupFrequency == GoogleDriveBackupState.FREQ_DAILY,
                                onClick = { viewModel.setDriveBackupFrequency(GoogleDriveBackupState.FREQ_DAILY) },
                                leadingIcon = if (backupFrequency == GoogleDriveBackupState.FREQ_DAILY) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null,
                                label = { Text(stringResource(R.string.drive_freq_daily_label), fontSize = 12.sp) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("drive_freq_daily_chip")
                            )
                            FilterChip(
                                selected = backupFrequency == GoogleDriveBackupState.FREQ_WEEKLY,
                                onClick = { viewModel.setDriveBackupFrequency(GoogleDriveBackupState.FREQ_WEEKLY) },
                                leadingIcon = if (backupFrequency == GoogleDriveBackupState.FREQ_WEEKLY) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null,
                                label = { Text(stringResource(R.string.drive_freq_weekly_label), fontSize = 12.sp) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("drive_freq_weekly_chip")
                            )
                        }
                    }
                }

                // Manual Action Buttons: Backup Now & Restore from Drive
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.backupNowToGoogleDrive(
                                onNeedsResolution = { pendingIntent ->
                                    pendingAction = PendingDriveUserAction.BACKUP_NOW
                                    try {
                                        authIntentLauncher.launch(
                                            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                        )
                                    } catch (e: Exception) {
                                        pendingAction = null
                                        CrashDiagnostics.recordNonFatal(context, "GoogleDriveAutoBackupCard.backupLaunch", e)
                                        Toast.makeText(context, "Não foi possível solicitar autorização do Google Drive.", Toast.LENGTH_LONG).show()
                                    }
                                },
                                onResult = { res ->
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                            )
                        },
                        enabled = !isDriveSyncing && !isAuthorizing,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("drive_backup_now_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudUpload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.drive_backup_now_button),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = { showRestoreConfirmDialog = true },
                        enabled = !isDriveSyncing && !isAuthorizing,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("drive_restore_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.drive_restore_button),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }

    if (showRestoreConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirmDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Filled.CloudDownload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.drive_restore_dialog_title),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text = stringResource(R.string.drive_restore_dialog_message))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = replaceExistingOnRestore,
                            onClick = { replaceExistingOnRestore = true },
                            label = { Text(stringResource(R.string.drive_restore_replace_option), fontSize = 12.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = !replaceExistingOnRestore,
                            onClick = { replaceExistingOnRestore = false },
                            label = { Text(stringResource(R.string.drive_restore_merge_option), fontSize = 12.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val shouldReplace = replaceExistingOnRestore
                        showRestoreConfirmDialog = false
                        viewModel.restoreFromGoogleDrive(
                            replaceExisting = shouldReplace,
                            onNeedsResolution = { pendingIntent ->
                                pendingAction = if (shouldReplace) {
                                    PendingDriveUserAction.RESTORE_REPLACE
                                } else {
                                    PendingDriveUserAction.RESTORE_MERGE
                                }
                                try {
                                    authIntentLauncher.launch(
                                        IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                    )
                                } catch (e: Exception) {
                                    pendingAction = null
                                    CrashDiagnostics.recordNonFatal(context, "GoogleDriveAutoBackupCard.restoreLaunch", e)
                                    Toast.makeText(context, "Não foi possível abrir autorização do Google Drive.", Toast.LENGTH_LONG).show()
                                }
                            },
                            onResult = { res ->
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("drive_confirm_restore_button")
                ) {
                    Text(
                        text = stringResource(R.string.drive_restore_confirm_button),
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRestoreConfirmDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.drive_cancel_button))
                }
            }
        )
    }
}
