package com.example.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.example.ui.designsystem.BudgetStatusBar
import com.example.ui.designsystem.rememberAnimatedCents
import com.example.ui.theme.FinanceMotion
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.enterOnce
import com.example.ui.theme.pressScale
import kotlin.math.abs
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.database.Budget
import com.example.database.CreditCard
import com.example.database.Expense
import com.example.database.Income
import com.example.database.effectiveCents
import com.example.domain.FutureMonthProjection
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.ui.theme.LocalValuesHidden

private data class SavedPurchaseScenario(
    val id: String,
    val title: String,
    val totalCents: Long,
    val paymentMethod: String,
    val cardName: String,
    val installments: Int,
    val firstMonth: String
)

private const val PURCHASE_SCENARIOS_PREFS = "purchase_impact_scenarios"
private const val PURCHASE_SCENARIOS_KEY = "saved_scenarios"

private fun readSavedScenarios(context: Context): List<SavedPurchaseScenario> = runCatching {
    val raw = context.getSharedPreferences(PURCHASE_SCENARIOS_PREFS, Context.MODE_PRIVATE)
        .getString(PURCHASE_SCENARIOS_KEY, "[]") ?: "[]"
    val array = JSONArray(raw)
    (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        SavedPurchaseScenario(
            id = item.optString("id"), title = item.optString("title"),
            totalCents = item.optLong("totalCents"), paymentMethod = item.optString("paymentMethod"),
            cardName = item.optString("cardName"), installments = item.optInt("installments", 1),
            firstMonth = item.optString("firstMonth")
        )
    }
}.getOrDefault(emptyList())

private fun writeSavedScenarios(context: Context, scenarios: List<SavedPurchaseScenario>) {
    val array = JSONArray()
    scenarios.forEach { scenario ->
        array.put(JSONObject().apply {
            put("id", scenario.id); put("title", scenario.title); put("totalCents", scenario.totalCents)
            put("paymentMethod", scenario.paymentMethod); put("cardName", scenario.cardName)
            put("installments", scenario.installments); put("firstMonth", scenario.firstMonth)
        })
    }
    context.getSharedPreferences(PURCHASE_SCENARIOS_PREFS, Context.MODE_PRIVATE)
        .edit().putString(PURCHASE_SCENARIOS_KEY, array.toString()).apply()
}

private data class ImpactMonth(
    val month: String,
    val baseIncome: Long,
    val baseExpenses: Long,
    val added: Long
) {
    val baseFree: Long get() = baseIncome - baseExpenses
    val projectedFree: Long get() = baseFree - added
}

