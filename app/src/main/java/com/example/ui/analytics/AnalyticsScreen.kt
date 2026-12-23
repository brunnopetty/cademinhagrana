package com.example.ui.analytics

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.database.Category
import com.example.database.FinanceViewModel
import com.example.database.FinancialGoal
import com.example.domain.CategoryBreakdownItem
import com.example.domain.FinancialInsight
import com.example.domain.FutureMonthProjection
import com.example.domain.InsightSeverity
import com.example.domain.MoneyFormatter
import com.example.domain.MonthlyTrendPoint
import com.example.ui.components.parseCategoryColor
import com.example.ui.components.resolveCategoryEmoji
import com.example.ui.designsystem.BudgetStatusBar
import com.example.ui.designsystem.CreditCardInvoiceLimitRow
import com.example.ui.designsystem.DividedRows
import com.example.ui.designsystem.EmptyStateCard
import com.example.ui.designsystem.InsetDivider
import com.example.ui.designsystem.ScrollToTopEffect
import com.example.ui.designsystem.TransactionRow
import com.example.ui.designsystem.emphasizedMoney
import com.example.ui.designsystem.screenContentPadding
import com.example.ui.designsystem.ExecutiveMonthHeader
import com.example.ui.designsystem.SectionCard
import com.example.ui.designsystem.ShimmerSkeletonCard
import com.example.ui.theme.FinanceMotion
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalValuesHidden
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyticsScreen(
    viewModel: FinanceViewModel,
    onOpenCategory: (Long) -> Unit = {}
) {
    val context = LocalContext.current
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current

    val currentMonth by viewModel.currentMonth.collectAsState()
    val summary by viewModel.executiveSummary.collectAsState()
    val categoryBreakdown by viewModel.categoryBreakdown.collectAsState()
    val creditCardUsage by viewModel.creditCardUsageOverview.collectAsState()
    val evolution6m by viewModel.monthlyEvolution6m.collectAsState()
    val evolution12m by viewModel.monthlyEvolution12m.collectAsState()
    val futureProjections by viewModel.futureProjections6m.collectAsState()
    val insights by viewModel.automaticInsights.collectAsState()
    val goals by viewModel.financialGoals.collectAsState()
    val goalContributionsByGoalId by viewModel.goalContributionsByGoalId.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val isDataSyncBusy by viewModel.isDataSyncBusy.collectAsState()

    var show12Months by remember { mutableStateOf(false) }
    var editingBudget by remember { mutableStateOf<Category?>(null) }
    var editingFromRank by remember { mutableStateOf(false) }
    val limits = remember(categoryBreakdown) { categoryBreakdown.associate { it.categoryId to it.budgetLimitCents } }
    val closeBudget = { editingBudget = null }
    val saveBudget: (Long, Long) -> Unit = { id, cents ->
        viewModel.saveBudget("ALL", categoryId = id, limitCents = cents)
        editingBudget = null
    }
    var showGoalDialog by remember { mutableStateOf(false) }
    var contributingGoal by remember { mutableStateOf<FinancialGoal?>(null) }
    var historyGoalId by remember { mutableStateOf<Long?>(null) }

    val expenseCategories = remember(categories) { categories.filter { it.type == "expense" } }
    val activeTrend = if (show12Months) evolution12m else evolution6m

    var goalPendingDelete by remember { mutableStateOf<FinancialGoal?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ScrollToTopEffect(listState)
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("analytics_lazy_column"),
        contentPadding = screenContentPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "analytics_header") {
            ExecutiveMonthHeader(
                currentMonth = currentMonth,
                valuesHidden = hidden,
                onPreviousMonth = { viewModel.changeMonth(-1) },
                onNextMonth = { viewModel.changeMonth(1) },
                onJumpToToday = { viewModel.jumpToCurrentMonth() },
                onToggleValuesHidden = { viewModel.toggleValuesHidden() }
            )
        }

        if (isDataSyncBusy) {
            item(key = "analytics_sync_skeleton") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShimmerSkeletonCard(heightDp = 104)
                    ShimmerSkeletonCard(heightDp = 104)
                }
            }
        }

        // 1. INSIGHTS AUTOMÁTICOS
        if (insights.isNotEmpty()) {
            item(key = "analytics_insights") {
                SectionCard(
                    title = "Destaques"
                ) {
                    DividedRows(insights, startIndent = 34.dp) { insight -> InsightRow(insight) }
                }
            }
        }

        // 1B. COMPROMETIMENTO DOS CARTÕES E LIMITE DISPONÍVEL
        if (creditCardUsage.isNotEmpty()) {
            item(key = "analytics_credit_cards_overview") {
                SectionCard(
                    title = "Uso do limite",
                    subtitle = "Fatura atual e parcelas futuras"
                ) {
                    DividedRows(creditCardUsage, startIndent = 0.dp) { cardItem ->
                        CreditCardInvoiceLimitRow(item = cardItem, hidden = hidden)
                    }
                }
            }
        }

        // 2. DESPESAS POR CATEGORIA (Donut + Lista)
        item(key = "analytics_category_donut") {
            val activeCategories = categoryBreakdown.filter { it.amountCents > 0L }
            if (activeCategories.isEmpty()) {
                EmptyStateCard(
                    emoji = "📊",
                    title = "Nada para analisar ainda",
                    description = "Os gráficos aparecem quando houver despesas neste mês."
                )
            } else {
                SectionCard(
                    title = "Por categoria"
                ) {
                    CategoryDonutChart(
                        items = activeCategories,
                        totalCents = summary.expenseCents,
                        hidden = hidden,
                        onOpenCategory = onOpenCategory
                    )
                    Column {
                        activeCategories.forEachIndexed { index, item ->
                            if (index > 0) InsetDivider()
                            CategoryRankRow(
                                item = item,
                                hidden = hidden,
                                onOpen = { onOpenCategory(item.categoryId) },
                                onSetBudget = {
                                    expenseCategories.find { it.id == item.categoryId }?.let { cat ->
                                        editingFromRank = true
                                        editingBudget = cat
                                    }
                                }
                            )
                            editingBudget?.takeIf { editingFromRank && it.id == item.categoryId }?.let { cat ->
                                CategoryBudgetEditor(cat, emptyList(), limits, closeBudget, saveBudget)
                            }
                        }
                    }
                }
            }
        }

        // 3. EVOLUÇÃO MENSAL & COMPARAÇÃO RECEITAS X DESPESAS
        item(key = "analytics_monthly_evolution") {
            SectionCard(
                title = "Receitas e despesas",
                subtitle = if (show12Months) "Últimos 12 meses" else "Últimos 6 meses",
                actionLabel = if (show12Months) "6 meses" else "12 meses",
                onActionClick = { show12Months = !show12Months }
            ) {
                IncomeVsExpenseBarChart(points = activeTrend, hidden = hidden)
            }
        }

        // 4. ORÇAMENTO POR CATEGORIA
        item(key = "analytics_category_budgets") {
            val budgetedItems = categoryBreakdown.filter { it.budgetLimitCents != null && it.budgetLimitCents > 0L }
            SectionCard(
                title = "Tetos por categoria",
                subtitle = "Aviso ao chegar em 80%",
                actionLabel = "Definir",
                onActionClick = {
                    editingFromRank = false
                    editingBudget = expenseCategories.firstOrNull()
                }
            ) {
                editingBudget?.takeUnless { editingFromRank }?.let { cat ->
                    CategoryBudgetEditor(cat, expenseCategories, limits, closeBudget, saveBudget)
                }
                if (budgetedItems.isEmpty()) {
                    Text(
                        text = "Nenhum teto definido.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        budgetedItems.forEach { item ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${item.emoji} ${item.name}",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                BudgetStatusBar(
                                    spentCents = item.amountCents,
                                    limitCents = item.budgetLimitCents ?: 0L,
                                    thresholdPercent = item.alertThresholdPercent
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. PROJEÇÃO FINANCEIRA (6 MESES)
        item(key = "analytics_future_projection") {
            SectionCard(
                title = "Próximos 6 meses",
                subtitle = "Parcelas e fixas já previstas"
            ) {
                DividedRows(futureProjections, startIndent = 0.dp) { proj ->
                    FutureProjectionRow(projection = proj, hidden = hidden)
                }
            }
        }

        // 6. METAS FINANCEIRAS
        item(key = "analytics_financial_goals") {
            SectionCard(
                title = "Metas",
                actionLabel = "Nova meta",
                onActionClick = { showGoalDialog = true }
            ) {
                if (goals.isEmpty()) {
                    Text(
                        text = "Escolha um objetivo, defina o valor e acompanhe cada aporte.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    DividedRows(goals, startIndent = 0.dp) { goal ->
                            val contribs = goalContributionsByGoalId[goal.id].orEmpty()
                            GoalProgressCard(
                                goal = goal,
                                contributionsCount = contribs.size,
                                hidden = hidden,
                                onAddContribution = { contributingGoal = goal },
                                onOpenHistory = { historyGoalId = goal.id },
                                onDelete = { goalPendingDelete = goal }
                            )
                    }
                }
            }
        }

        // 7. RELATÓRIOS MENSAIS E ANUAIS (PDF & PNG)
        item(key = "analytics_reports") {
            val share: (String) -> (android.net.Uri?, String) -> Unit = { mime ->
                { uri, title ->
                    if (uri != null) {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, title)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, title))
                    } else {
                        Toast.makeText(context, title, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            SectionCard(title = "Relatórios", subtitle = "Para guardar ou compartilhar") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ReportRow(
                        icon = Icons.Filled.PictureAsPdf, label = "PDF",
                        monthlyTag = "export_pdf_monthly_btn", annualTag = "export_pdf_annual_btn",
                        onMonthly = { viewModel.preparePdfFinancialReport(annual = false, share("application/pdf")) },
                        onAnnual = { viewModel.preparePdfFinancialReport(annual = true, share("application/pdf")) }
                    )
                    ReportRow(
                        icon = Icons.Filled.Image, label = "Imagem",
                        monthlyTag = "export_png_monthly_btn", annualTag = "export_png_annual_btn",
                        onMonthly = { viewModel.preparePngFinancialReport(annual = false, share("image/png")) },
                        onAnnual = { viewModel.preparePngFinancialReport(annual = true, share("image/png")) }
                    )
                }
            }
        }
    }

    goalPendingDelete?.let { goal ->
        AlertDialog(
            onDismissRequest = { goalPendingDelete = null },
            title = { Text("Excluir meta?") },
            text = { Text("“${goal.title}” e o histórico de aportes serão apagados.") },
            confirmButton = {
                com.example.ui.transactions.DestructiveButton("Excluir") {
                    viewModel.deleteFinancialGoal(goal.id)
                    goalPendingDelete = null
                }
            },
            dismissButton = { TextButton(onClick = { goalPendingDelete = null }) { Text("Cancelar") } }
        )
    }

    if (showGoalDialog) {
        NewGoalDialog(
            onDismiss = { showGoalDialog = false },
            onSave = { name, targetCents, savedCents ->
                viewModel.saveFinancialGoal(
                    FinancialGoal(
                        title = name,
                        targetCents = targetCents,
                        savedCents = savedCents
                    )
                )
                showGoalDialog = false
            }
        )
    }

    contributingGoal?.let { goal ->
        GoalContributionEditorDialog(
            goalTitle = goal.title,
            editingContribution = null,
            onDismiss = { contributingGoal = null },
            onConfirm = { amountCents, timestampMillis, notes ->
                viewModel.addGoalContribution(
                    goalId = goal.id,
                    amountCents = amountCents,
                    timestampMillis = timestampMillis,
                    notes = notes
                )
                contributingGoal = null
            }
        )
    }

    val activeHistoryGoal = remember(goals, historyGoalId) {
        historyGoalId?.let { id -> goals.find { it.id == id } }
    }
    activeHistoryGoal?.let { goal ->
        GoalHistorySheet(
            goal = goal,
            contributions = goalContributionsByGoalId[goal.id].orEmpty(),
            hidden = hidden,
            onAddContribution = { amountCents, timestampMillis, notes ->
                viewModel.addGoalContribution(
                    goalId = goal.id,
                    amountCents = amountCents,
                    timestampMillis = timestampMillis,
                    notes = notes
                )
            },
            onUpdateContribution = { updated -> viewModel.updateGoalContribution(updated) },
            onDeleteContribution = { contribId -> viewModel.deleteGoalContribution(contribId) },
            onDismiss = { historyGoalId = null }
        )
    }
}

@Composable
private fun ReportRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    monthlyTag: String,
    annualTag: String,
    onMonthly: () -> Unit,
    onAnnual: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
        val padding = PaddingValues(horizontal = 16.dp)
        FilledTonalButton(onClick = onMonthly, contentPadding = padding, modifier = Modifier.testTag(monthlyTag)) { Text("Mês") }
        FilledTonalButton(onClick = onAnnual, contentPadding = padding, modifier = Modifier.testTag(annualTag)) { Text("Ano") }
    }
}

