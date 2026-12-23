package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.database.BackupFormat
import com.example.database.FinanceViewModel
import com.example.ui.theme.LocalFinanceColors
import com.example.utils.CrashDiagnostics

@Composable
fun BackupManagementDialog(
    viewModel: FinanceViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current

    val isBackupBusy by viewModel.isBackupBusy.collectAsState()
    val lastBackupSummary by viewModel.lastBackupSummary.collectAsState()
    val expensesCount by viewModel.allExpensesCount.collectAsState()
    val incomesCount by viewModel.allIncomesCount.collectAsState()
    val categories by viewModel.categories.collectAsState()

    var selectedFormat by remember { mutableStateOf(BackupFormat.JSON) }
    var encryptWithPassword by remember { mutableStateOf(false) }
    var exportPassword by remember { mutableStateOf("") }
    var replaceExistingOnImport by remember { mutableStateOf(true) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var passwordPromptUri by remember { mutableStateOf<Uri?>(null) }
    var importPassword by remember { mutableStateOf("") }
    var feedbackBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val activeExportPassword = if (selectedFormat == BackupFormat.JSON && encryptWithPassword) {
        exportPassword.trim().ifBlank { null }
    } else null

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.exportDatabaseBackup(uri, BackupFormat.JSON, activeExportPassword) { result ->
                feedbackBanner = result.success to result.message
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val exportDbLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.exportDatabaseBackup(uri, BackupFormat.SQLITE_DB, null) { result ->
                feedbackBanner = result.success to result.message
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            if (replaceExistingOnImport) {
                pendingImportUri = uri
            } else {
                viewModel.importDatabaseBackup(uri, replaceExisting = false, password = null) { result ->
                    when {
                        result.requiresPassword -> passwordPromptUri = uri
                        result.requiresConflictResolution -> onDismiss()
                        else -> {
                            feedbackBanner = result.success to result.message
                            Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!isBackupBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 560.dp)
                .heightIn(max = 700.dp)
                .testTag("backup_management_dialog"),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, financeColors.cardBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Backup",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Guarde uma cópia dos seus dados",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(
                        onClick = { if (!isBackupBusy) onDismiss() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("close_backup_dialog_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Fechar janela de backup",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Local Room Status Banner
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(financeColors.incomeContainer)
                        .border(1.dp, financeColors.income.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = financeColors.income,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Dados salvos neste aparelho",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = financeColors.onIncomeContainer
                        )
                        Text(
                            text = "$expensesCount gastos • $incomesCount receitas • ${categories.size} categorias no aparelho",
                            style = MaterialTheme.typography.bodySmall,
                            color = financeColors.onIncomeContainer.copy(alpha = 0.88f)
                        )
                        if (!lastBackupSummary.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = lastBackupSummary ?: "",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = financeColors.income
                            )
                        }
                    }
                }

                feedbackBanner?.let { (ok, msg) ->
                    val bg = if (ok) financeColors.incomeContainer else financeColors.expenseContainer
                    val fg = if (ok) financeColors.onIncomeContainer else financeColors.onExpenseContainer
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(bg)
                            .padding(12.dp)
                    ) {
                        Text(text = msg, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = fg)
                    }
                }

                // --- EXPORT SECTION ---
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(financeColors.subtleSurface)
                        .border(1.dp, financeColors.cardBorder, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Salvar cópia",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BackupFormatOptionCard(
                            title = "JSON (.json)",
                            subtitle = "Recomendado",
                            selected = selectedFormat == BackupFormat.JSON,
                            onClick = { selectedFormat = BackupFormat.JSON },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("format_json_option")
                        )
                        BackupFormatOptionCard(
                            title = "SQLite (.db)",
                            subtitle = "Banco completo",
                            selected = selectedFormat == BackupFormat.SQLITE_DB,
                            onClick = { selectedFormat = BackupFormat.SQLITE_DB },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("format_db_option")
                        )
                    }

                    AnimatedVisibility(visible = selectedFormat == BackupFormat.JSON) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Proteger com senha",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                                Switch(
                                    checked = encryptWithPassword,
                                    onCheckedChange = { encryptWithPassword = it }
                                )
                            }

                            if (encryptWithPassword) {
                                OutlinedTextField(
                                    value = exportPassword,
                                    onValueChange = { exportPassword = it },
                                    label = { Text("Senha do backup (mín. 4 caracteres)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (selectedFormat == BackupFormat.JSON && encryptWithPassword && exportPassword.trim().length < 4) {
                                Toast.makeText(context, "Informe uma senha com pelo menos 4 caracteres.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val fileName = viewModel.suggestedBackupFileName(selectedFormat, encryptWithPassword)
                            try {
                                when (selectedFormat) {
                                    BackupFormat.JSON -> exportJsonLauncher.launch(fileName)
                                    BackupFormat.SQLITE_DB -> exportDbLauncher.launch(fileName)
                                }
                            } catch (e: Exception) {
                                CrashDiagnostics.recordNonFatal(context, "BackupManagementDialog.exportLauncher", e)
                                Toast.makeText(context, "Seletor de arquivos indisponível neste dispositivo. Use o botão 'Compartilhar Backup'.", Toast.LENGTH_LONG).show()
                            }
                        },
                        enabled = !isBackupBusy,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("export_backup_saf_btn")
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Salvar em uma pasta", fontWeight = FontWeight.Bold)
                    }

                    FilledTonalButton(
                        onClick = {
                            if (selectedFormat == BackupFormat.JSON && encryptWithPassword && exportPassword.trim().length < 4) {
                                Toast.makeText(context, "Informe uma senha com pelo menos 4 caracteres.", Toast.LENGTH_SHORT).show()
                                return@FilledTonalButton
                            }
                            viewModel.prepareShareableBackup(selectedFormat, activeExportPassword) { shareUri, res ->
                                if (res.success && shareUri != null) {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = selectedFormat.mimeType
                                        putExtra(Intent.EXTRA_STREAM, shareUri)
                                        putExtra(Intent.EXTRA_SUBJECT, "Backup Cadê Minha Grana (${selectedFormat.extension})")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    try {
                                        context.startActivity(
                                            Intent.createChooser(shareIntent, "Salvar backup no Google Drive ou outro app")
                                        )
                                    } catch (e: Exception) {
                                        CrashDiagnostics.recordNonFatal(context, "BackupManagementDialog.shareChooser", e)
                                        Toast.makeText(context, "Não foi possível abrir o menu de compartilhamento.", Toast.LENGTH_LONG).show()
                                    }
                                } else {
                                    feedbackBanner = false to res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        enabled = !isBackupBusy,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("share_backup_drive_btn")
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Compartilhar", fontWeight = FontWeight.SemiBold)
                    }
                }

                // --- IMPORT SECTION ---
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(financeColors.subtleSurface)
                        .border(1.dp, financeColors.cardBorder, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Restaurar",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "Substituir troca tudo pelo conteúdo do arquivo. Mesclar mantém o que já existe aqui e acrescenta o que falta.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = replaceExistingOnImport,
                            onClick = { replaceExistingOnImport = true },
                            label = { Text("Substituir atuais", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !replaceExistingOnImport,
                            onClick = { replaceExistingOnImport = false },
                            label = { Text("Mesclar sem perda", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            try {
                                importFileLauncher.launch(arrayOf("*/*"))
                            } catch (e: Exception) {
                                CrashDiagnostics.recordNonFatal(context, "BackupManagementDialog.importLauncher", e)
                                Toast.makeText(context, "Não foi possível abrir o gerenciador de arquivos deste dispositivo.", Toast.LENGTH_LONG).show()
                            }
                        },
                        enabled = !isBackupBusy,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("import_backup_saf_btn")
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Escolher arquivo", fontWeight = FontWeight.Bold)
                    }
                }

                if (isBackupBusy) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Processando banco de dados...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    pendingImportUri?.let { uriToRestore ->
        AlertDialog(
            onDismissRequest = { pendingImportUri = null },
            icon = { Icon(Icons.Filled.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Substituir os dados?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Os lançamentos e categorias atuais deste dispositivo serão substituídos pelos dados do backup selecionado. Deseja continuar?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targetUri = uriToRestore
                        pendingImportUri = null
                        viewModel.importDatabaseBackup(targetUri, replaceExisting = true, password = null) { result ->
                            if (result.requiresPassword) {
                                passwordPromptUri = targetUri
                            } else {
                                feedbackBanner = result.success to result.message
                                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_restore_backup_btn")
                ) {
                    Text("Restaurar", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportUri = null }) {
                    Text("Cancelar")
                }
            }
        )
    }

    passwordPromptUri?.let { encryptedUri ->
        AlertDialog(
            onDismissRequest = {
                passwordPromptUri = null
                importPassword = ""
            },
            icon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Backup Criptografado", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Digite a senha utilizada ao exportar este arquivo JSON (AES-256):")
                    OutlinedTextField(
                        value = importPassword,
                        onValueChange = { importPassword = it },
                        label = { Text("Senha do backup") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pwd = importPassword
                        viewModel.importDatabaseBackup(encryptedUri, replaceExisting = replaceExistingOnImport, password = pwd) { result ->
                            if (result.requiresConflictResolution) {
                                passwordPromptUri = null
                                importPassword = ""
                                onDismiss()
                            } else {
                                if (result.success) {
                                    passwordPromptUri = null
                                    importPassword = ""
                                }
                                feedbackBanner = result.success to result.message
                                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                ) {
                    Text("Desbloquear e Restaurar", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        passwordPromptUri = null
                        importPassword = ""
                    }
                ) {
                    Text("Cancelar")
                }
            }
        )
    }
}

@Composable
private fun BackupFormatOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface
            )
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else financeColors.cardBorder,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
