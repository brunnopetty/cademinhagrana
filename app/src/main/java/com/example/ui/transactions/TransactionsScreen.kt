package com.example.ui.transactions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.em
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.database.Category
import com.example.database.CreditCard
import com.example.database.Expense
import com.example.database.ExpenseReminder
import com.example.database.originalDate
import com.example.database.ExpenseSplitParticipant
import com.example.database.FinanceViewModel
import com.example.database.FixedClassificationFilter
import com.example.database.Income
import com.example.database.PaymentMethodConfig
import com.example.database.PeriodPreset
import com.example.database.TransactionTypeFilter
import com.example.database.UnifiedTransactionItem
import com.example.database.canonicalReminderKey
import com.example.database.effectiveCents
import com.example.domain.ExpenseSplitCalculator
import com.example.domain.MoneyFormatter
import com.example.domain.PaymentMethodMatcher
import com.example.domain.PtBrDateUtils
import com.example.ui.components.parseCategoryColor
import com.example.ui.components.resolveCategoryEmoji
import com.example.ui.components.resolveIncomeCategoryMeta
import com.example.ui.designsystem.EmptyStateCard
import com.example.ui.designsystem.ExecutiveMonthHeader
import com.example.ui.designsystem.GroupCornerRadius
import com.example.ui.designsystem.InsetDivider
import com.example.ui.designsystem.ScrollToTopEffect
import com.example.ui.designsystem.ShimmerSkeletonCard
import com.example.ui.designsystem.SwipeToDeleteRow
import com.example.ui.designsystem.TransactionRow
import com.example.ui.designsystem.groupedShape
import com.example.ui.designsystem.screenContentPadding
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalValuesHidden

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionsScreen(
    viewModel: FinanceViewModel,
    onOpenQuickAdd: () -> Unit,
    onEditExpense: (Expense) -> Unit,
    onEditIncome: (Income) -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current

    val currentMonth by viewModel.currentMonth.collectAsState()
    val typeFilter by viewModel.transactionTypeFilter.collectAsState()
    val classificationFilter by viewModel.fixedClassificationFilter.collectAsState()
    val periodPreset by viewModel.selectedPeriodPreset.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val selectedCategories by viewModel.selectedCategories.collectAsState()
    val selectedMethods by viewModel.selectedPaymentMethods.collectAsState()
    val selectedCardId by viewModel.selectedCreditCardId.collectAsState()
    val minAmount by viewModel.minAmount.collectAsState()
    val maxAmount by viewModel.maxAmount.collectAsState()
    val onlyInstallments by viewModel.onlyInstallments.collectAsState()
    val onlyRecurring by viewModel.onlyRecurring.collectAsState()
    val onlySplit by viewModel.onlySplit.collectAsState()
    val allHistoryMode by viewModel.allHistoryMode.collectAsState()
    val periodStart by viewModel.periodStartMillis.collectAsState()
    val periodEnd by viewModel.periodEndMillis.collectAsState()

    val unifiedList by viewModel.unifiedTransactions.collectAsState()
    val filteredExpensesList by viewModel.filteredExpenses.collectAsState()
    val filteredIncomesList by viewModel.filteredIncomes.collectAsState()
    val paymentMethodsList by viewModel.paymentMethods.collectAsState()
    val allExpenses by viewModel.allExpenses.collectAsState()
    val splitParticipantsByExpenseId by viewModel.splitParticipantsByExpenseId.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val creditCards by viewModel.creditCards.collectAsState()
    val activeReminders by viewModel.activeRemindersByKey.collectAsState()
    val isDataSyncBusy by viewModel.isDataSyncBusy.collectAsState()

    var showFilterSheet by remember { mutableStateOf(false) }
    var expensePendingDelete by remember { mutableStateOf<Expense?>(null) }
    var incomePendingDelete by remember { mutableStateOf<Income?>(null) }
    var settlementExpenseId by remember { mutableStateOf<Long?>(null) }

    val categoriesById = remember(categories) { categories.associateBy { it.id } }
    val incomeCategories = remember(categories) { categories.filter { it.type == "income" } }
    val creditCardsById = remember(creditCards) { creditCards.associateBy { it.id } }

    // Resumo de forma de pagamento / geral
    val paymentMethodSummary = remember(filteredExpensesList, selectedMethods, paymentMethodsList) {
        TransactionsScreenOrganizer.calculatePaymentMethodSummary(
            expenses = filteredExpensesList,
            selectedMethods = selectedMethods,
            configs = paymentMethodsList
        )
    }

    // Organização tipo fatura: Grupo A (não fixas) + Grupo B (fixas)
    val organized = remember(unifiedList) {
        TransactionsScreenOrganizer.organize(unifiedList)
    }

    // Contagem de filtros ativos
    val activeFilterCount = remember(
        typeFilter, classificationFilter, periodPreset, selectedCategories,
        selectedMethods, selectedCardId, minAmount, maxAmount,
        onlyInstallments, onlyRecurring, onlySplit, allHistoryMode, periodStart, periodEnd
    ) {
        var count = 0
        if (typeFilter != TransactionTypeFilter.ALL) count++
        if (classificationFilter != FixedClassificationFilter.ALL) count++
        if (periodPreset != PeriodPreset.THIS_MONTH) count++
        if (selectedCategories.isNotEmpty()) count += selectedCategories.size
        if (selectedMethods.isNotEmpty()) count += selectedMethods.size
        if (selectedCardId != null) count++
        if (minAmount != null || maxAmount != null) count++
        if (onlyInstallments) count++
        if (onlyRecurring) count++
        if (onlySplit) count++
        count
    }

    val hasActiveFilters = activeFilterCount > 0 || searchQuery.isNotBlank()

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ScrollToTopEffect(listState)

    // Trocar mês ou filtros mostra outro conjunto: começa do topo. Voltar à aba mantém o lugar.
    val contentKey = listOf(
        currentMonth, typeFilter, classificationFilter, periodPreset, selectedCategories.sorted(),
        selectedMethods.sorted(), selectedCardId, minAmount, maxAmount, onlyInstallments, onlyRecurring, onlySplit
    ).joinToString("|")
    var shownKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(contentKey) }
    LaunchedEffect(contentKey) {
        if (shownKey != contentKey) {
            shownKey = contentKey
            listState.scrollToItem(0)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("transactions_lazy_column"),
        contentPadding = screenContentPadding()
    ) {
        // 1. Top Month Selector + Integrated Privacy Toggle
        item(key = "tx_header") {
            ExecutiveMonthHeader(
                modifier = Modifier.padding(bottom = 12.dp),
                currentMonth = currentMonth,
                valuesHidden = hidden,
                onPreviousMonth = { viewModel.changeMonth(-1) },
                onNextMonth = { viewModel.changeMonth(1) },
                onJumpToToday = { viewModel.jumpToCurrentMonth() },
                onToggleValuesHidden = { viewModel.toggleValuesHidden() }
            )
        }

        // 2. Search Bar + Filter Trigger Button
        item(key = "tx_search_and_filter_trigger") {
            SearchAndFilterBar(
                query = searchQuery,
                onQueryChange = { viewModel.setSearchQuery(it) },
                activeFilterCount = activeFilterCount,
                onOpenFilters = { showFilterSheet = true }
            )
        }

        // 3. Active Filter Chips with Individual "✕" Dismiss Buttons
        if (hasActiveFilters) {
            item(key = "tx_active_filter_chips_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Limpar",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClickLabel = "Limpar todos os filtros") { viewModel.resetFilters() }
                            .padding(horizontal = 6.dp, vertical = 9.dp)
                    )

                    // Filtro de Tipo
                    if (typeFilter != TransactionTypeFilter.ALL) {
                        val label = if (typeFilter == TransactionTypeFilter.EXPENSES) "Despesas" else "Receitas"
                        ActiveFilterChip(
                            label = label,
                            onRemove = { viewModel.setTransactionTypeFilter(TransactionTypeFilter.ALL) }
                        )
                    }

                    // Filtro de Classificação (Fixas / Não fixas)
                    if (classificationFilter != FixedClassificationFilter.ALL) {
                        val label = if (classificationFilter == FixedClassificationFilter.ONLY_NON_FIXED) "Não fixas" else "Fixas e recorrentes"
                        ActiveFilterChip(
                            label = label,
                            onRemove = { viewModel.setFixedClassificationFilter(FixedClassificationFilter.ALL) }
                        )
                    }

                    // Filtro de Período Preset
                    if (periodPreset != PeriodPreset.THIS_MONTH) {
                        val label = when (periodPreset) {
                            PeriodPreset.TODAY -> "Hoje"
                            PeriodPreset.LAST_7_DAYS -> "Últimos 7 dias"
                            PeriodPreset.LAST_30_DAYS -> "Últimos 30 dias"
                            PeriodPreset.PREVIOUS_MONTH -> "Mês anterior"
                            PeriodPreset.ALL_HISTORY -> "Histórico completo"
                            PeriodPreset.CUSTOM -> {
                                val s = periodStart?.let { PtBrDateUtils.formatDdMmYyyy(it) } ?: "Início"
                                val e = periodEnd?.let { PtBrDateUtils.formatDdMmYyyy(it) } ?: "Fim"
                                "$s a $e"
                            }
                            else -> "Período"
                        }
                        ActiveFilterChip(
                            label = label,
                            onRemove = { viewModel.setPeriodPreset(PeriodPreset.THIS_MONTH) }
                        )
                    }

                    // Formas de Pagamento selecionadas
                    selectedMethods.forEach { code ->
                        val label = PaymentMethodMatcher.resolveLabel(code, paymentMethodsList)
                        ActiveFilterChip(
                            label = label,
                            testTag = "active_method_chip_$code",
                            onRemove = { viewModel.togglePaymentMethodFilter(code) }
                        )
                    }

                    // Categorias selecionadas
                    selectedCategories.forEach { catId ->
                        val cat = categoriesById[catId]
                        val label = cat?.let { "${resolveCategoryEmoji(it)} ${it.name}" } ?: "Cat #$catId"
                        ActiveFilterChip(
                            label = label,
                            onRemove = { viewModel.toggleCategoryFilter(catId) }
                        )
                    }

                    // Cartão selecionado
                    selectedCardId?.let { cardId ->
                        val card = creditCardsById[cardId]
                        val label = card?.name ?: "Cartão"
                        ActiveFilterChip(
                            label = "💳 $label",
                            onRemove = { viewModel.toggleCreditCardFilter(cardId) }
                        )
                    }

                    // Faixa de valor
                    if (minAmount != null || maxAmount != null) {
                        val minStr = minAmount?.let { MoneyFormatter.formatDouble(it) } ?: "R$ 0"
                        val maxStr = maxAmount?.let { MoneyFormatter.formatDouble(it) } ?: "∞"
                        ActiveFilterChip(
                            label = "$minStr - $maxStr",
                            onRemove = { viewModel.setAmountRange(null, null) }
                        )
                    }

                    // Flags adicionais
                    if (onlyInstallments) {
                        ActiveFilterChip(label = "Parceladas", onRemove = { viewModel.toggleOnlyInstallments() })
                    }
                    if (onlyRecurring) {
                        ActiveFilterChip(label = "Recorrentes", onRemove = { viewModel.toggleOnlyRecurring() })
                    }
                    if (onlySplit) {
                        ActiveFilterChip(label = "Divididas", onRemove = { viewModel.toggleOnlySplit() })
                    }
                }
            }
        }

        // 4. Financial Summary Card (Bank Statement style)
        item(key = "tx_summary_card") {
            if (paymentMethodSummary.isFilteredByMethod) {
                PaymentMethodSummaryCard(
                    summary = paymentMethodSummary,
                    hidden = hidden,
                    onClearMethodFilter = { viewModel.clearPaymentMethodFilter() }
                )
            } else {
                ExtratoSummaryCard(
                    totalExpenseCents = filteredExpensesList.sumOf { it.effectiveCents },
                    expensesCount = filteredExpensesList.size,
                    totalIncomeCents = filteredIncomesList.sumOf { it.effectiveCents },
                    incomesCount = filteredIncomesList.size,
                    typeFilter = typeFilter,
                    hidden = hidden,
                    hasActiveFilters = hasActiveFilters
                )
            }
        }

        // 5. Timeline de Movimentações
        if (isDataSyncBusy) {
            item(key = "tx_sync_skeleton") {
                Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShimmerSkeletonCard(heightDp = 68)
                    ShimmerSkeletonCard(heightDp = 68)
                    ShimmerSkeletonCard(heightDp = 68)
                }
            }
        } else if (organized.totalCount == 0) {
            item(key = "tx_empty") {
                EmptyStateCard(
                    modifier = Modifier.padding(top = 14.dp),
                    emoji = "📂",
                    title = if (hasActiveFilters) "Nenhum registro para este filtro" else "Sem movimentações no período",
                    description = if (hasActiveFilters) {
                        "Tente limpar os filtros ou selecionar outro período."
                    } else {
                        "Adicione um lançamento ou escolha outro mês."
                    },
                    actionLabel = if (hasActiveFilters) "Limpar filtros" else "Novo lançamento",
                    onActionClick = {
                        if (hasActiveFilters) {
                            viewModel.resetFilters()
                        } else {
                            onOpenQuickAdd()
                        }
                    }
                )
            }
        } else {
            // GRUPO A: Movimentações não fixas ordenadas por data decrescente
            if (organized.sortedNonFixed.isNotEmpty()) {
                organized.nonFixedGroupedByDay.forEach { (dayStartMillis, dayItems) ->
                    val dayNetCents = dayItems.sumOf { if (it.isExpense) -it.amountCents else it.amountCents }

                    item(key = "day_header_$dayStartMillis") {
                        DayExtratoHeader(
                            dayStartMillis = dayStartMillis,
                            dayNetCents = dayNetCents,
                            hidden = hidden
                        )
                    }

                    itemsIndexed(items = dayItems, key = { _, it -> it.stableKey }) { index, tx ->
                        val shape = groupedShape(index, dayItems.size)
                        val placement = Modifier.animateItem()
                        when (tx) {
                            is UnifiedTransactionItem.ExpenseEntry -> {
                                val exp = tx.expense
                                val cat = categoriesById[exp.categoryId]
                                val reminder = activeReminders[exp.canonicalReminderKey] ?: activeReminders[exp.id]
                                val splits = splitParticipantsByExpenseId[exp.id].orEmpty()
                                CompactTransactionExpenseRow(
                                    modifier = placement,
                                    shape = shape,
                                    showDivider = index > 0,
                                    expense = exp,
                                    catColor = parseCategoryColor(cat?.color, MaterialTheme.colorScheme.primary),
                                    categoryName = cat?.name ?: "Despesa",
                                    categoryEmoji = resolveCategoryEmoji(cat),
                                    activeReminder = reminder,
                                    splitParticipants = splits,
                                    onOpenSplitSettlement = if (splits.isNotEmpty()) {
                                        { settlementExpenseId = exp.id }
                                    } else null,
                                    onClick = { onEditExpense(exp) },
                                    onDelete = { expensePendingDelete = exp }
                                )
                            }
                            is UnifiedTransactionItem.IncomeEntry -> {
                                val inc = tx.income
                                val meta = resolveIncomeCategoryMeta(inc.category, incomeCategories)
                                CompactTransactionIncomeRow(
                                    modifier = placement,
                                    shape = shape,
                                    showDivider = index > 0,
                                    income = inc,
                                    categoryName = meta.displayName,
                                    categoryEmoji = meta.emoji,
                                    categoryColor = meta.color,
                                    onClick = { onEditIncome(inc) },
                                    onDelete = { incomePendingDelete = inc }
                                )
                            }
                        }
                    }
                }
            } else if (organized.sortedFixed.isEmpty()) {
                item(key = "non_fixed_empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Nenhuma movimentação avulsa para os filtros aplicados.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // GRUPO B: DESPESAS FIXAS (POSICIONAMENTO ESTRITO NO FINAL DA PÁGINA)
            if (organized.sortedFixed.isNotEmpty()) {
                item(key = "fixed_expenses_section_header") {
                    val totalFixedCents = organized.sortedFixed.sumOf { it.amountCents }
                    FixedExpensesSectionHeader(
                        totalFixedCents = totalFixedCents,
                        totalFixedCount = organized.totalFixedCount,
                        hidden = hidden
                    )
                }

                itemsIndexed(items = organized.sortedFixed, key = { _, it -> it.stableKey }) { index, tx ->
                    if (tx is UnifiedTransactionItem.ExpenseEntry) {
                        val exp = tx.expense
                        val cat = categoriesById[exp.categoryId]
                        val reminder = activeReminders[exp.canonicalReminderKey] ?: activeReminders[exp.id]
                        val splits = splitParticipantsByExpenseId[exp.id].orEmpty()
                        CompactTransactionExpenseRow(
                            modifier = Modifier.animateItem(),
                            shape = groupedShape(index, organized.sortedFixed.size),
                            showDivider = index > 0,
                            expense = exp,
                            catColor = parseCategoryColor(cat?.color, MaterialTheme.colorScheme.primary),
                            categoryName = cat?.name ?: "Despesa",
                            categoryEmoji = resolveCategoryEmoji(cat),
                            activeReminder = reminder,
                            splitParticipants = splits,
                            isFixedSectionItem = true,
                            onOpenSplitSettlement = if (splits.isNotEmpty()) {
                                { settlementExpenseId = exp.id }
                            } else null,
                            onClick = { onEditExpense(exp) },
                            onDelete = { expensePendingDelete = exp }
                        )
                    }
                }
            }
        }
    }

    // Modal BottomSheet de Filtros Completos
    if (showFilterSheet) {
        TransactionsFilterModalSheet(
            typeFilter = typeFilter,
            classificationFilter = classificationFilter,
            periodPreset = periodPreset,
            periodStartMillis = periodStart,
            periodEndMillis = periodEnd,
            minAmount = minAmount,
            maxAmount = maxAmount,
            selectedMethods = selectedMethods,
            selectedCategories = selectedCategories,
            selectedCardId = selectedCardId,
            paymentMethods = paymentMethodsList,
            categories = categories,
            creditCards = creditCards,
            onSelectType = { viewModel.setTransactionTypeFilter(it) },
            onSelectClassification = { viewModel.setFixedClassificationFilter(it) },
            onSelectPeriodPreset = { viewModel.setPeriodPreset(it) },
            onApplyCustomPeriod = { start, end -> viewModel.setPeriodRange(start, end) },
            onApplyAmountRange = { min, max -> viewModel.setAmountRange(min, max) },
            onToggleMethod = { viewModel.togglePaymentMethodFilter(it) },
            onToggleCategory = { viewModel.toggleCategoryFilter(it) },
            onToggleCard = { viewModel.toggleCreditCardFilter(it) },
            onResetAll = { viewModel.resetFilters() },
            onDismiss = { showFilterSheet = false }
        )
    }

    expensePendingDelete?.let { exp ->
        DeleteExpenseDialog(
            expense = exp,
            onDeleteOne = { viewModel.deleteExpense(exp.id); expensePendingDelete = null },
            onDeletePlan = { planId -> viewModel.deleteFullInstallmentPlan(planId); expensePendingDelete = null },
            onDismiss = { expensePendingDelete = null }
        )
    }

    incomePendingDelete?.let { inc ->
        DeleteIncomeDialog(
            income = inc,
            onDelete = { viewModel.deleteIncome(inc.id); incomePendingDelete = null },
            onDismiss = { incomePendingDelete = null }
        )
    }

    // Split Settlement Dialog
    val activeSettlementExpense = remember(allExpenses, settlementExpenseId) {
        settlementExpenseId?.let { id -> allExpenses.find { it.id == id } }
    }
    activeSettlementExpense?.let { exp ->
        val splits = splitParticipantsByExpenseId[exp.id].orEmpty()
        if (splits.isNotEmpty()) {
            SplitSettlementDialog(
                expense = exp,
                participants = splits,
                hidden = hidden,
                onToggleSettled = { participantId, settled ->
                    viewModel.setSplitParticipantSettled(participantId, settled)
                },
                onDismiss = { settlementExpenseId = null }
            )
        }
    }
}

