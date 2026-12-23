package com.example.ui.settings

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.NubankPendingReviewDialog
import com.example.database.CreditCard
import com.example.database.CsvImportAnalysis
import com.example.database.Expense
import com.example.database.FinanceViewModel
import com.example.database.Income
import com.example.database.PaymentMethodConfig
import com.example.database.RecurringRuleKind
import com.example.database.RecurringRuleOverview
import com.example.database.UpdateResult
import com.example.database.effectiveCents
import com.example.domain.MoneyFormatter
import com.example.security.AppSecurityManager
import com.example.syncAllStoredReminders
import com.example.ui.components.BackupManagementDialog
import com.example.ui.components.BackupMergeConflictDialog
import com.example.ui.components.CsvDuplicateReviewDialog
import com.example.ui.components.DiagnosticsSettingsCard
import com.example.ui.components.GoogleDriveAutoBackupCard
import com.example.ui.components.UnassignedCreditExpensesReviewDialog
import com.example.ui.components.parseCategoryColor
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.DarkMode
import com.example.ui.designsystem.DisclosureChevron
import com.example.ui.designsystem.GroupCornerRadius
import com.example.ui.designsystem.InsetDivider
import com.example.ui.designsystem.ScrollToTopEffect
import com.example.ui.designsystem.SectionCard
import com.example.ui.designsystem.screenContentPadding
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalValuesHidden
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: FinanceViewModel,
    onOpenCategoryManager: () -> Unit,
    onEditExpense: (Expense) -> Unit = {},
    onEditIncome: (Income) -> Unit = {}
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val coroutineScope = rememberCoroutineScope()
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current

    val creditCards by viewModel.creditCards.collectAsState()
    val defaultCardId by viewModel.defaultCreditCardId.collectAsState()
    val unassignedCreditExpenses by viewModel.unassignedCreditExpenses.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val paymentMethods by viewModel.paymentMethods.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val reminders by viewModel.allReminders.collectAsState()
    val recurringRules by viewModel.recurringRules.collectAsState()
    val activeRecurringRules by viewModel.activeRecurringRules.collectAsState()
    val pausedRecurringRules by viewModel.pausedRecurringRules.collectAsState()
    val appLockEnabled by viewModel.appLockEnabled.collectAsState()
    val hideInRecents by viewModel.hideInRecentsEnabled.collectAsState()
    val hasCustomPin by viewModel.hasCustomPin.collectAsState()
    val pendingBackupMergePlan by viewModel.pendingBackupMergePlan.collectAsState()
    val isBackupBusy by viewModel.isBackupBusy.collectAsState()

    var showCardDialog by remember { mutableStateOf(false) }
    var editingCard by remember { mutableStateOf<CreditCard?>(null) }
    var showPaymentMethodsDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showUnassignedCardsReview by remember { mutableStateOf(false) }
    var showNubankReviewDialog by remember { mutableStateOf(false) }
    var pendingCsvAnalysis by remember { mutableStateOf<CsvImportAnalysis?>(null) }
    var selectedRuleDetailKey by remember { mutableStateOf<Pair<RecurringRuleKind, Long>?>(null) }
    var rulePendingPause by remember { mutableStateOf<RecurringRuleOverview?>(null) }
    var rulePendingResume by remember { mutableStateOf<RecurringRuleOverview?>(null) }
    var rulePendingDelete by remember { mutableStateOf<RecurringRuleOverview?>(null) }
    var recurringFeedbackMessage by remember { mutableStateOf<String?>(null) }
    var paymentPreferenceRevision by remember { mutableIntStateOf(0) }

    val exportFullCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            viewModel.exportCsvToUri(uri, onlyCurrentMonth = false) { _, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.analyzeCsvFromUri(uri) { analysis, errorMsg ->
                if (analysis == null) {
                    Toast.makeText(context, errorMsg ?: "Nenhum registro válido encontrado no CSV.", Toast.LENGTH_LONG).show()
                } else if (analysis.hasDuplicates) {
                    pendingCsvAnalysis = analysis
                } else {
                    viewModel.commitCsvAnalysis(analysis, importDuplicates = false) { _, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.loadConfigurationPanels()
    }

    var cardPendingDelete by remember { mutableStateOf<CreditCard?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ScrollToTopEffect(listState)
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("configurations_lazy_column"),
        contentPadding = screenContentPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "settings_header") {
            Box(Modifier.fillMaxWidth().height(48.dp).padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
                Text(
                    text = "Ajustes",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // 1. CARTÕES DE CRÉDITO
        item(key = "settings_credit_cards") {
            SectionCard(
                collapsible = true,
                title = "Cartões",
                subtitle = when (creditCards.size) { 0 -> "Nenhum cadastrado"; 1 -> "1 cadastrado"; else -> "${creditCards.size} cadastrados" },
                icon = Icons.Filled.CreditCard,
                iconColor = Color(0xFF2F6FED),
                actionLabel = "Novo",
                onActionClick = {
                    editingCard = null
                    showCardDialog = true
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    creditCards.forEach { card ->
                        val isDefault = defaultCardId == card.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 40.dp, height = 28.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(parseCategoryColor(card.color)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CreditCard,
                                        contentDescription = null,
                                        tint = androidx.compose.ui.graphics.Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isDefault) "${card.name} · padrão" else card.name,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    val metaParts = buildList {
                                        card.closingDay?.let { add("Fecha dia $it") }
                                        card.dueDay?.let { add("Vence dia $it") }
                                        card.creditLimitCents?.let { add("Limite ${MoneyFormatter.formatCents(it, hidden)}") }
                                    }
                                    Text(
                                        text = if (metaParts.isNotEmpty()) metaParts.joinToString(" · ") else "Compras entram no mês seguinte",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { viewModel.setDefaultCreditCard(if (isDefault) null else card.id) },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isDefault) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                        contentDescription = "Definir cartão padrão",
                                        tint = if (isDefault) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingCard = card
                                        showCardDialog = true
                                    },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(Icons.Filled.Edit, contentDescription = "Editar cartão", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = { cardPendingDelete = card },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Excluir cartão", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    if (unassignedCreditExpenses.isNotEmpty() && creditCards.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { showUnassignedCardsReview = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("review_unassigned_cards_btn")
                        ) {
                            Text(
                                text = if (unassignedCreditExpenses.size == 1) "Revisar 1 compra sem cartão" else "Revisar ${unassignedCreditExpenses.size} compras sem cartão",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // INTEGRAÇÃO NUBANK (LOTE 0.4.0 + LOTE 0.4.4)
        item(key = "settings_nubank_integration") {
            val lifecycleOwner = LocalLifecycleOwner.current
            var nubankEnabled by remember { mutableStateOf(viewModel.isNubankIntegrationEnabled()) }
            var nubankRules by remember { mutableStateOf(com.example.nubank.NubankKeywordFilter.load(context)) }
            var showNubankFilter by remember { mutableStateOf(false) }
            var isPermissionGranted by remember { mutableStateOf(viewModel.isNotificationAccessGranted()) }
            var ownAlertsEnabled by remember { mutableStateOf(viewModel.isNubankOwnAlertsEnabled()) }
            var hasOwnNotifPermission by remember { mutableStateOf(viewModel.hasPostNotificationsPermission()) }
            var hasAskedPostNotif by remember { mutableStateOf(viewModel.hasAskedPostNotificationsPermission()) }
            var showOwnAlertsRationale by remember { mutableStateOf(false) }

            val postNotifPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                viewModel.markPostNotificationsPermissionAsked()
                hasAskedPostNotif = true
                hasOwnNotifPermission = granted || viewModel.hasPostNotificationsPermission()
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        isPermissionGranted = viewModel.isNotificationAccessGranted()
                        hasOwnNotifPermission = viewModel.hasPostNotificationsPermission()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val nubankPendingList by viewModel.nubankPendingList.collectAsState()
            val nubankQueueIntegrity by viewModel.nubankQueueIntegrityState.collectAsState()
            val activePendingCount = remember(nubankPendingList) {
                nubankPendingList.count { !it.isConfirmed && !it.isDiscarded }
            }

            SectionCard(
                collapsible = true,
                title = "Nubank",
                subtitle = if (nubankEnabled) "Captura de compras ligada" else "Captura de compras desligada",
                icon = Icons.Filled.NotificationsActive,
                iconColor = Color(0xFF820AD1)
            ) {
                if (nubankQueueIntegrity is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_nubank_recovery_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Falha ao ler fila criptografada de pendências",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "O arquivo original foi preservado intacto e nenhum item pendente foi descartado.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            TextButton(
                                onClick = { viewModel.retryNubankQueueRecovery() },
                                modifier = Modifier.testTag("settings_nubank_retry_recovery_btn")
                            ) {
                                Text(
                                    text = "Tentar recuperar",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    InsetDivider(0.dp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ler notificações do Nubank",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (nubankEnabled) "Só do app oficial do Nubank" else "Desativada",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = nubankEnabled,
                        onCheckedChange = { checked ->
                            nubankEnabled = checked
                            viewModel.setNubankIntegrationEnabled(checked)
                        },
                        modifier = Modifier.testTag("nubank_integration_switch")
                    )
                }

                InsetDivider(0.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Acesso às notificações",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = if (isPermissionGranted) "Permitido no Android" else "Falta permitir no Android",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isPermissionGranted) financeColors.income else financeColors.warning
                        )
                    }

                    if (!isPermissionGranted) {
                        Button(
                            onClick = {
                                try {
                                    context.startActivity(viewModel.getNubankSettingsIntent())
                                } catch (_: Exception) {
                                    Toast.makeText(context, "Abra as Configurações do Android > Acesso a notificações.", Toast.LENGTH_LONG).show()
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            modifier = Modifier.testTag("open_notification_access_btn")
                        ) {
                            Text("Autorizar", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                if (nubankEnabled) {
                    InsetDivider(0.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { showNubankFilter = true }
                            .testTag("open_nubank_filter_btn"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Filtro por palavras", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = when {
                                    !nubankRules.enabled -> "Desligado. Captura todos os avisos com valor"
                                    nubankRules.captureWords.isEmpty() -> "Captura todos, menos os ignorados"
                                    else -> "Só com: " + nubankRules.captureWords.joinToString(", ")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        DisclosureChevron()
                    }
                    if (showNubankFilter) {
                        NubankFilterSheet(
                            rules = nubankRules,
                            onChange = {
                                nubankRules = it
                                com.example.nubank.NubankKeywordFilter.save(context, it)
                            },
                            onDismiss = { showNubankFilter = false }
                        )
                    }
                }

                InsetDivider(0.dp)

                // AVISOS PRÓPRIOS DE COMPRAS PENDENTES (LOTE 0.4.4)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Avisos de compras pendentes",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val ownAlertsSubtitle = when {
                            !ownAlertsEnabled -> "Desligado. A captura continua funcionando"
                            hasOwnNotifPermission -> "Avisa quando uma compra espera revisão"
                            else -> "Falta permitir avisos no Android"
                        }
                        Text(
                            text = ownAlertsSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ownAlertsEnabled && !hasOwnNotifPermission) {
                                financeColors.warning
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Switch(
                        checked = ownAlertsEnabled,
                        onCheckedChange = { checked ->
                            ownAlertsEnabled = checked
                            viewModel.setNubankOwnAlertsEnabled(checked)
                            if (checked &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !hasOwnNotifPermission &&
                                !hasAskedPostNotif
                            ) {
                                showOwnAlertsRationale = true
                            }
                        },
                        modifier = Modifier.testTag("nubank_own_alerts_switch")
                    )
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Avisos do app no Android",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (hasOwnNotifPermission) {
                                    "Permitidos"
                                } else {
                                    "Não permitidos. A captura continua ativa"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasOwnNotifPermission) financeColors.income else financeColors.warning
                            )
                        }

                        if (!hasOwnNotifPermission) {
                            OutlinedButton(
                                onClick = {
                                    if (!hasAskedPostNotif) {
                                        showOwnAlertsRationale = true
                                    } else {
                                        try {
                                            context.startActivity(viewModel.getAppNotificationSettingsIntent())
                                        } catch (_: Exception) {
                                            Toast.makeText(
                                                context,
                                                "Abra Ajustes do Android > Apps > Cadê Minha Grana? > Notificações.",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.testTag("nubank_own_alerts_permission_btn")
                            ) {
                                Text(
                                    text = if (!hasAskedPostNotif) "Permitir" else "Configurações",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Canal: Compras aguardando revisão (gerenciável nos Ajustes do Android)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                try {
                                    context.startActivity(viewModel.getAppNotificationSettingsIntent())
                                } catch (_: Exception) {
                                    Toast.makeText(
                                        context,
                                        "Abra Ajustes do Android > Apps > Cadê Minha Grana? > Notificações.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            },
                            modifier = Modifier.testTag("nubank_own_alerts_permission_btn")
                        ) {
                            Text("Configurar", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                if (showOwnAlertsRationale) {
                    AlertDialog(
                        onDismissRequest = { showOwnAlertsRationale = false },
                        title = { Text("Avisos de compras pendentes", fontWeight = FontWeight.Bold) },
                        text = {
                            Text(
                                "O Cadê Minha Grana? precisa da permissão de notificações do Android para exibir avisos próprios quando uma compra do Nubank aguardar revisão.\n\nEssa permissão é separada do acesso às notificações do Nubank: mesmo que você recuse, a captura para a fila continua funcionando normalmente."
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showOwnAlertsRationale = false
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        postNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                modifier = Modifier.testTag("confirm_own_alerts_rationale_btn")
                            ) {
                                Text("Continuar")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    showOwnAlertsRationale = false
                                    viewModel.markPostNotificationsPermissionAsked()
                                    hasAskedPostNotif = true
                                }
                            ) {
                                Text("Agora não")
                            }
                        }
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Nada é lançado sozinho. As compras ficam numa fila protegida no aparelho até você confirmar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                if (activePendingCount > 0) {
                    Button(
                        onClick = { showNubankReviewDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_nubank_queue_btn")
                    ) {
                        Icon(imageVector = Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (activePendingCount == 1) "Revisar 1 pendência" else "Revisar $activePendingCount pendências", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 2. CATEGORIAS & 3. FORMAS DE PAGAMENTO
        item(key = "settings_categories_and_methods") {
            SectionCard(
                collapsible = true,
                title = "Categorias e pagamentos",
                subtitle = "Organize seus lançamentos",
                icon = Icons.Filled.Category,
                iconColor = Color(0xFFD9730D)
            ) {
                SettingsActionTile(
                    icon = Icons.Filled.Category,
                    title = "Categorias",
                    subtitle = "${categories.size} cadastradas",
                    onClick = onOpenCategoryManager,
                    testTag = "open_category_manager_btn"
                )
                SettingsActionTile(
                    icon = Icons.Filled.Payments,
                    title = "Formas de pagamento",
                    subtitle = "${paymentMethods.count { it.isEnabled }} ativas",
                    onClick = { showPaymentMethodsDialog = true },
                    testTag = "open_payment_methods_btn"
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text("Padrão e favoritas", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                paymentMethods.filter { it.isEnabled }.forEach { method ->
                    val favorite = remember(paymentPreferenceRevision, method.code) { com.example.PaymentMethodPreferences.favorites(context).contains(method.code) }
                    val isDefault = remember(paymentPreferenceRevision, method.code) { com.example.PaymentMethodPreferences.defaultMethod(context) == method.code }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(method.label, style = MaterialTheme.typography.bodyLarge)
                            if (isDefault) Text("Já vem escolhida em novos gastos", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(onClick = { com.example.PaymentMethodPreferences.setDefaultMethod(context, method.code); paymentPreferenceRevision++ }) { Text(if (isDefault) "Padrão" else "Definir padrão") }
                        IconButton(onClick = { com.example.PaymentMethodPreferences.setFavorite(context, method.code, !favorite); paymentPreferenceRevision++ }) {
                            Icon(if (favorite) Icons.Filled.Star else Icons.Outlined.StarBorder, contentDescription = if (favorite) "Remover favorito" else "Favoritar forma de pagamento", tint = if (favorite) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

            }
        }

        // 4. PREFERÊNCIAS & 5. APARÊNCIA
        item(key = "settings_appearance_preferences") {
            SectionCard(
                collapsible = true,
                title = "Aparência",
                subtitle = when (themeMode) { "LIGHT" -> "Tema claro"; "DARK" -> "Tema escuro"; else -> "Igual ao sistema" },
                icon = Icons.Filled.DarkMode,
                iconColor = Color(0xFF48484F)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val modes = listOf("SYSTEM" to "Sistema", "LIGHT" to "Claro", "DARK" to "Escuro")
                    modes.forEachIndexed { idx, (code, label) ->
                        SegmentedButton(
                            selected = themeMode == code,
                            onClick = { viewModel.setThemeMode(code) },
                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size)
                        ) {
                            Text(label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ocultar valores", style = MaterialTheme.typography.bodyLarge)
                        Text("Mostra R$ ••••• no lugar dos números", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = hidden,
                        onCheckedChange = { viewModel.toggleValuesHidden() }
                    )
                }
            }
        }

        // 5. GESTÃO DE RECORRÊNCIAS (Non-colliding key preserved for LazyColumn tests)
        item(key = "settings_recurring_overview") {
            val openRuleEdit: (RecurringRuleOverview) -> Unit = { rule ->
                when (rule.kind) {
                    RecurringRuleKind.EXPENSE -> {
                        val target = rule.templateExpense ?: rule.masterExpense
                        if (target != null) {
                            onEditExpense(target)
                        } else {
                            recurringFeedbackMessage = "Não foi possível carregar os dados desta regra."
                        }
                    }
                    RecurringRuleKind.INCOME -> {
                        val target = rule.templateIncome ?: rule.masterIncome
                        if (target != null) {
                            onEditIncome(target)
                        } else {
                            recurringFeedbackMessage = "Não foi possível carregar os dados desta regra."
                        }
                    }
                }
            }

            RecurringManagementSectionCard(
                activeRules = activeRecurringRules,
                pausedRules = pausedRecurringRules,
                feedbackMessage = recurringFeedbackMessage,
                onDismissFeedback = { recurringFeedbackMessage = null },
                onOpenDetails = { rule ->
                    selectedRuleDetailKey = rule.kind to rule.masterId
                },
                onEditRule = openRuleEdit,
                onRequestPause = { rulePendingPause = it },
                onRequestResume = { rulePendingResume = it },
                onRequestDelete = { rulePendingDelete = it }
            )
        }

        // 6. NOTIFICAÇÕES
        item(key = "settings_notifications") {
            SectionCard(
                collapsible = true,
                title = "Lembretes",
                subtitle = when (val n = reminders.count { it.isEnabled }) { 0 -> "Nenhum ativo"; 1 -> "1 ativo"; else -> "$n ativos" },
                icon = Icons.Filled.Alarm,
                iconColor = Color(0xFFD33447)
            ) {
                FilledTonalButton(
                    onClick = {
                        coroutineScope.launch(Dispatchers.IO) {
                            syncAllStoredReminders(context)
                        }
                        Toast.makeText(context, "Lembretes reagendados", Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Reagendar lembretes", fontWeight = FontWeight.Bold)
                }
            }
        }

        // 7. BACKUP E RESTAURAÇÃO + GOOGLE DRIVE
        item(key = "settings_backup_local") {
            SectionCard(
                collapsible = true,
                title = "Backup neste aparelho",
                subtitle = "Salvar ou restaurar um arquivo",
                icon = Icons.Filled.Storage,
                iconColor = Color(0xFF0B7F55)
            ) {
                SettingsActionTile(
                    icon = Icons.Filled.Storage,
                    title = "Abrir backup",
                    subtitle = "Com senha opcional",
                    onClick = { showBackupDialog = true },
                    testTag = "open_backup_dialog_btn"
                )
            }
        }

        item(key = "settings_google_drive") {
            GoogleDriveAutoBackupCard(viewModel = viewModel)
        }

        // 8. EXPORTAÇÃO DE DADOS (CSV, PDF & PNG)
        item(key = "settings_data_export") {
            SectionCard(
                collapsible = true,
                title = "Exportar e importar",
                subtitle = "Planilha CSV, PDF e imagem",
                icon = Icons.Filled.Download,
                iconColor = Color(0xFF0B8F87)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { exportFullCsvLauncher.launch("cade_minha_grana_historico_completo.csv") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Exportar CSV", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = { importCsvLauncher.launch(arrayOf("text/*", "*/*")) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Importar CSV", style = MaterialTheme.typography.labelLarge)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = {
                            viewModel.preparePdfFinancialReport(annual = false) { uri, title ->
                                if (uri != null) {
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/pdf"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, title)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, title))
                                } else {
                                    Toast.makeText(context, title, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Relatório PDF", style = MaterialTheme.typography.labelLarge)
                    }

                    FilledTonalButton(
                        onClick = {
                            viewModel.preparePngFinancialReport(annual = false) { uri, title ->
                                if (uri != null) {
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "image/png"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, title)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, title))
                                } else {
                                    Toast.makeText(context, title, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_export_png_btn")
                    ) {
                        Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Relatório PNG", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // 9. SEGURANÇA E PRIVACIDADE
        item(key = "settings_security") {
            SectionCard(
                collapsible = true,
                title = "Segurança",
                subtitle = if (appLockEnabled) "App bloqueado ao abrir" else "Bloqueio desligado",
                icon = Icons.Filled.Lock,
                iconColor = Color(0xFF5A3EDC)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bloquear ao abrir", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (hasCustomPin) "Com PIN ou biometria"
                            else "Com a senha do aparelho ou um PIN",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = appLockEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !hasCustomPin && !AppSecurityManager.isDeviceCredentialAvailable(context)) {
                                showPinDialog = true
                            } else {
                                viewModel.setAppLockEnabled(enabled)
                            }
                        }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showPinDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (hasCustomPin) "Alterar PIN" else "Definir PIN", style = MaterialTheme.typography.labelLarge)
                    }
                    if (hasCustomPin) {
                        TextButton(onClick = { viewModel.clearCustomSecurityPin() }) {
                            Text("Remover PIN", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ocultar nos apps recentes", style = MaterialTheme.typography.bodyLarge)
                        Text("Também impede capturas de tela", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = hideInRecents,
                        onCheckedChange = { viewModel.setHideInRecents(activity, it) }
                    )
                }
            }
        }

        // 10. ÁREA SECUNDÁRIA: DIAGNÓSTICOS TÉCNICOS & CRÉDITOS
        item(key = "settings_secondary_header") {
            Text(
                text = "Sobre",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 16.dp, start = 6.dp)
            )
        }

        item(key = "settings_diagnostics_card") {
            DiagnosticsSettingsCard()
        }

        item(key = "settings_about_credits") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(GroupCornerRadius),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Cadê Minha Grana? ${com.example.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Idealizado e desenvolvido por Brunno Petty (brunninhopetty@gmail.com)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Seus dados ficam neste aparelho.",
                        style = MaterialTheme.typography.labelSmall,
                        color = financeColors.textMuted
                    )
                    Text(
                        text = "Backups podem ser protegidos com senha (AES-256).",
                        style = MaterialTheme.typography.labelSmall,
                        color = financeColors.textMuted
                    )
                }
            }
        }
    }

    cardPendingDelete?.let { card ->
        AlertDialog(
            onDismissRequest = { cardPendingDelete = null },
            title = { Text("Excluir cartão?") },
            text = { Text("“${card.name}” sai da lista de cartões. As compras já lançadas continuam no extrato.") },
            confirmButton = {
                com.example.ui.transactions.DestructiveButton("Excluir") {
                    viewModel.deleteCreditCard(card.id)
                    cardPendingDelete = null
                }
            },
            dismissButton = { TextButton(onClick = { cardPendingDelete = null }) { Text("Cancelar") } }
        )
    }

    if (showCardDialog) {
        CreditCardEditorDialog(
            editingCard = editingCard,
            onDismiss = { showCardDialog = false },
            onSave = { name, color, closingDay, dueDay, limitCents ->
                val current = editingCard
                if (current == null) {
                    viewModel.addCreditCard(name, color, closingDay, dueDay, limitCents)
                } else {
                    viewModel.updateCreditCard(
                        current.copy(
                            name = name,
                            color = color,
                            closingDay = closingDay,
                            dueDay = dueDay,
                            creditLimitCents = limitCents
                        )
                    )
                }
                showCardDialog = false
            }
        )
    }

    if (showPaymentMethodsDialog) {
        PaymentMethodsManagerDialog(
            paymentMethods = paymentMethods,
            onToggleEnabled = { viewModel.savePaymentMethodConfig(it) },
            onAddCustom = { label, icon ->
                viewModel.savePaymentMethodConfig(
                    PaymentMethodConfig(
                        code = buildCustomPaymentCode(label),
                        label = label,
                        icon = icon,
                        isEnabled = true
                    )
                )
            },
            onDeleteCustom = { viewModel.deletePaymentMethodConfig(it) },
            onDismiss = { showPaymentMethodsDialog = false }
        )
    }

    if (showBackupDialog) {
        BackupManagementDialog(
            viewModel = viewModel,
            onDismiss = { showBackupDialog = false }
        )
    }

    if (showPinDialog) {
        SecurityPinSetupDialog(
            onDismiss = { showPinDialog = false },
            onSavePin = { pin -> viewModel.saveCustomSecurityPin(pin) }
        )
    }

    if (showUnassignedCardsReview) {
        UnassignedCreditExpensesReviewDialog(
            unassignedExpenses = unassignedCreditExpenses,
            creditCards = creditCards,
            hidden = hidden,
            onAssignCard = { expId, card -> viewModel.assignCardToSingleExpense(expId, card) },
            onDismiss = { showUnassignedCardsReview = false }
        )
    }

    if (showNubankReviewDialog) {
        val pendingList by viewModel.nubankPendingList.collectAsState()
        val queueIntegrity by viewModel.nubankQueueIntegrityState.collectAsState()
        val expenseCategories = remember(categories) { categories.filter { it.type == "expense" } }
        NubankPendingReviewDialog(
            pendingList = pendingList,
            integrityState = queueIntegrity,
            expenseCategories = expenseCategories,
            suggestCategoryForDescription = { desc -> viewModel.suggestCategoryForDescription(desc) },
            onRetryRecovery = { viewModel.retryNubankQueueRecovery() },
            onConfirmWithOptions = { item, options ->
                viewModel.confirmNubankMovement(
                    pendingItem = item,
                    customCents = options.customCents,
                    customDescription = options.customDescription,
                    customInvoiceName = options.customInvoiceName,
                    customPaymentMethod = options.customPaymentMethod,
                    categoryId = options.categoryId,
                    isInstallment = options.isInstallment,
                    totalInstallments = options.totalInstallments,
                    installmentTotalMode = options.installmentTotalMode
                ) { success ->
                    if (success) {
                        Toast.makeText(context, "Movimentação adicionada com sucesso!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Não foi possível atualizar a fila criptografada.", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDiscard = { item ->
                viewModel.discardNubankMovement(item)
            },
            onDismiss = { showNubankReviewDialog = false }
        )
    }

    pendingCsvAnalysis?.let { analysis ->
        CsvDuplicateReviewDialog(
            analysis = analysis,
            onIgnoreDuplicates = {
                viewModel.commitCsvAnalysis(analysis, importDuplicates = false) { _, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
                pendingCsvAnalysis = null
            },
            onImportWithSelection = { importAll, selectedRows ->
                viewModel.commitCsvAnalysis(
                    analysis = analysis,
                    importDuplicates = importAll,
                    selectedDuplicateRowNumbers = selectedRows
                ) { _, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
                pendingCsvAnalysis = null
            },
            onDismiss = { pendingCsvAnalysis = null }
        )
    }

    pendingBackupMergePlan?.let { mergePlan ->
        BackupMergeConflictDialog(
            plan = mergePlan,
            isBusy = isBackupBusy,
            onConfirmMerge = { resolutions ->
                viewModel.confirmPendingBackupMerge(resolutions) { res ->
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                }
            },
            onCancel = { viewModel.cancelPendingBackupMerge() }
        )
    }

    selectedRuleDetailKey?.let { key ->
        val liveRule = recurringRules.firstOrNull { it.kind == key.first && it.masterId == key.second }
        if (liveRule != null) {
            RecurringRuleDetailsDialog(
                rule = liveRule,
                onEditRule = {
                    when (liveRule.kind) {
                        RecurringRuleKind.EXPENSE -> {
                            val target = liveRule.templateExpense ?: liveRule.masterExpense
                            if (target != null) onEditExpense(target)
                        }
                        RecurringRuleKind.INCOME -> {
                            val target = liveRule.templateIncome ?: liveRule.masterIncome
                            if (target != null) onEditIncome(target)
                        }
                    }
                },
                onTogglePause = {
                    if (liveRule.status == com.example.database.RecurrenceRuleStatus.PAUSED) {
                        rulePendingResume = liveRule
                    } else {
                        rulePendingPause = liveRule
                    }
                },
                onDeleteRule = {
                    rulePendingDelete = liveRule
                },
                onSelectOccurrence = { occ ->
                    coroutineScope.launch(Dispatchers.IO) {
                        when (liveRule.kind) {
                            RecurringRuleKind.EXPENSE -> {
                                val exp = viewModel.getExpenseVersioned(occ.entityId)?.data
                                withContext(Dispatchers.Main) {
                                    if (exp != null) onEditExpense(exp)
                                    else recurringFeedbackMessage = "Ocorrência não encontrada no banco."
                                }
                            }
                            RecurringRuleKind.INCOME -> {
                                val inc = viewModel.getIncomeVersioned(occ.entityId)?.data
                                withContext(Dispatchers.Main) {
                                    if (inc != null) onEditIncome(inc)
                                    else recurringFeedbackMessage = "Ocorrência não encontrada no banco."
                                }
                            }
                        }
                    }
                },
                onDismiss = { selectedRuleDetailKey = null }
            )
        }
    }

    rulePendingPause?.let { targetRule ->
        RecurringPauseConfirmDialog(
            rule = targetRule,
            onConfirm = {
                rulePendingPause = null
                viewModel.pauseRecurringRule(targetRule) { res ->
                    recurringFeedbackMessage = when (res) {
                        is UpdateResult.Success -> "Regra \"${targetRule.description}\" pausada. O histórico foi preservado."
                        is UpdateResult.ConcurrencyConflict -> "Os dados da regra foram alterados em outra operação. A lista foi atualizada; tente novamente."
                        is UpdateResult.ValidationError -> res.reason
                        is UpdateResult.EntityNotFound -> "A regra não foi encontrada no banco."
                    }
                }
            },
            onDismiss = { rulePendingPause = null }
        )
    }

    rulePendingResume?.let { targetRule ->
        RecurringResumeConfirmDialog(
            rule = targetRule,
            onConfirm = {
                rulePendingResume = null
                viewModel.resumeRecurringRule(targetRule) { res ->
                    recurringFeedbackMessage = when (res) {
                        is UpdateResult.Success -> "Regra \"${targetRule.description}\" reativada a partir do próximo ciclo, sem gerar meses retroativos."
                        is UpdateResult.ConcurrencyConflict -> "Os dados da regra foram alterados em outra operação. A lista foi atualizada; tente novamente."
                        is UpdateResult.ValidationError -> res.reason
                        is UpdateResult.EntityNotFound -> "A regra não foi encontrada no banco."
                    }
                }
            },
            onDismiss = { rulePendingResume = null }
        )
    }

    rulePendingDelete?.let { targetRule ->
        RecurringDeleteRuleConfirmDialog(
            rule = targetRule,
            onConfirm = {
                rulePendingDelete = null
                viewModel.deleteRecurringRule(targetRule) { res ->
                    if (res is UpdateResult.Success && selectedRuleDetailKey == (targetRule.kind to targetRule.masterId)) {
                        selectedRuleDetailKey = null
                    }
                    recurringFeedbackMessage = when (res) {
                        is UpdateResult.Success -> "Regra \"${targetRule.description}\" excluída. Todos os lançamentos históricos foram preservados."
                        is UpdateResult.ConcurrencyConflict -> "Os dados da regra foram alterados em outra operação. A lista foi atualizada; tente novamente."
                        is UpdateResult.ValidationError -> res.reason
                        is UpdateResult.EntityNotFound -> "A regra não foi encontrada no banco."
                    }
                }
            },
            onDismiss = { rulePendingDelete = null }
        )
    }
}

@Composable
private fun SettingsActionTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DisclosureChevron()
    }
}
