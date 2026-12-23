package com.example.ui.home

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.PendingReviewRouteEvent
import com.example.database.Category
import com.example.database.FinanceViewModel
import com.example.database.TransactionTypeFilter
import com.example.database.UnifiedTransactionItem
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.domain.UpcomingCommitmentItem
import com.example.nubank.PendingPurchaseNotifier
import com.example.ui.components.parseCategoryColor
import com.example.ui.components.resolveCategoryEmoji
import com.example.ui.components.resolveIncomeCategoryMeta
import com.example.ui.designsystem.BudgetStatusBar
import com.example.ui.designsystem.CreditCardInvoiceLimitRow
import com.example.ui.designsystem.DisclosureChevron
import com.example.ui.designsystem.DividedRows
import com.example.ui.designsystem.GroupCornerRadius
import com.example.ui.designsystem.LabelValueRow
import com.example.ui.designsystem.ScrollToTopEffect
import com.example.ui.designsystem.SectionIcon
import com.example.ui.designsystem.TransactionRow
import com.example.ui.designsystem.emphasizedMoney
import com.example.ui.designsystem.screenContentPadding
import com.example.ui.designsystem.EmptyStateCard
import com.example.ui.designsystem.ExecutiveMonthHeader
import com.example.ui.designsystem.HeroCompetenceBalanceCard
import com.example.ui.designsystem.IncomeExpenseKpiRow
import com.example.ui.designsystem.SectionCard
import com.example.ui.designsystem.ShimmerSkeletonCard
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalIsDarkTheme
import com.example.ui.theme.enterOnce
import com.example.ui.theme.pressScale
import com.example.ui.theme.LocalValuesHidden