@Composable
private fun InsightRow(insight: FinancialInsight) {
    val financeColors = LocalFinanceColors.current
    val (tint, icon) = when (insight.severity) {
        InsightSeverity.POSITIVE -> financeColors.income to Icons.Filled.CheckCircle
        InsightSeverity.WARNING -> financeColors.warning to Icons.Filled.Warning
        InsightSeverity.CRITICAL -> financeColors.expense to Icons.Filled.Warning
        InsightSeverity.INFO -> MaterialTheme.colorScheme.primary to Icons.Filled.Info
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = insight.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                insight.metricBadge?.let { Text(text = it, style = MaterialTheme.typography.titleSmall, color = tint) }
            }
            Text(
                text = insight.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Avanço de 0 a 1 na primeira vez que o gráfico aparece; depois fica parado. */
@Composable
private fun rememberChartReveal(): androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D> {
    var shown by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val reveal = remember { androidx.compose.animation.core.Animatable(if (shown) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!shown) {
            reveal.animateTo(1f, androidx.compose.animation.core.tween(620, easing = FinanceMotion.EmphasizedDecelerate))
            shown = true
        }
    }
    return reveal
}

@Composable
private fun CategoryDonutChart(
    items: List<CategoryBreakdownItem>,
    totalCents: Long,
    hidden: Boolean,
    onOpenCategory: (Long) -> Unit
) {
    val reveal = rememberChartReveal()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(204.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(188.dp).pointerInput(items, onOpenCategory) {
            detectTapGestures { tap ->
                val dx = tap.x - size.width / 2f
                val dy = tap.y - size.height / 2f
                val radius = size.width / 2f
                val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                if (distance !in (radius - 26.dp.toPx())..radius) return@detectTapGestures
                val degrees = (Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())) + 450.0) % 360.0
                var end = 0f
                items.firstOrNull {
                    end += it.shareFraction * 360f
                    degrees < end
                }?.let { onOpenCategory(it.categoryId) }
            }
        }) {
            if (size.width <= 0f || totalCents <= 0L) return@Canvas
            val strokePx = 20.dp.toPx()
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            val topLeft = Offset(strokePx / 2f, strokePx / 2f)
            var startAngle = -90f

            items.forEach { item ->
                val sweep = item.shareFraction * 360f * reveal.value
                drawArc(
                    color = parseCategoryColor(item.colorHex),
                    startAngle = startAngle,
                    sweepAngle = (sweep - minOf(2f, sweep * 0.1f)),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Butt)
                )
                startAngle += sweep
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Total",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = emphasizedMoney(MoneyFormatter.formatCents(totalCents, hidden)),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun CategoryRankRow(
    item: CategoryBreakdownItem,
    hidden: Boolean,
    onOpen: () -> Unit,
    onSetBudget: () -> Unit
) {
    val pct = (item.shareFraction * 100f).roundToInt()
    val count = if (item.transactionCount == 1) "1 lançamento" else "${item.transactionCount} lançamentos"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = "Ver lançamentos da categoria", onClick = onOpen)
                .testTag("open_category_${item.categoryId}")
        ) {
            TransactionRow(
                emoji = item.emoji,
                badgeColor = parseCategoryColor(item.colorHex),
                title = item.name,
                subtitle = "$pct% · $count",
                amount = MoneyFormatter.formatCents(item.amountCents, hidden),
                amountColor = MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(
            onClick = onSetBudget,
            modifier = Modifier.offset(x = 12.dp).testTag("edit_budget_${item.categoryId}")
        ) {
            Icon(
                Icons.Outlined.Edit,
                contentDescription = "Ajustar limite de ${item.name}",
                tint = LocalFinanceColors.current.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun IncomeVsExpenseBarChart(
    points: List<MonthlyTrendPoint>,
    hidden: Boolean
) {
    val financeColors = LocalFinanceColors.current
    val reveal = rememberChartReveal()
    val expenseColor = MaterialTheme.colorScheme.primary
    val baseline = financeColors.divider
    val maxVal = remember(points) {
        points.maxOfOrNull { maxOf(it.incomeCents, it.expenseCents) }?.coerceAtLeast(1L) ?: 1L
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
        ) {
            if (points.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
            val groupWidth = size.width / points.size
            val barWidth = (groupWidth * 0.28f).coerceIn(6.dp.toPx(), 18.dp.toPx())
            val gap = 4.dp.toPx()

            repeat(3) { line ->
                val y = size.height * line / 3f + 0.5.dp.toPx()
                drawLine(baseline, Offset(0f, y), Offset(size.width, y), 0.75.dp.toPx())
            }
            drawLine(baseline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())

            points.forEachIndexed { idx, pt ->
                val centerX = groupWidth * idx + groupWidth / 2f
                val incHeight = (pt.incomeCents.toFloat() / maxVal.toFloat()) * (size.height - 8.dp.toPx()) * reveal.value
                val expHeight = (pt.expenseCents.toFloat() / maxVal.toFloat()) * (size.height - 8.dp.toPx()) * reveal.value

                if (incHeight > 1f) {
                    drawRoundRect(
                        color = financeColors.income,
                        topLeft = Offset(centerX - barWidth - gap / 2f, size.height - incHeight),
                        size = Size(barWidth, incHeight),
                        cornerRadius = CornerRadius(barWidth * 0.32f)
                    )
                }
                if (expHeight > 1f) {
                    drawRoundRect(
                        color = expenseColor,
                        topLeft = Offset(centerX + gap / 2f, size.height - expHeight),
                        size = Size(barWidth, expHeight),
                        cornerRadius = CornerRadius(barWidth * 0.32f)
                    )
                }
            }
        }

        Row(Modifier.fillMaxWidth()) {
            points.forEach { pt ->
                Text(
                    text = pt.shortLabel.substringBefore('/'),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            LegendDot(financeColors.income, "Receitas")
            LegendDot(expenseColor, "Despesas")
        }
    }
}

@Composable
private fun LegendDot(color: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FutureProjectionRow(
    projection: FutureMonthProjection,
    hidden: Boolean
) {
    val financeColors = LocalFinanceColors.current
    val isPositive = projection.projectedFreeBalanceCents >= 0L
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = projection.monthLabel,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "Parcelas ${MoneyFormatter.formatCents(projection.contractedInstallmentsCents, hidden)}\nFixas ${MoneyFormatter.formatCents(projection.recurringExpensesCents, hidden)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = MoneyFormatter.formatCents(projection.totalProjectedExpensesCents, hidden),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (projection.projectedIncomeCents > 0L) {
                Text(
                    text = "Livre ${MoneyFormatter.formatCents(projection.projectedFreeBalanceCents, hidden)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isPositive) financeColors.income else financeColors.expense
                )
            }
        }
    }
}

@Composable
private fun GoalProgressCard(
    goal: FinancialGoal,
    contributionsCount: Int,
    hidden: Boolean,
    onAddContribution: () -> Unit,
    onOpenHistory: () -> Unit,
    onDelete: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val progress = if (goal.targetCents > 0L) {
        (goal.savedCents.toFloat() / goal.targetCents.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val pct = (progress * 100f).roundToInt()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "Ver histórico de aportes", onClick = onOpenHistory)
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "${goal.icon} ${goal.title}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f)
            )
            Text("$pct%", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        }
        LinearProgressIndicator(
            progress = { progress },
            trackColor = financeColors.divider,
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp))
        )
        val contributions = when (contributionsCount) {
            0 -> ""
            1 -> " · 1 aporte"
            else -> " · $contributionsCount aportes"
        }
        Text(
            text = "${MoneyFormatter.formatCents(goal.savedCents, hidden)} de ${MoneyFormatter.formatCents(goal.targetCents, hidden)}$contributions",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = onAddContribution, modifier = Modifier.testTag("goal_contribute_btn_${goal.id}")) {
                Text("Guardar")
            }
            TextButton(onClick = onOpenHistory, modifier = Modifier.testTag("goal_history_btn_${goal.id}")) {
                Text("Histórico")
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = "Excluir meta ${goal.title}",
                    tint = financeColors.textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun CategoryBudgetEditor(
    initialCategory: Category, categories: List<Category>, limits: Map<Long, Long?>,
    onDismiss: () -> Unit, onSave: (Long, Long) -> Unit
) {
    var selected by remember(initialCategory.id) { mutableStateOf(initialCategory) }
    var picking by remember { mutableStateOf(false) }
    var input by remember(selected.id) {
        mutableStateOf(limits[selected.id]?.let(MoneyFormatter::formatPlainNumberFromCents).orEmpty())
    }
    val cents = MoneyFormatter.parseFlexibleToCents(input)
    Surface(shape = RoundedCornerShape(16.dp), color = LocalFinanceColors.current.subtleSurface) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Teto por Categoria", style = MaterialTheme.typography.titleSmall)
            if (categories.isNotEmpty()) {
                OutlinedButton(onClick = { picking = !picking }) {
                    Text("${resolveCategoryEmoji(selected)} ${selected.name}")
                }
                if (picking) {
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(categories.size, key = { categories[it].id }) { index ->
                            val category = categories[index]
                            FilterChip(selected = selected.id == category.id,
                                onClick = { selected = category; picking = false }, label = { Text(category.name) })
                        }
                    }
                }
            }
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                label = { Text("Limite mensal (R$)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancelar") }
                Button(onClick = { cents?.let { onSave(selected.id, it) } }, enabled = cents != null && cents > 0L) {
                    Text("Salvar")
                }
            }
        }
    }
}

@Composable
private fun NewGoalDialog(
    onDismiss: () -> Unit,
    onSave: (String, Long, Long) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var targetText by remember { mutableStateOf("") }
    var initialSavedText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nova meta", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Objetivo") },
                    placeholder = { Text("Ex.: Reserva de emergência") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetText,
                    onValueChange = { targetText = it },
                    label = { Text("Valor alvo (R$)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = initialSavedText,
                    onValueChange = { initialSavedText = it },
                    label = { Text("Já guardado (opcional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val target = MoneyFormatter.parseFlexibleToCents(targetText) ?: 0L
                    val saved = MoneyFormatter.parseFlexibleToCents(initialSavedText) ?: 0L
                    if (name.isNotBlank() && target > 0L) {
                        onSave(name.trim(), target, saved)
                    }
                }
            ) {
                Text("Criar", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}