/** Busca e filtros numa linha só; o selo mostra quantos filtros estão ativos. */
@Composable
private fun SearchAndFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    activeFilterCount: Int,
    onOpenFilters: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            modifier = Modifier.weight(1f).testTag("transactions_search_input"),
            decorationBox = { field ->
                Row(
                    Modifier
                        .height(46.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(scheme.surface)
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text("Buscar no extrato", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1)
                        }
                        field()
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Filled.Cancel, contentDescription = "Limpar busca", tint = scheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
                        }
                    }
                }
            }
        )
        val active = activeFilterCount > 0
        Row(
            Modifier
                .height(46.dp)
                .widthIn(min = 46.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (active) scheme.primaryContainer else scheme.surface)
                .clickable(role = Role.Button, onClick = onOpenFilters)
                .semantics { contentDescription = if (active) "Filtros, $activeFilterCount ativos" else "Filtros" }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            val tint = if (active) scheme.onPrimaryContainer else scheme.onSurface
            Icon(Icons.Filled.Tune, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
            if (active) Text("$activeFilterCount", style = MaterialTheme.typography.titleSmall, color = tint)
        }
    }
}

/** Filtro ativo; tocar remove. */
@Composable
private fun ActiveFilterChip(
    label: String,
    onRemove: () -> Unit,
    testTag: String? = null
) {
    val ink = MaterialTheme.colorScheme.onPrimaryContainer
    Row(
        modifier = Modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .height(36.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(onClickLabel = "Remover filtro $label", onClick = onRemove)
            .padding(start = 13.dp, end = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = ink)
        Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = ink.copy(alpha = 0.7f)
        )
    }
}