@Composable
fun HomeScreen(
    viewModel: FinanceViewModel,
    onNavigateToTransactions: (TransactionTypeFilter?) -> Unit,
    onNavigateToAnalytics: () -> Unit,
    onOpenQuickAdd: () -> Unit,
    onOpenPurchaseSimulator: () -> Unit = {},
    onEditTransaction: (UnifiedTransactionItem) -> Unit,
    onOpenCardTransactions: ((Long) -> Unit)? = null,
    pendingReviewRouteEvent: PendingReviewRouteEvent? = null,
    onClearPendingReviewRouteEvent: () -> Unit = {}
) {
    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current

    val currentMonth by viewModel.currentMonth.collectAsState()
    val summary by viewModel.executiveSummary.collectAsState()
    val creditCardUsage by viewModel.creditCardUsageOverview.collectAsState()
    val upcomingCommitments by viewModel.upcomingCommitments.collectAsState()
    val latestTransactions by viewModel.latestMonthTransactions.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val paymentMethods by viewModel.paymentMethods.collectAsState()
    val isDataSyncBusy by viewModel.isDataSyncBusy.collectAsState()

    var showBudgetDialog by remember { mutableStateOf(false) }
    var showNubankReviewDialog by remember { mutableStateOf(false) }
    var focusedNubankItemId by remember { mutableStateOf<String?>(null) }
    val nubankPendingList by viewModel.nubankPendingList.collectAsState()
    val nubankQueueIntegrity by viewModel.nubankQueueIntegrityState.collectAsState()

    var hasPostNotifPermission by remember { mutableStateOf(viewModel.hasPostNotificationsPermission()) }
    var permissionPromptDismissed by remember { mutableStateOf(viewModel.hasAskedPostNotificationsPermission()) }
    var showOwnAlertsRationaleDialog by remember { mutableStateOf(false) }

    val postNotificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.markPostNotificationsPermissionAsked()
        hasPostNotifPermission = granted || viewModel.hasPostNotificationsPermission()
        permissionPromptDismissed = true
    }

    LaunchedEffect(pendingReviewRouteEvent?.nonce) {
        val event = pendingReviewRouteEvent ?: return@LaunchedEffect
        val currentList = viewModel.nubankPendingList.value
        val currentIntegrity = viewModel.nubankQueueIntegrityState.value
        when (val deepLink = event.deepLink) {
            is PendingPurchaseNotifier.DeepLinkRequest.OpenPendingItem -> {
                val target = currentList.firstOrNull {
                    it.id == deepLink.pendingId && !it.isConfirmed && !it.isDiscarded
                }
                if (target != null) {
                    focusedNubankItemId = target.id
                    showNubankReviewDialog = true
                } else if (currentIntegrity is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
                    focusedNubankItemId = null
                    showNubankReviewDialog = true
                    Toast.makeText(
                        context,
                        "Não foi possível ler a fila criptografada. Arquivo original preservado.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    val remainingActive = currentList.count { !it.isConfirmed && !it.isDiscarded }
                    PendingPurchaseNotifier.cancelForItem(context, deepLink.pendingId, remainingActive)
                    if (remainingActive > 0) {
                        focusedNubankItemId = null
                        showNubankReviewDialog = true
                        Toast.makeText(
                            context,
                            "Essa movimentação já foi tratada. Exibindo pendências atuais.",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        focusedNubankItemId = null
                        showNubankReviewDialog = false
                        Toast.makeText(
                            context,
                            "Essa movimentação já foi confirmada ou descartada.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            PendingPurchaseNotifier.DeepLinkRequest.OpenPendingList -> {
                val hasActive = currentList.any { !it.isConfirmed && !it.isDiscarded }
                focusedNubankItemId = null
                showNubankReviewDialog = hasActive ||
                    currentIntegrity is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired
            }
        }
        onClearPendingReviewRouteEvent()
    }

    val categoriesById = remember(categories) { categories.associateBy { it.id } }
    val incomeCategories = remember(categories) { categories.filter { it.type == "income" } }

    val activeNubankCount = remember(nubankPendingList) {
        nubankPendingList.count { !it.isConfirmed && !it.isDiscarded }
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ScrollToTopEffect(listState)
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("home_lazy_column"),
        contentPadding = screenContentPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Barra de Competência no Topo + Controle de Visibilidade Integrado
        item(key = "home_header") {
            ExecutiveMonthHeader(
                modifier = Modifier.enterOnce(0),
                currentMonth = currentMonth,
                valuesHidden = hidden,
                onPreviousMonth = { viewModel.changeMonth(-1) },
                onNextMonth = { viewModel.changeMonth(1) },
                onJumpToToday = { viewModel.jumpToCurrentMonth() },
                onToggleValuesHidden = { viewModel.toggleValuesHidden() }
            )
        }

        // 2. Card Principal com Saldo de Competência do Mês
        item(key = "home_hero_balance") {
            HeroCompetenceBalanceCard(summary = summary, paymentMethods = paymentMethods, modifier = Modifier.enterOnce(1))
        }

        // 2.0 ALERTA DE RECUPERAÇÃO DA FILA NUBANK (LOTE 0.4.5)
        if (nubankQueueIntegrity is com.example.nubank.NubankPendingQueueStore.QueueIntegrityState.RecoveryRequired) {
            item(key = "home_nubank_recovery_banner") {
                Surface(
                    shape = RoundedCornerShape(GroupCornerRadius),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_nubank_recovery_banner")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = "Alerta de falha na leitura da fila Nubank",
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Falha ao ler compras pendentes do Nubank",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = "Existem dados criptografados preservados cuja leitura falhou. O arquivo original foi mantido intacto e nada foi descartado.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = {
                                    viewModel.retryNubankQueueRecovery { recovered ->
                                        val msg = if (recovered) {
                                            "Fila Nubank recuperada com sucesso."
                                        } else {
                                            "Não foi possível recuperar ainda. Arquivo original preservado."
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.testTag("home_nubank_retry_recovery_btn")
                            ) {
                                Text(
                                    text = "Tentar recuperar",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2.1 BANNER NUBANK DE MOVIMENTAÇÕES PENDENTES (LOTE 0.4.0)
        if (activeNubankCount > 0) {
            item(key = "home_nubank_pending_banner") {
                Surface(
                    onClick = {
                        focusedNubankItemId = null
                        showNubankReviewDialog = true
                    },
                    shape = RoundedCornerShape(GroupCornerRadius),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_nubank_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.NotificationsActive,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = if (activeNubankCount == 1) "1 movimentação do Nubank" else "$activeNubankCount movimentações do Nubank",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Revise antes de ir para o extrato",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = "Revisar",
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                viewModel.isNubankOwnAlertsEnabled() &&
                !hasPostNotifPermission &&
                !permissionPromptDismissed
            ) {
                item(key = "home_own_alerts_prompt") {
                    Surface(
                        shape = RoundedCornerShape(GroupCornerRadius),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_own_alerts_prompt_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Receba um aviso na hora quando uma nova compra Nubank aguardar revisão",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    onClick = {
                                        viewModel.markPostNotificationsPermissionAsked()
                                        permissionPromptDismissed = true
                                    }
                                ) {
                                    Text("Agora não")
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Button(
                                    onClick = { showOwnAlertsRationaleDialog = true },
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text("Ativar avisos")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Resumo de Receitas e Despesas
        item(key = "home_kpi_row") {
            IncomeExpenseKpiRow(
                incomeCents = summary.incomeCents,
                expenseCents = summary.expenseCents,
                onIncomeClick = { onNavigateToTransactions(TransactionTypeFilter.INCOMES) },
                onExpenseClick = { onNavigateToTransactions(TransactionTypeFilter.EXPENSES) }
            )
        }

        item(key = "home_purchase_simulator") {
            val simInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Surface(
                onClick = onOpenPurchaseSimulator,
                interactionSource = simInteraction,
                modifier = Modifier.fillMaxWidth().pressScale(simInteraction).testTag("open_purchase_simulator"),
                shape = RoundedCornerShape(GroupCornerRadius),
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 13.dp, bottom = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SectionIcon(Icons.Filled.ShoppingBag, MaterialTheme.colorScheme.primary.let { if (LocalIsDarkTheme.current) financeColors.navIndicatorEnd else it })
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("Antes de comprar", style = MaterialTheme.typography.titleMedium)
                        Text("Veja se cabe no seu mês", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DisclosureChevron()
                }
            }
        }

        // 4. Indicador de Orçamento Mensal
        item(key = "home_monthly_budget") {
            val globalLimit = summary.globalBudgetLimitCents
            SectionCard(
                title = "Orçamento",
                subtitle = if (globalLimit != null && globalLimit > 0L) null
                else "Defina um teto e acompanhe o ritmo dos gastos",
                actionLabel = if (globalLimit != null && globalLimit > 0L) "Ajustar" else "Definir",
                onActionClick = { showBudgetDialog = true }
            ) {
                if (globalLimit != null && globalLimit > 0L) {
                    BudgetStatusBar(
                        spentCents = summary.expenseCents,
                        limitCents = globalLimit,
                        thresholdPercent = summary.globalBudgetThresholdPercent
                    )
                }
            }
        }

        // 8. Últimas Movimentações (com Skeleton durante sincronização/restauração)
        item(key = "home_latest_transactions") {
            if (isDataSyncBusy) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ShimmerSkeletonCard(heightDp = 82)
                    ShimmerSkeletonCard(heightDp = 82)
                }
            } else if (latestTransactions.isEmpty()) {
                EmptyStateCard(
                    emoji = "✨",
                    title = "Nenhuma movimentação neste mês",
                    description = "Registre a primeira despesa ou receita em segundos.",
                    actionLabel = "Novo lançamento",
                    onActionClick = onOpenQuickAdd
                )
            } else {
                SectionCard(
                    title = "Últimas movimentações",
                    actionLabel = "Ver todas",
                    onActionClick = { onNavigateToTransactions(TransactionTypeFilter.ALL) }
                ) {
                    DividedRows(latestTransactions) { item ->
                        CompactTransactionPreviewRow(
                            item = item,
                            categoriesById = categoriesById,
                            incomeCategories = incomeCategories,
                            hidden = hidden,
                            onClick = { onEditTransaction(item) }
                        )
                    }
                }
            }
        }

        // 5. Faturas e Limites dos Cartões (separado do Resultado do Mês)
        if (creditCardUsage.isNotEmpty()) {
            item(key = "home_credit_cards_overview") {
                SectionCard(
                    title = "Cartões"
                ) {
                    DividedRows(creditCardUsage, startIndent = 0.dp) { cardItem ->
                        CreditCardInvoiceLimitRow(
                            item = cardItem,
                            hidden = hidden,
                            onClick = onOpenCardTransactions?.let { handler -> { handler(cardItem.cardId) } }
                        )
                    }
                }
            }
        }

        // 6. Próximas Contas e Vencimentos
        if (upcomingCommitments.isNotEmpty()) {
            item(key = "home_upcoming_bills") {
                SectionCard(
                    title = "A vencer"
                ) {
                    DividedRows(upcomingCommitments) { commitment ->
                        UpcomingCommitmentRow(commitment = commitment, hidden = hidden)
                    }
                }
            }
        }

        // 7. Compromissos Financeiros Futuros
        item(key = "home_future_commitments") {
            val nextMonthLabel = PtBrDateUtils.formatMonthYearLong(PtBrDateUtils.shiftYearMonth(currentMonth, 1))
            SectionCard(
                title = "Já comprometido",
                subtitle = nextMonthLabel,
                actionLabel = "Projeção",
                onActionClick = onNavigateToAnalytics
            ) {
                Text(
                    text = emphasizedMoney(MoneyFormatter.formatCents(summary.nextMonthCommittedCents, hidden)),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabelValueRow("Parcelas", MoneyFormatter.formatCents(summary.nextMonthInstallmentsCents, hidden))
                    LabelValueRow("Fixas", MoneyFormatter.formatCents(summary.nextMonthRecurringCents, hidden))
                }
            }
        }

    }

    if (showBudgetDialog) {
        GlobalBudgetDialog(
            currentLimitCents = summary.globalBudgetLimitCents,
            currentMonthLabel = PtBrDateUtils.formatMonthYearLong(currentMonth),
            onDismiss = { showBudgetDialog = false },
            onSave = { limitCents, applyAllMonths ->
                val targetYm = if (applyAllMonths) "ALL" else currentMonth
                viewModel.saveBudget(targetYm, categoryId = null, limitCents = limitCents)
                showBudgetDialog = false
            }
        )
    }

    if (showOwnAlertsRationaleDialog) {
        AlertDialog(
            onDismissRequest = { showOwnAlertsRationaleDialog = false },
            title = { Text("Avisos de compras pendentes", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Essa permissão permite que o Cadê Minha Grana? exiba notificações próprias quando uma nova compra Nubank estiver aguardando revisão. Mesmo se recusada, a captura das compras na fila continua funcionando normalmente."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOwnAlertsRationaleDialog = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                ) {
                    Text("Permitir avisos")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showOwnAlertsRationaleDialog = false
                        viewModel.markPostNotificationsPermissionAsked()
                        permissionPromptDismissed = true
                    }
                ) {
                    Text("Agora não")
                }
            }
        )
    }

    if (showNubankReviewDialog) {
        val expenseCategories = remember(categories) { categories.filter { it.type == "expense" } }
        com.example.ui.components.NubankPendingReviewDialog(
            pendingList = nubankPendingList,
            focusedItemId = focusedNubankItemId,
            integrityState = nubankQueueIntegrity,
            expenseCategories = expenseCategories,
            suggestCategoryForDescription = { desc -> viewModel.suggestCategoryForDescription(desc) },
            onRetryRecovery = {
                viewModel.retryNubankQueueRecovery { recovered ->
                    val msg = if (recovered) {
                        "Fila Nubank recuperada com sucesso."
                    } else {
                        "Não foi possível ler a fila ainda. Arquivo original preservado."
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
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
                        Toast.makeText(context, "Movimentação confirmada com sucesso!", Toast.LENGTH_SHORT).show()
                        if (focusedNubankItemId == item.id) {
                            focusedNubankItemId = null
                            showNubankReviewDialog = false
                        }
                    } else {
                        Toast.makeText(context, "Não foi possível atualizar a fila criptografada. Tente novamente.", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDiscard = { item ->
                viewModel.discardNubankMovement(item)
                if (focusedNubankItemId == item.id) {
                    focusedNubankItemId = null
                    showNubankReviewDialog = false
                }
            },
            onDismiss = {
                focusedNubankItemId = null
                showNubankReviewDialog = false
            }
        )
    }
}

@Composable
private fun UpcomingCommitmentRow(
    commitment: UpcomingCommitmentItem,
    hidden: Boolean
) {
    val financeColors = LocalFinanceColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (commitment.isInvoice) MaterialTheme.colorScheme.primaryContainer
                        else financeColors.warningContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (commitment.isInvoice) Icons.Filled.CreditCard else Icons.Filled.NotificationsActive,
                    contentDescription = null,
                    tint = if (commitment.isInvoice) MaterialTheme.colorScheme.primary else financeColors.warning,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = commitment.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!commitment.installmentBadge.isNullOrBlank()) {
                        Text(
                            text = commitment.installmentBadge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    text = commitment.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = MoneyFormatter.formatCents(commitment.amountCents, hidden),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun CompactTransactionPreviewRow(
    item: UnifiedTransactionItem,
    categoriesById: Map<Long, Category>,
    incomeCategories: List<Category>,
    hidden: Boolean,
    onClick: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val (emoji, categoryName, badgeColor) = when (item) {
        is UnifiedTransactionItem.ExpenseEntry -> {
            val cat = categoriesById[item.expense.categoryId]
            Triple(
                resolveCategoryEmoji(cat),
                cat?.name ?: "Despesa",
                parseCategoryColor(cat?.color, MaterialTheme.colorScheme.primary)
            )
        }
        is UnifiedTransactionItem.IncomeEntry -> {
            val meta = resolveIncomeCategoryMeta(item.income.category, incomeCategories)
            Triple(meta.emoji, meta.displayName, meta.color)
        }
    }

    val installment = (item as? UnifiedTransactionItem.ExpenseEntry)?.expense
        ?.takeIf { it.isInstallment && it.currentInstallment != null && it.totalInstallments != null }
        ?.let { " · ${it.currentInstallment}/${it.totalInstallments}" }
        .orEmpty()
    Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        TransactionRow(
            emoji = emoji,
            badgeColor = badgeColor,
            title = item.description,
            subtitle = "$categoryName · ${PtBrDateUtils.formatFriendlyDay(item.timestampMillis)}$installment",
            amount = MoneyFormatter.formatCents(
                cents = if (item.isExpense) -item.amountCents else item.amountCents,
                hidden = hidden,
                showPlusSign = !item.isExpense
            ),
            amountColor = if (item.isExpense) MaterialTheme.colorScheme.onSurface else financeColors.income
        )
    }
}

@Composable
private fun GlobalBudgetDialog(
    currentLimitCents: Long?,
    currentMonthLabel: String,
    onDismiss: () -> Unit,
    onSave: (Long, Boolean) -> Unit
) {
    var amountInput by remember {
        mutableStateOf(
            currentLimitCents?.takeIf { it > 0L }?.let { MoneyFormatter.formatPlainNumberFromCents(it) } ?: ""
        )
    }
    var applyEveryMonth by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.CalendarToday, contentDescription = null) },
        title = { Text("Orçamento mensal", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Defina seu teto ideal de despesas para receber avisos preventivos ao atingir 80% do valor.")
                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("Teto mensal (R$)") },
                    placeholder = { Text("Ex: 3.500,00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (applyEveryMonth) "Aplicar como padrão mensal" else "Apenas em $currentMonthLabel",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Switch(
                        checked = applyEveryMonth,
                        onCheckedChange = { applyEveryMonth = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = MoneyFormatter.parseFlexibleToCents(amountInput) ?: 0L
                    if (cents > 0L) onSave(cents, applyEveryMonth)
                }
            ) {
                Text("Salvar teto", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}