@Composable
fun PurchaseImpactSimulatorDialog(
    selectedMonth: String,
    expenses: List<Expense>,
    incomes: List<Income>,
    cards: List<CreditCard>,
    budgets: List<Budget>,
    futureProjections: List<FutureMonthProjection>,
    onDismiss: () -> Unit
) {
    val hidden = LocalValuesHidden.current
    val context = LocalContext.current
    val savedScenarios = remember { androidx.compose.runtime.mutableStateListOf<SavedPurchaseScenario>().apply { addAll(readSavedScenarios(context)) } }
    var description by remember { mutableStateOf("") }
    var amountInput by remember { mutableStateOf("") }
    var paymentMethod by remember { mutableStateOf("credit_card") }
    var installmentCount by remember { mutableIntStateOf(1) }
    var selectedCardId by remember { mutableStateOf(cards.firstOrNull()?.id) }
    var cardMenuExpanded by remember { mutableStateOf(false) }
    val amountCents = remember(amountInput) { MoneyFormatter.parseFlexibleToCents(amountInput) ?: 0L }
    val selectedCard = cards.firstOrNull { it.id == selectedCardId }
    val firstMonth = remember(paymentMethod, selectedCard, selectedMonth) {
        if (paymentMethod == "credit_card") {
            val parts = selectedMonth.split("-")
            val calendar = Calendar.getInstance()
            if (parts.size == 2) {
                val year = parts[0].toIntOrNull()
                val month = parts[1].toIntOrNull()
                if (year != null && month != null && month in 1..12) {
                    val day = calendar.get(Calendar.DAY_OF_MONTH)
                    calendar.set(Calendar.YEAR, year)
                    calendar.set(Calendar.MONTH, month - 1)
                    calendar.set(Calendar.DAY_OF_MONTH, minOf(day, calendar.getActualMaximum(Calendar.DAY_OF_MONTH)))
                }
            }
            PtBrDateUtils.allocatedMonth(calendar.timeInMillis, "credit_card", selectedCard?.closingDay)
        } else selectedMonth
    }
    val installments = remember(amountCents, installmentCount) {
        if (amountCents > 0L) MoneyFormatter.splitTotalAcrossInstallments(amountCents, installmentCount.coerceIn(1, 48)) else emptyList()
    }
    val impactByMonth = remember(firstMonth, installments) {
        installments.mapIndexed { index, cents ->
            PtBrDateUtils.shiftYearMonth(firstMonth, index) to cents
        }.groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.sum() }
    }
    val months = remember(selectedMonth, expenses, incomes, futureProjections, impactByMonth) {
        val projectionMap = futureProjections.associateBy { it.yearMonth }
        (0..12).map { offset ->
            val month = PtBrDateUtils.shiftYearMonth(selectedMonth, offset)
            val baseIncome: Long
            val baseExpenses: Long
            if (offset == 0) {
                baseIncome = incomes.filter { it.month == month }.sumOf { it.effectiveCents }
                baseExpenses = expenses.filter { it.month == month }.sumOf { it.effectiveCents }
            } else {
                val projection = projectionMap[month]
                baseIncome = projection?.projectedIncomeCents ?: incomes.filter { it.month == month }.sumOf { it.effectiveCents }
                baseExpenses = projection?.totalProjectedExpensesCents ?: expenses.filter { it.month == month }.sumOf { it.effectiveCents }
            }
            ImpactMonth(month, baseIncome, baseExpenses, impactByMonth[month] ?: 0L)
        }
    }
    val firstImpact = months.firstOrNull { it.added > 0L }
    val globalBudget = firstImpact?.let { impact ->
        budgets.firstOrNull { it.categoryId == null && it.yearMonth == impact.month }
            ?: budgets.firstOrNull { it.categoryId == null && it.yearMonth == "ALL" }
    }
    val firstInvoiceMonth = impactByMonth.keys.minOrNull()
    val invoiceAdded = firstInvoiceMonth?.let { impactByMonth[it] } ?: 0L
    val existingInvoice = if (paymentMethod == "credit_card") expenses.filter { expense ->
        expense.month == firstInvoiceMonth && (selectedCard?.let { card ->
            expense.creditCardId == card.id || (expense.creditCardId == null && expense.creditCardName.equals(card.name, true))
        } ?: (expense.creditCardId == null && expense.creditCardName.isNullOrBlank()))
    }.sumOf { it.effectiveCents } else 0L
    val invoiceAfter = runCatching { Math.addExact(existingInvoice, invoiceAdded) }.getOrNull()

    val palette = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val animatedAmount = rememberAnimatedCents(amountCents)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.94f).enterOnce(0, stepDelayMs = 0),
            shape = RoundedCornerShape(30.dp),
            color = scheme.background
        ) {
            Column(Modifier.fillMaxSize()) {
                // ── Cabeçalho com gradiente da marca ──────────────────────────────
                Box(
                    Modifier.fillMaxWidth()
                        .background(Brush.linearGradient(listOf(palette.heroStart, palette.heroEnd)))
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    listOf(palette.heroGlow.copy(alpha = 0.5f), Color.Transparent),
                                    center = Offset(size.width * 0.95f, 0f), radius = size.width * 0.6f
                                ),
                                radius = size.width * 0.6f, center = Offset(size.width * 0.95f, 0f)
                            )
                        }
                        .padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 20.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) { Icon(Icons.Filled.ShoppingBag, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Simulador de compras", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                                Text("Veja o impacto antes de assumir a compra.", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.78f))
                            }
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = "Fechar", tint = Color.White)
                            }
                        }
                        Column(Modifier.padding(end = 12.dp)) {
                            Text(
                                description.ifBlank { "Valor da compra" },
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.75f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                MoneyFormatter.formatCents(animatedAmount, hidden),
                                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = Color.White
                            )
                            AnimatedVisibility(
                                visible = amountCents > 0L && installmentCount > 1 && paymentMethod == "credit_card",
                                enter = expandVertically(FinanceMotion.snappy()) + fadeIn(),
                                exit = shrinkVertically(FinanceMotion.snappy()) + fadeOut()
                            ) {
                                Text(
                                    "${installmentCount}x de ${MoneyFormatter.formatCents(installments.firstOrNull() ?: 0L, hidden)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Color.White.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // ── Detalhes da compra ────────────────────────────────────────
                    SimSection(title = "Detalhes da compra", index = 1) {
                        OutlinedTextField(
                            value = description, onValueChange = { description = it },
                            label = { Text("O que você pretende comprar?") }, singleLine = true,
                            leadingIcon = { Icon(Icons.Filled.Edit, null, modifier = Modifier.size(20.dp)) },
                            shape = RoundedCornerShape(16.dp),
                            colors = simFieldColors(),
                            modifier = Modifier.fillMaxWidth().testTag("purchase_sim_description")
                        )
                        OutlinedTextField(
                            value = amountInput, onValueChange = { amountInput = it.filter { ch -> ch.isDigit() || ch == ',' || ch == '.' } },
                            label = { Text("Valor total (R$)") }, singleLine = true,
                            leadingIcon = { Icon(Icons.Filled.Payments, null, modifier = Modifier.size(20.dp)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            shape = RoundedCornerShape(16.dp),
                            colors = simFieldColors(),
                            modifier = Modifier.fillMaxWidth().testTag("purchase_sim_amount")
                        )
                    }

                    // ── Forma de pagamento ───────────────────────────────────────
                    SimSection(title = "Forma de pagamento", index = 2) {
                        SimSegmentedToggle(
                            options = listOf("credit_card" to "Cartão", "pix_debit" to "Pix / Débito"),
                            icons = listOf(Icons.Filled.CreditCard, Icons.Filled.Bolt),
                            selected = paymentMethod,
                            onSelect = { paymentMethod = it; installmentCount = 1 }
                        )
                        AnimatedVisibility(
                            visible = paymentMethod == "credit_card",
                            enter = expandVertically(FinanceMotion.snappy()) + fadeIn(FinanceMotion.fadeIn()),
                            exit = shrinkVertically(FinanceMotion.snappy()) + fadeOut(FinanceMotion.fadeOut())
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box {
                                    val cardAccent = parseCategoryColor(selectedCard?.color, scheme.primary)
                                    Surface(
                                        onClick = { cardMenuExpanded = true },
                                        shape = RoundedCornerShape(16.dp),
                                        color = palette.subtleSurface,
                                        border = BorderStroke(1.dp, palette.cardBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(cardAccent.copy(alpha = 0.18f)),
                                                contentAlignment = Alignment.Center
                                            ) { Icon(Icons.Filled.CreditCard, null, tint = cardAccent, modifier = Modifier.size(18.dp)) }
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text("Cartão", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                                                Text(selectedCard?.name ?: "Selecionar cartão", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                            }
                                            Icon(Icons.Filled.ExpandMore, null, tint = scheme.onSurfaceVariant)
                                        }
                                    }
                                    DropdownMenu(expanded = cardMenuExpanded, onDismissRequest = { cardMenuExpanded = false }) {
                                        cards.forEach { card ->
                                            DropdownMenuItem(text = { Text(card.name) }, onClick = { selectedCardId = card.id; cardMenuExpanded = false })
                                        }
                                    }
                                }
                                Text("Parcelamento", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                ) {
                                    listOf(1, 2, 3, 6, 10, 12).forEach { count ->
                                        SimPill(
                                            text = if (count == 1) "À vista" else "${count}x",
                                            selected = installmentCount == count,
                                            onClick = { installmentCount = count }
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Filled.CalendarMonth, null, tint = scheme.primary, modifier = Modifier.size(16.dp))
                                    Text(
                                        "A primeira parcela entra em ${PtBrDateUtils.formatMonthYearLong(firstMonth)} conforme o fechamento configurado.",
                                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    // ── Impacto no planejamento ─────────────────────────────────
                    SimSection(title = "Impacto no planejamento", index = 3) {
                        AnimatedContent(
                            targetState = amountCents <= 0L,
                            transitionSpec = { (fadeIn(FinanceMotion.fadeIn()) + scaleIn(initialScale = 0.96f)).togetherWith(fadeOut(FinanceMotion.fadeOut())) },
                            label = "sim_impact_state"
                        ) { empty ->
                            if (empty) {
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(palette.subtleSurface).padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(Icons.Filled.Calculate, null, tint = scheme.primary)
                                    Text("Informe um valor válido para calcular o cenário.", color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    firstImpact?.let { impact ->
                                        val after = impact.projectedFree
                                        val overBudget = globalBudget != null && impact.baseExpenses + impact.added > globalBudget.limitCents
                                        val diagnosis = when {
                                            after < 0L -> "Atenção: o cenário deixa o mês no vermelho."
                                            overBudget -> "A compra ultrapassa o orçamento mensal configurado."
                                            else -> "A compra cabe no saldo projetado de ${PtBrDateUtils.formatMonthYearLong(impact.month)}, considerando os dados cadastrados."
                                        }
                                        val (bg, fg, icon) = when {
                                            after < 0L -> Triple(palette.expenseContainer, palette.onExpenseContainer, Icons.Filled.Error)
                                            overBudget -> Triple(palette.warningContainer, palette.onWarningContainer, Icons.Filled.Warning)
                                            else -> Triple(palette.incomeContainer, palette.onIncomeContainer, Icons.Filled.CheckCircle)
                                        }
                                        val animatedBg by animateColorAsState(bg, tween(350), label = "verdict_bg")
                                        val animatedAfter = rememberAnimatedCents(after)
                                        Column(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(animatedBg).padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
                                                Text(diagnosis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = fg)
                                            }
                                            Text("Saldo projetado após a compra", style = MaterialTheme.typography.labelMedium, color = fg.copy(alpha = 0.8f))
                                            Text(
                                                MoneyFormatter.formatCents(animatedAfter, hidden),
                                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
                                                color = fg
                                            )
                                            if (globalBudget != null) {
                                                BudgetStatusBar(
                                                    spentCents = impact.baseExpenses + impact.added,
                                                    limitCents = globalBudget.limitCents
                                                )
                                                Text(
                                                    "Orçamento: ${MoneyFormatter.formatCents(impact.baseExpenses + impact.added, hidden)} de ${MoneyFormatter.formatCents(globalBudget.limitCents, hidden)}",
                                                    style = MaterialTheme.typography.bodySmall, color = fg
                                                )
                                            }
                                        }
                                    }
                                    if (paymentMethod == "credit_card" && invoiceAfter != null) {
                                        val invoiceMonthLabel = firstInvoiceMonth?.let { PtBrDateUtils.formatMonthYearLong(it) } ?: "--"
                                        Row(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(palette.subtleSurface)
                                                .border(1.dp, palette.cardBorder, RoundedCornerShape(16.dp)).padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.ReceiptLong, null, tint = scheme.primary, modifier = Modifier.size(20.dp))
                                            Spacer(Modifier.width(10.dp))
                                            Text("Fatura estimada de $invoiceMonthLabel", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                            Text(MoneyFormatter.formatCents(invoiceAfter, hidden), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (amountCents > 0L) {
                        // ── Projeção mês a mês (gráfico + lista) ─────────────────
                        SimSection(title = "Projeção mês a mês", subtitle = "Saldo livre de cada mês após a compra", index = 4) {
                            ImpactBarsChart(months = months)
                            months.forEachIndexed { i, item ->
                                val label = PtBrDateUtils.formatMonthYearLong(item.month)
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (item.added > 0L) scheme.primary.copy(alpha = 0.06f) else Color.Transparent)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier.size(8.dp).clip(CircleShape)
                                            .background(if (item.added > 0L) scheme.primary else palette.divider)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "Saldo base ${MoneyFormatter.formatCents(item.baseFree, hidden)}${if (item.added > 0L) " • Compra +${MoneyFormatter.formatCents(item.added, hidden)}" else ""}",
                                            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        MoneyFormatter.formatCents(item.projectedFree, hidden),
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (item.projectedFree < 0L) palette.expense else scheme.onSurface
                                    )
                                }
                            }
                        }

                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(scheme.secondaryContainer.copy(alpha = 0.6f)).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Filled.Info, null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                            Text(
                                "Simulação temporária: nada foi lançado no extrato, nas faturas ou no banco de dados.",
                                style = MaterialTheme.typography.bodySmall, color = scheme.onSecondaryContainer
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val scenario = SavedPurchaseScenario(
                                    id = java.util.UUID.randomUUID().toString(),
                                    title = description.ifBlank { "Compra simulada" },
                                    totalCents = amountCents,
                                    paymentMethod = paymentMethod,
                                    cardName = selectedCard?.name.orEmpty(),
                                    installments = installmentCount,
                                    firstMonth = firstMonth
                                )
                                savedScenarios.add(0, scenario)
                                while (savedScenarios.size > 20) savedScenarios.removeAt(savedScenarios.lastIndex)
                                writeSavedScenarios(context, savedScenarios)
                            },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.5.dp, scheme.primary.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().height(52.dp).testTag("save_purchase_scenario")
                        ) {
                            Icon(Icons.Filled.BookmarkAdd, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Salvar cenário para comparar", fontWeight = FontWeight.SemiBold)
                        }
                    }

                    AnimatedVisibility(
                        visible = savedScenarios.isNotEmpty(),
                        enter = expandVertically(FinanceMotion.snappy()) + fadeIn(),
                        exit = shrinkVertically(FinanceMotion.snappy()) + fadeOut()
                    ) {
                        SimSection(title = "Cenários salvos", subtitle = "${savedScenarios.size} de 20", index = 5) {
                            savedScenarios.forEach { scenario ->
                                key(scenario.id) {
                                    Row(
                                        Modifier.fillMaxWidth().animateContentSize()
                                            .clip(RoundedCornerShape(16.dp)).background(palette.subtleSurface)
                                            .border(1.dp, palette.cardBorder, RoundedCornerShape(16.dp))
                                            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(scheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                if (scenario.paymentMethod == "credit_card") Icons.Filled.CreditCard else Icons.Filled.Bolt,
                                                null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(scenario.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            val paymentLabel = if (scenario.paymentMethod == "credit_card") "${scenario.cardName.ifBlank { "Cartão" }} • ${scenario.installments}x" else "Pix / Débito"
                                            Text(
                                                "${MoneyFormatter.formatCents(scenario.totalCents, hidden)} • $paymentLabel • ${PtBrDateUtils.formatMonthYearLong(scenario.firstMonth)}",
                                                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
                                            )
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            TextButton(onClick = {
                                                description = scenario.title
                                                amountInput = MoneyFormatter.formatPlainNumberFromCents(scenario.totalCents)
                                                paymentMethod = scenario.paymentMethod
                                                installmentCount = scenario.installments
                                                selectedCardId = cards.firstOrNull { it.name.equals(scenario.cardName, ignoreCase = true) }?.id
                                            }) { Text("Reutilizar", fontWeight = FontWeight.SemiBold) }
                                            TextButton(onClick = {
                                                savedScenarios.removeAll { it.id == scenario.id }
                                                writeSavedScenarios(context, savedScenarios)
                                            }) { Text("Excluir", color = palette.expense) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ── Rodapé fixo ──────────────────────────────────────────────
                Box(Modifier.fillMaxWidth().background(scheme.surface).padding(16.dp)) {
                    val interaction = remember { MutableInteractionSource() }
                    Button(
                        onClick = onDismiss,
                        interactionSource = interaction,
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth().height(54.dp).pressScale(interaction)
                    ) {
                        Box(
                            Modifier.fillMaxSize().background(Brush.linearGradient(listOf(palette.navIndicatorStart, palette.navIndicatorEnd))),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Concluir simulação", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimSection(
    title: String,
    index: Int,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalFinanceColors.current
    Column(
        Modifier.fillMaxWidth().enterOnce(index)
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, palette.cardBorder, RoundedCornerShape(22.dp))
            .animateContentSize(FinanceMotion.snappy())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}

@Composable
private fun simFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = LocalFinanceColors.current.cardBorder,
    focusedContainerColor = LocalFinanceColors.current.subtleSurface,
    unfocusedContainerColor = LocalFinanceColors.current.subtleSurface,
    focusedLeadingIconColor = MaterialTheme.colorScheme.primary
)

/** Alternador segmentado com pílula deslizante animada. */
@Composable
private fun SimSegmentedToggle(
    options: List<Pair<String, String>>,
    icons: List<ImageVector>,
    selected: String,
    onSelect: (String) -> Unit
) {
    val palette = LocalFinanceColors.current
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val position by animateFloatAsState(selectedIndex.toFloat(), FinanceMotion.bouncy(), label = "seg_pos")
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(16.dp)).background(palette.subtleSurface)
            .border(1.dp, palette.cardBorder, RoundedCornerShape(16.dp)).padding(4.dp)
    ) {
        val segment = maxWidth / options.size
        Box(
            Modifier.width(segment).fillMaxHeight()
                .graphicsLayer { translationX = segment.toPx() * position }
                .shadow(6.dp, RoundedCornerShape(12.dp), ambientColor = palette.glow, spotColor = palette.glow)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(listOf(palette.navIndicatorStart, palette.navIndicatorEnd)))
        )
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, (value, label) ->
                val isSelected = i == selectedIndex
                val fg by animateColorAsState(
                    if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, tween(220), label = "seg_fg_$i"
                )
                Row(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp))
                        .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(value) }),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(icons[i], null, tint = fg, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(label, color = fg, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun SimPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) scheme.primary else palette.subtleSurface, tween(220), label = "pill_bg")
    val fg by animateColorAsState(if (selected) scheme.onPrimary else scheme.onSurface, tween(220), label = "pill_fg")
    val border by animateColorAsState(if (selected) scheme.primary else palette.cardBorder, tween(220), label = "pill_border")
    Box(
        Modifier.pressScale(interaction, 0.92f)
            .clip(RoundedCornerShape(999.dp)).background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .selectable(selected = selected, interactionSource = interaction, indication = ripple(), role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(text, color = fg, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
    }
}

/** Mini gráfico de barras do saldo livre projetado, com destaque para os meses afetados. */
@Composable
private fun ImpactBarsChart(months: List<ImpactMonth>) {
    if (months.isEmpty()) return
    val palette = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val maxAbs = months.maxOf { maxOf(abs(it.projectedFree), abs(it.baseFree)) }.coerceAtLeast(1L).toFloat()
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 90f)) }
    val positive = palette.income
    val negative = palette.expense
    val highlight = scheme.primary
    val baseline = palette.divider
    val ghost = scheme.onSurface.copy(alpha = 0.08f)
    Canvas(
        Modifier.fillMaxWidth().height(120.dp)
            .clip(RoundedCornerShape(14.dp)).background(palette.subtleSurface).padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        val hasNegative = months.any { it.projectedFree < 0L }
        val zeroY = if (hasNegative) size.height * 0.62f else size.height
        val upSpace = zeroY
        val downSpace = size.height - zeroY
        val slot = size.width / months.size
        val barW = slot * 0.56f
        val corner = CornerRadius(barW / 2.5f, barW / 2.5f)
        months.forEachIndexed { i, m ->
            val x = slot * i + (slot - barW) / 2f
            // Barra "fantasma" com o saldo base (sem a compra).
            val baseH = (abs(m.baseFree) / maxAbs) * (if (m.baseFree >= 0) upSpace else downSpace) * grow.value
            if (m.added > 0L) {
                drawRoundRect(
                    color = ghost,
                    topLeft = Offset(x, if (m.baseFree >= 0) zeroY - baseH else zeroY),
                    size = Size(barW, baseH.coerceAtLeast(2f)),
                    cornerRadius = corner
                )
            }
            val value = m.projectedFree
            val h = (abs(value) / maxAbs) * (if (value >= 0) upSpace else downSpace) * grow.value
            val color = when {
                value < 0L -> negative
                m.added > 0L -> highlight
                else -> positive.copy(alpha = 0.55f)
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(x, if (value >= 0) zeroY - h else zeroY),
                size = Size(barW, h.coerceAtLeast(2f)),
                cornerRadius = corner
            )
        }
        drawLine(baseline, Offset(0f, zeroY), Offset(size.width, zeroY), strokeWidth = 1.dp.toPx())
    }
}