/** Dia e saldo do dia, acima do grupo de lançamentos. */
@Composable
private fun DayExtratoHeader(
    dayStartMillis: Long,
    dayNetCents: Long,
    hidden: Boolean
) {
    val label = remember(dayStartMillis) {
        val friendly = PtBrDateUtils.formatFriendlyDay(dayStartMillis)
        val date = PtBrDateUtils.formatDayMonthShort(dayStartMillis)
        "${if (friendly == date) PtBrDateUtils.formatWeekday(dayStartMillis) else friendly}, $date"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp, bottom = 8.dp, start = 6.dp, end = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = MoneyFormatter.formatCents(dayNetCents, hidden, showPlusSign = dayNetCents > 0L),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Composable público preservado para compatibilidade com MainActivity e testes.
 */
@Composable
fun TransactionExpenseCard(
    expense: Expense,
    catColor: Color,
    categoryName: String,
    categoryEmoji: String = "💰",
    activeReminder: ExpenseReminder? = null,
    splitParticipants: List<ExpenseSplitParticipant> = emptyList(),
    isFixedSectionItem: Boolean = false,
    onOpenSplitSettlement: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    CompactTransactionExpenseRow(
        expense = expense,
        catColor = catColor,
        categoryName = categoryName,
        categoryEmoji = categoryEmoji,
        activeReminder = activeReminder,
        splitParticipants = splitParticipants,
        isFixedSectionItem = isFixedSectionItem,
        onOpenSplitSettlement = onOpenSplitSettlement,
        onClick = onClick ?: {},
        onDelete = onDelete
    )
}

/** Despesa no extrato. Deslizar para a esquerda ou segurar oferece excluir. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactTransactionExpenseRow(
    expense: Expense,
    catColor: Color,
    categoryName: String,
    categoryEmoji: String,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(GroupCornerRadius),
    showDivider: Boolean = false,
    activeReminder: ExpenseReminder? = null,
    splitParticipants: List<ExpenseSplitParticipant> = emptyList(),
    isFixedSectionItem: Boolean = false,
    onOpenSplitSettlement: (() -> Unit)? = null,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current

    val paymentShortLabel = when (expense.paymentMethod) {
        "credit_card" -> expense.creditCardName ?: "Crédito"
        "pix_debit" -> "PIX"
        "pix" -> "PIX"
        "debito", "debit" -> "Débito"
        "boleto" -> "Boleto"
        "cash" -> "Dinheiro"
        "poli" -> "Poli"
        "mainha" -> "Mainha"
        else -> expense.paymentMethod
    }
    val details = buildList {
        add(categoryName)
        add(paymentShortLabel)
        if (isFixedSectionItem) {
            add(PtBrDateUtils.formatDayMonthShort(expense.date))
        } else if (expense.isInstallment && expense.currentInstallment != null && expense.currentInstallment > 1) {
            add("comprado em ${PtBrDateUtils.formatDayMonthShort(expense.originalDate)}")
        }
    }.joinToString(" · ")

    SwipeToDeleteRow(
        deleteLabel = "Excluir despesa ${expense.description}",
        onClick = onClick,
        onDelete = onDelete,
        shape = shape,
        modifier = modifier.testTag("expense_card_${expense.id}")
    ) {
        if (showDivider) InsetDivider(startIndent = 68.dp)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            TransactionRow(
                emoji = categoryEmoji,
                badgeColor = catColor,
                title = expense.description,
                subtitle = details,
                amount = MoneyFormatter.formatCents(-expense.effectiveCents, hidden),
                amountColor = MaterialTheme.colorScheme.onSurface
            )

            // Metadados discretos em linha única
            val showFixedBadge = expense.isFixed && !isFixedSectionItem
            val hasInstallment = expense.isInstallment && expense.currentInstallment != null && expense.totalInstallments != null
            val hasMultiSplit = splitParticipants.isNotEmpty()
            val hasReminder = activeReminder != null && activeReminder.isEnabled

            if (showFixedBadge || hasInstallment || expense.isRecurring || hasMultiSplit || !expense.splitWithPerson.isNullOrBlank() || hasReminder || !expense.invoiceName.isNullOrBlank()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(start = 52.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!expense.invoiceName.isNullOrBlank()) {
                        CompactPillBadge(
                            text = "Na fatura: ${expense.invoiceName}",
                            containerColor = financeColors.subtleSurface,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (hasInstallment) {
                        CompactPillBadge(
                            text = "${expense.currentInstallment}/${expense.totalInstallments}",
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    if (showFixedBadge) {
                        CompactPillBadge(
                            text = "Fixa",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.testTag("expense_fixed_badge_${expense.id}")
                        )
                    }
                    if (expense.isRecurring) {
                        CompactPillBadge(
                            text = "Recorrente",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    if (hasMultiSplit) {
                        val splitSummary = ExpenseSplitCalculator.summarize(expense.effectiveCents, splitParticipants)
                        val splitLabel = if (splitSummary.isAllSettled) {
                            "Dividido · acertado"
                        } else {
                            "Dividido · faltam ${MoneyFormatter.formatCents(splitSummary.pendingReimbursementCents, hidden)}"
                        }
                        CompactPillBadge(
                            text = splitLabel,
                            containerColor = if (splitSummary.isAllSettled) financeColors.incomeContainer else MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = if (splitSummary.isAllSettled) financeColors.onIncomeContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier
                                .then(if (onOpenSplitSettlement != null) Modifier.clickable(onClick = onOpenSplitSettlement) else Modifier)
                                .testTag("expense_split_badge_${expense.id}")
                        )
                    } else if (!expense.splitWithPerson.isNullOrBlank()) {
                        CompactPillBadge(
                            text = "Dividido: ${expense.splitWithPerson}",
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                    if (hasReminder && activeReminder != null) {
                        CompactPillBadge(
                            text = "Dia ${activeReminder.reminderDay}",
                            containerColor = financeColors.warningContainer.copy(alpha = 0.7f),
                            contentColor = financeColors.onWarningContainer,
                            modifier = Modifier.testTag("expense_reminder_badge_${expense.id}")
                        )
                    }
                }
            }
        }
    }
}

/** Receita no extrato, com os mesmos gestos da despesa. */
@Composable
private fun CompactTransactionIncomeRow(
    income: Income,
    categoryName: String,
    categoryEmoji: String,
    categoryColor: Color,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(GroupCornerRadius),
    showDivider: Boolean = false,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    SwipeToDeleteRow(
        deleteLabel = "Excluir receita ${income.description}",
        onClick = onClick,
        onDelete = onDelete,
        shape = shape,
        modifier = modifier.testTag("income_card_${income.id}")
    ) {
        if (showDivider) InsetDivider(startIndent = 68.dp)
        TransactionRow(
            emoji = categoryEmoji,
            badgeColor = categoryColor,
            title = income.description,
            subtitle = if (income.isRecurring) "$categoryName · Recorrente" else categoryName,
            amount = MoneyFormatter.formatCents(income.effectiveCents, LocalValuesHidden.current, showPlusSign = true),
            amountColor = LocalFinanceColors.current.income,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
    }
}

/**
 * Pill badge compacto para tags secundárias (Parcelas, Lembrete, etc).
 */
@Composable
private fun CompactPillBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

/** Cabeçalho das fixas, sempre no fim da lista e com subtotal próprio. */
@Composable
private fun FixedExpensesSectionHeader(
    totalFixedCents: Long,
    totalFixedCount: Int,
    hidden: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 30.dp, bottom = 8.dp, start = 6.dp, end = 6.dp)
            .testTag("fixed_expenses_section_header"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "FIXAS E RECORRENTES",
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.04.em),
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = "$totalFixedCount",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = MoneyFormatter.formatCents(-totalFixedCents, hidden),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Totais do que está na tela. */
@Composable
private fun ExtratoSummaryCard(
    totalExpenseCents: Long,
    expensesCount: Int,
    totalIncomeCents: Long,
    incomesCount: Int,
    typeFilter: TransactionTypeFilter,
    hidden: Boolean,
    hasActiveFilters: Boolean
) {
    val showExpenses = typeFilter != TransactionTypeFilter.INCOMES
    val showIncomes = typeFilter != TransactionTypeFilter.EXPENSES &&
        (totalIncomeCents > 0L || typeFilter == TransactionTypeFilter.INCOMES)
    val count = (if (showExpenses) expensesCount else 0) +
        (if (typeFilter != TransactionTypeFilter.EXPENSES) incomesCount else 0)

    SummarySurface("general_transactions_summary_card") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (showExpenses) {
                SummaryFigure(
                    label = "Saiu",
                    value = MoneyFormatter.formatCents(-totalExpenseCents, hidden),
                    color = MaterialTheme.colorScheme.onSurface,
                    tag = "general_summary_expense_total",
                    modifier = Modifier.weight(1f)
                )
            }
            if (showIncomes) {
                SummaryFigure(
                    label = "Entrou",
                    value = MoneyFormatter.formatCents(totalIncomeCents, hidden, showPlusSign = true),
                    color = LocalFinanceColors.current.income,
                    tag = "general_summary_income_total",
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Text(
            text = "$count ${if (count == 1) "registro" else "registros"}" + if (hasActiveFilters) " com estes filtros" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Total de uma forma de pagamento filtrada. */
@Composable
private fun PaymentMethodSummaryCard(
    summary: PaymentMethodSummary,
    hidden: Boolean,
    onClearMethodFilter: () -> Unit
) {
    SummarySurface("payment_method_summary_card") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SummaryFigure(
                label = "Saiu em ${summary.methodLabel}",
                value = MoneyFormatter.formatCents(-summary.totalExpenseCents, hidden),
                color = MaterialTheme.colorScheme.onSurface,
                tag = "general_summary_expense_total",
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onClearMethodFilter) {
                Icon(
                    imageVector = Icons.Filled.Cancel,
                    contentDescription = "Limpar filtro de forma de pagamento",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Text(
            text = "${summary.count} ${if (summary.count == 1) "despesa" else "despesas"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SummarySurface(tag: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(GroupCornerRadius))
            .background(MaterialTheme.colorScheme.surface)
            .testTag(tag)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun SummaryFigure(label: String, value: String, color: Color, tag: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.titleLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag(tag))
    }
}

/**
 * Modal BottomSheet completo com todos os critérios de filtro:
 * - Período presets (Hoje, 7 dias, 30 dias, Este mês, Mês anterior, Histórico completo, Personalizado).
 * - Tipo de movimentação (Todas, Despesas, Receitas).
 * - Classificação (Todas, Não fixas, Despesas fixas).
 * - Formas de pagamento (carregadas dinamicamente).
 * - Categorias (carregadas dinamicamente com emoji).
 * - Cartões de crédito.
 * - Faixa de valores (Mínimo e Máximo R$).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TransactionsFilterModalSheet(
    typeFilter: TransactionTypeFilter,
    classificationFilter: FixedClassificationFilter,
    periodPreset: PeriodPreset,
    periodStartMillis: Long?,
    periodEndMillis: Long?,
    minAmount: Double?,
    maxAmount: Double?,
    selectedMethods: Set<String>,
    selectedCategories: Set<Long>,
    selectedCardId: Long?,
    paymentMethods: List<PaymentMethodConfig>,
    categories: List<Category>,
    creditCards: List<CreditCard>,
    onSelectType: (TransactionTypeFilter) -> Unit,
    onSelectClassification: (FixedClassificationFilter) -> Unit,
    onSelectPeriodPreset: (PeriodPreset) -> Unit,
    onApplyCustomPeriod: (Long?, Long?) -> Unit,
    onApplyAmountRange: (Double?, Double?) -> Unit,
    onToggleMethod: (String) -> Unit,
    onToggleCategory: (Long) -> Unit,
    onToggleCard: (Long) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var customStartText by remember { mutableStateOf(periodStartMillis?.let { PtBrDateUtils.formatDdMmYyyy(it) } ?: "") }
    var customEndText by remember { mutableStateOf(periodEndMillis?.let { PtBrDateUtils.formatDdMmYyyy(it) } ?: "") }
    var minText by remember { mutableStateOf(minAmount?.let { String.format("%.2f", it).replace(".", ",") } ?: "") }
    var maxText by remember { mutableStateOf(maxAmount?.let { String.format("%.2f", it).replace(".", ",") } ?: "") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.statusBarsPadding().padding(top = 6.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Filtros",
                    style = MaterialTheme.typography.headlineSmall
                )
                TextButton(onClick = onResetAll) {
                    Text("Limpar")
                }
            }

            // 1. Período
            Text("Período", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val presets = listOf(
                    PeriodPreset.THIS_MONTH to "Este mês",
                    PeriodPreset.TODAY to "Hoje",
                    PeriodPreset.LAST_7_DAYS to "Últimos 7 dias",
                    PeriodPreset.LAST_30_DAYS to "Últimos 30 dias",
                    PeriodPreset.PREVIOUS_MONTH to "Mês anterior",
                    PeriodPreset.ALL_HISTORY to "Histórico completo",
                    PeriodPreset.CUSTOM to "Personalizado"
                )
                presets.forEach { (preset, label) ->
                    FilterChip(
                        selected = periodPreset == preset,
                        onClick = { onSelectPeriodPreset(preset) },
                        label = { Text(label) }
                    )
                }
            }

            // Custom Range inputs (if CUSTOM selected)
            if (periodPreset == PeriodPreset.CUSTOM) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customStartText,
                        onValueChange = {
                            customStartText = it
                            val parsedStart = PtBrDateUtils.parseDdMmYyyy(it)
                            val parsedEnd = PtBrDateUtils.parseDdMmYyyy(customEndText)
                            onApplyCustomPeriod(parsedStart, parsedEnd)
                        },
                        label = { Text("Início (DD-MM-AAAA)") },
                        placeholder = { Text("01-11-2026") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = customEndText,
                        onValueChange = {
                            customEndText = it
                            val parsedStart = PtBrDateUtils.parseDdMmYyyy(customStartText)
                            val parsedEnd = PtBrDateUtils.parseDdMmYyyy(it)
                            onApplyCustomPeriod(parsedStart, parsedEnd)
                        },
                        label = { Text("Fim (DD-MM-AAAA)") },
                        placeholder = { Text("30-11-2026") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 2. Tipo de Movimentação
            Text("Tipo de movimentação", style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val types = listOf(
                    TransactionTypeFilter.ALL to "Todas",
                    TransactionTypeFilter.EXPENSES to "Despesas",
                    TransactionTypeFilter.INCOMES to "Receitas"
                )
                types.forEachIndexed { idx, (f, label) ->
                    SegmentedButton(
                        selected = typeFilter == f,
                        onClick = { onSelectType(f) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = types.size)
                    ) {
                        Text(label, fontSize = 12.sp)
                    }
                }
            }

            // 3. Classificação das Movimentações
            Text("Classificação", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val classifications = listOf(
                    FixedClassificationFilter.ALL to "Todas",
                    FixedClassificationFilter.ONLY_NON_FIXED to "Não fixas (dia a dia)",
                    FixedClassificationFilter.ONLY_FIXED to "Fixas e recorrentes"
                )
                classifications.forEach { (cf, label) ->
                    FilterChip(
                        selected = classificationFilter == cf,
                        onClick = { onSelectClassification(cf) },
                        label = { Text(label) }
                    )
                }
            }

            // 4. Formas de Pagamento (Carregadas dinamicamente)
            Text("Forma de pagamento", style = MaterialTheme.typography.titleSmall)
            val availableMethods = remember(paymentMethods) {
                if (paymentMethods.isNotEmpty()) {
                    paymentMethods.map { it.code to it.label }
                } else {
                    listOf(
                        "pix_debit" to "PIX / Débito",
                        "credit_card" to "Crédito",
                        "poli" to "Poli",
                        "mainha" to "Mainha"
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableMethods.forEach { (code, label) ->
                    FilterChip(
                        selected = selectedMethods.contains(code),
                        onClick = { onToggleMethod(code) },
                        label = { Text(label) },
                        modifier = Modifier.testTag("filter_method_chip_$code")
                    )
                }
            }

            // 5. Categorias
            if (categories.isNotEmpty()) {
                Text("Categorias", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = selectedCategories.contains(cat.id),
                            onClick = { onToggleCategory(cat.id) },
                            label = { Text("${resolveCategoryEmoji(cat)} ${cat.name}", fontSize = 12.sp) }
                        )
                    }
                }
            }

            // 6. Cartões de Crédito
            if (creditCards.isNotEmpty()) {
                Text("Cartão", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    creditCards.forEach { card ->
                        FilterChip(
                            selected = selectedCardId == card.id,
                            onClick = { onToggleCard(card.id) },
                            label = { Text("💳 ${card.name}", fontSize = 12.sp) }
                        )
                    }
                }
            }

            // 7. Faixa de Valor
            Text("Faixa de valor (R$)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = minText,
                    onValueChange = {
                        minText = it
                        val parsedMin = it.replace(",", ".").toDoubleOrNull()
                        val parsedMax = maxText.replace(",", ".").toDoubleOrNull()
                        onApplyAmountRange(parsedMin, parsedMax)
                    },
                    label = { Text("Mínimo") },
                    placeholder = { Text("0,00") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = maxText,
                    onValueChange = {
                        maxText = it
                        val parsedMin = minText.replace(",", ".").toDoubleOrNull()
                        val parsedMax = it.replace(",", ".").toDoubleOrNull()
                        onApplyAmountRange(parsedMin, parsedMax)
                    },
                    label = { Text("Máximo") },
                    placeholder = { Text("500,00") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            // Ações: Fechar / Aplicar
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text("Ver resultados", style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}
