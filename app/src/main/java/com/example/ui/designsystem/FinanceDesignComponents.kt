package com.example.ui.designsystem

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.example.ui.theme.FinanceMotion
import com.example.ui.theme.pressScale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.CreditCardUsageItem
import com.example.domain.MonthExecutiveSummary
import com.example.domain.MoneyFormatter
import com.example.domain.PtBrDateUtils
import com.example.ui.components.parseCategoryColor
import com.example.database.PaymentMethodConfig
import com.example.domain.PaymentMethodMatcher
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalValuesHidden
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Cabeçalho das telas por período: o mês é o título da tela. À direita ficam a navegação
 * entre meses (com "Hoje" no meio quando se está fora do mês atual) e o olho de privacidade.
 */
@Composable
fun ExecutiveMonthHeader(
    currentMonth: String,
    valuesHidden: Boolean,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onJumpToToday: () -> Unit,
    onToggleValuesHidden: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val tick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    val isCurrentCalendarMonth = remember(currentMonth) {
        currentMonth == PtBrDateUtils.currentYearMonth()
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("top_month_privacy_card"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        BoxWithConstraints(Modifier.weight(1f).padding(start = 4.dp)) {
            // O nome do mês nunca é cortado: primeiro diminui um pouco, depois abrevia.
            val titleStyle = MaterialTheme.typography.headlineSmall
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            val available = constraints.maxWidth
            val (label, labelSize) = remember(currentMonth, isCurrentCalendarMonth, available, titleStyle, measurer) {
                val full = PtBrDateUtils.formatMonthYearLong(currentMonth)
                val smallest = if (isCurrentCalendarMonth) 15 else 19
                val size = (23 downTo smallest).firstOrNull {
                    measurer.measure(full, titleStyle.copy(fontSize = it.sp), maxLines = 1, softWrap = false).size.width <= available
                }
                when {
                    size != null -> full to size.sp
                    isCurrentCalendarMonth -> full to smallest.sp
                    else -> PtBrDateUtils.formatMonthYearShort(currentMonth) to 21.sp
                }
            }
            androidx.compose.animation.AnimatedContent(
                targetState = label to currentMonth,
                transitionSpec = {
                    val dir = if (targetState.second > initialState.second) 1 else -1
                    (androidx.compose.animation.slideInHorizontally(FinanceMotion.snappy()) { dir * it / 5 } +
                        androidx.compose.animation.fadeIn(FinanceMotion.fadeIn(200)))
                        .togetherWith(
                            androidx.compose.animation.slideOutHorizontally(FinanceMotion.snappy()) { -dir * it / 5 } +
                                androidx.compose.animation.fadeOut(FinanceMotion.fadeOut(100))
                        )
                        .using(androidx.compose.animation.SizeTransform(clip = false))
                },
                label = "month_label"
            ) { (text, _) ->
                Text(
                    text = text,
                    style = titleStyle.copy(fontSize = labelSize),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("selected_month_label")
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surface)
                .animateContentSize(FinanceMotion.snappy()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { tick(); onPreviousMonth() },
                modifier = Modifier.size(44.dp).testTag("prev_month_btn")
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "Mês anterior",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            if (!isCurrentCalendarMonth) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClickLabel = "Voltar para o mês atual") { tick(); onJumpToToday() }
                        .padding(horizontal = 6.dp)
                        .testTag("jump_today_chip"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Hoje",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }
            IconButton(
                onClick = { tick(); onNextMonth() },
                modifier = Modifier.size(44.dp).testTag("next_month_btn")
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Próximo mês",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        IconButton(
            onClick = { tick(); onToggleValuesHidden() },
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(
                    if (valuesHidden) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surface
                )
                .testTag("privacy_visibility_toggle")
        ) {
            Icon(
                imageVector = if (valuesHidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                contentDescription = if (valuesHidden) "Mostrar valores financeiros" else "Ocultar valores financeiros",
                tint = if (valuesHidden) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** Valor em destaque com o símbolo da moeda menor, para o número ser o protagonista. */
fun emphasizedMoney(text: String): AnnotatedString = buildAnnotatedString {
    val at = text.indexOf("R$")
    if (at < 0) {
        append(text)
    } else {
        append(text.substring(0, at))
        withStyle(SpanStyle(fontSize = 0.56.em, letterSpacing = 0.em)) { append("R$") }
        append(text.substring(at + 2))
    }
}

/**
 * Cartão principal: um número, uma frase de contexto e a divisão entre à vista e cartão.
 */
@Composable
fun HeroCompetenceBalanceCard(
    summary: MonthExecutiveSummary,
    modifier: Modifier = Modifier,
    paymentMethods: List<PaymentMethodConfig> = emptyList()
) {
    val hidden = LocalValuesHidden.current
    val palette = LocalFinanceColors.current
    val ink = palette.onHeroContainer
    val soft = ink.copy(alpha = 0.84f)
    val animatedNet = rememberAnimatedCents(summary.netBalanceCents)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.verticalGradient(listOf(palette.heroStart, palette.heroEnd)))
            .testTag("hero_balance_card")
            .padding(22.dp)
    ) {
        Text(
            text = "Resultado do mês",
            style = MaterialTheme.typography.titleSmall,
            color = soft
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = emphasizedMoney(MoneyFormatter.formatCents(cents = animatedNet, hidden = hidden)),
            style = MaterialTheme.typography.displayMedium,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("hero_balance_value")
        )
        summary.expenseDeltaPercentVsPrevious?.let { deltaPct ->
            val absPct = abs(deltaPct).roundToInt()
            Spacer(Modifier.height(2.dp))
            Text(
                text = when {
                    absPct == 0 -> "Gastos iguais aos do mês anterior"
                    deltaPct < 0f -> "Gastos $absPct% menores que no mês anterior"
                    else -> "Gastos $absPct% maiores que no mês anterior"
                },
                style = MaterialTheme.typography.bodySmall,
                color = soft
            )
        }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            HeroFigure("Gasto à vista", MoneyFormatter.formatCents(summary.pixDebitExpenseCents, hidden), ink, soft, Modifier.weight(1f))
            HeroFigure("Gasto no cartão", MoneyFormatter.formatCents(summary.creditExpenseCents, hidden), ink, soft, Modifier.weight(1f))
        }
        summary.otherPaymentsByMethodCents.entries.sortedByDescending { it.value }.forEach { (method, cents) ->
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    PaymentMethodMatcher.resolveLabel(method, paymentMethods),
                    style = MaterialTheme.typography.bodySmall, color = soft
                )
                Text(MoneyFormatter.formatCents(cents, hidden), style = MaterialTheme.typography.labelLarge, color = ink)
            }
        }
    }
}

@Composable
private fun HeroFigure(label: String, value: String, ink: Color, soft: Color, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = soft)
        Text(value, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Side-by-side semantic KPI cards for Monthly Incomes and Expenses.
 */
@Composable
fun IncomeExpenseKpiRow(
    incomeCents: Long,
    expenseCents: Long,
    onIncomeClick: (() -> Unit)? = null,
    onExpenseClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        KpiMetricCard(
            label = "Receitas",
            amountText = MoneyFormatter.formatCents(incomeCents, hidden),
            icon = Icons.Filled.ArrowUpward,
            accentColor = financeColors.income,
            badgeContainer = financeColors.incomeContainer,
            onClick = onIncomeClick,
            modifier = Modifier
                .weight(1f)
                .testTag("kpi_incomes_card")
        )
        KpiMetricCard(
            label = "Despesas",
            amountText = MoneyFormatter.formatCents(expenseCents, hidden),
            icon = Icons.Filled.ArrowDownward,
            accentColor = financeColors.expense,
            badgeContainer = financeColors.expenseContainer,
            onClick = onExpenseClick,
            modifier = Modifier
                .weight(1f)
                .testTag("kpi_expenses_card")
        )
    }
}

@Composable
private fun KpiMetricCard(
    label: String,
    amountText: String,
    icon: ImageVector,
    accentColor: Color,
    badgeContainer: Color,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .pressScale(interaction)
            .clip(RoundedCornerShape(GroupCornerRadius))
            .background(MaterialTheme.colorScheme.surface)
            .then(
                if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = ripple(), onClick = onClick) else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier.size(24.dp).clip(CircleShape).background(badgeContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(14.dp))
            }
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = amountText,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Cartão de seção. Recolhível quando [collapsible]; nesse caso a linha inteira responde ao
 * toque e [icon] ganha um selo colorido, como numa lista de ajustes.
 */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    collapsible: Boolean = false,
    icon: ImageVector? = null,
    iconColor: Color = MaterialTheme.colorScheme.primary,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by rememberSaveable(title, collapsible) { mutableStateOf(!collapsible) }
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f, FinanceMotion.snappy(), label = "section_chevron")

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(GroupCornerRadius))
            .background(MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (collapsible) Modifier.clickable(
                        onClickLabel = if (expanded) "Recolher $title" else "Expandir $title"
                    ) { expanded = !expanded } else Modifier
                )
                .heightIn(min = if (collapsible) 64.dp else 0.dp)
                .padding(
                    start = if (icon != null) 14.dp else 18.dp,
                    end = if (collapsible) 16.dp else 10.dp,
                    top = if (collapsible) 12.dp else if (actionLabel != null) 7.dp else 16.dp,
                    bottom = if (collapsible) 12.dp else 0.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (icon != null) SectionIcon(icon, iconColor)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!actionLabel.isNullOrBlank() && onActionClick != null && (!collapsible || expanded)) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onActionClick)
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                )
            }
            if (collapsible) {
                Icon(
                    Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = LocalFinanceColors.current.textMuted,
                    modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = chevronRotation }
                )
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = expanded,
            enter = androidx.compose.animation.expandVertically(FinanceMotion.snappy()) + androidx.compose.animation.fadeIn(FinanceMotion.fadeIn()),
            exit = androidx.compose.animation.shrinkVertically(FinanceMotion.snappy()) + androidx.compose.animation.fadeOut(FinanceMotion.fadeOut())
        ) {
            Column(
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = if (collapsible) 4.dp else if (actionLabel != null) 5.dp else 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content
            )
        }
    }
}

@Composable
fun SectionIcon(icon: ImageVector, color: Color) {
    Box(
        Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(color),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
    }
}

@Composable
fun BudgetStatusBar(
    spentCents: Long,
    limitCents: Long,
    thresholdPercent: Int = 80,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    val hidden = LocalValuesHidden.current
    val rawRatio = if (limitCents > 0L) spentCents.toFloat() / limitCents.toFloat() else 0f
    val clampedProgress by animateFloatAsState(
        targetValue = rawRatio.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 120f),
        label = "budget_progress"
    )
    val pct = (rawRatio * 100f).roundToInt()
    val barColor = when {
        pct > 100 -> financeColors.expense
        pct >= thresholdPercent -> financeColors.warning
        else -> MaterialTheme.colorScheme.primary
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${MoneyFormatter.formatCents(spentCents, hidden)} de ${MoneyFormatter.formatCents(limitCents, hidden)}",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = barColor
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(financeColors.divider)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clampedProgress)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(999.dp))
                    .background(barColor)
            )
        }
    }
}

@Composable
fun EmptyStateCard(
    emoji: String,
    title: String,
    description: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(GroupCornerRadius),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, financeColors.cardBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(financeColors.subtleSurface),
                contentAlignment = Alignment.Center
            ) {
                Text(text = emoji, fontSize = 26.sp)
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Spacer(modifier = Modifier.height(4.dp))
                FilledTonalButton(
                    onClick = onActionClick,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(actionLabel, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun CreditCardInvoiceLimitRow(
    item: CreditCardUsageItem,
    hidden: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    val cardAccent = parseCategoryColor(item.colorHex, MaterialTheme.colorScheme.primary)
    val cycleLabel = buildList {
        item.closingDay?.let { add("Fecha dia ${it.toString().padStart(2, '0')}") }
        item.dueDay?.let { add("Vence dia ${it.toString().padStart(2, '0')}") }
    }.joinToString(" · ").ifBlank { "Competência da fatura atual" }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .testTag("credit_card_usage_row_${item.cardId}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .background(cardAccent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CreditCard,
                            contentDescription = "Cartão ${item.cardName}",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.cardName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = cycleLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = MoneyFormatter.formatCents(item.currentInvoiceCents, hidden),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Fatura",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (item.futureInstallmentsCents > 0L) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Parcelas futuras",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = MoneyFormatter.formatCents(item.futureInstallmentsCents, hidden),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            val limit = item.creditLimitCents
            val avail = item.availableLimitCents
            val usage = item.usageFraction
            if (limit != null && avail != null && usage != null) {
                val pct = (usage * 100f).roundToInt()
                val barColor = when {
                    pct > 100 -> financeColors.expense
                    pct >= 80 -> financeColors.warning
                    else -> cardAccent
                }
                val clampedProgress by animateFloatAsState(
                    targetValue = usage.coerceIn(0f, 1f),
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 120f),
                    label = "card_limit_bar_${item.cardId}"
                )

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Disponível ${MoneyFormatter.formatCents(avail, hidden)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (avail < 0L) financeColors.expense else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$pct% de ${MoneyFormatter.formatCents(limit, hidden)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (pct >= 80) barColor else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(financeColors.divider)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(clampedProgress)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .background(barColor)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ShimmerSkeletonCard(
    heightDp: Int = 96,
    modifier: Modifier = Modifier
) {
    val financeColors = LocalFinanceColors.current
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FinanceMotion.Emphasized),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = heightDp.dp)
            .testTag("shimmer_skeleton_card"),
        shape = RoundedCornerShape(GroupCornerRadius),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, financeColors.cardBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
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
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(financeColors.subtleSurface.copy(alpha = alpha))
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.62f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(financeColors.subtleSurface.copy(alpha = alpha))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.40f)
                            .height(10.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(financeColors.subtleSurface.copy(alpha = alpha * 0.85f))
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .width(74.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(financeColors.subtleSurface.copy(alpha = alpha))
            )
        }
    }
}

@Composable
fun AppLockOverlayScreen(
    hasCustomPin: Boolean,
    hasDeviceCredential: Boolean,
    onVerifyPin: (String) -> Boolean,
    onRequestDeviceCredential: () -> Unit,
    onUnlocked: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("app_lock_overlay"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = "Aplicativo Protegido",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp)
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "Cadê Minha Grana?",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Confirme sua identidade para visualizar suas informações financeiras.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 340.dp)
            )
            Spacer(modifier = Modifier.height(24.dp))

            if (hasCustomPin) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw ->
                        pinError = false
                        val digits = raw.filter { it.isDigit() }.take(6)
                        pinInput = digits
                        if (digits.length in 4..6 && onVerifyPin(digits)) {
                            onUnlocked()
                        }
                    },
                    label = { Text("PIN de acesso") },
                    isError = pinError,
                    supportingText = if (pinError) {
                        { Text("PIN incorreto. Tente novamente.") }
                    } else null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.widthIn(max = 280.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        if (onVerifyPin(pinInput)) {
                            onUnlocked()
                        } else {
                            pinError = true
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .widthIn(min = 220.dp)
                        .height(48.dp)
                ) {
                    Text("Desbloquear com PIN", fontWeight = FontWeight.Bold)
                }
            }

            if (hasDeviceCredential) {
                Spacer(modifier = Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = onRequestDeviceCredential,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .widthIn(min = 220.dp)
                        .height(48.dp)
                ) {
                    Text("Usar Biometria / Senha do Aparelho", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/**
 * Anima a troca de valores monetários (contagem suave do valor anterior até o novo).
 * O primeiro valor é exibido diretamente, sem animação, para não "piscar" ao abrir o app.
 */
@Composable
fun rememberAnimatedCents(target: Long): Long {
    var from by remember { mutableLongStateOf(target) }
    var to by remember { mutableLongStateOf(target) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (target == to) return@LaunchedEffect
        val current = from + ((to - from) * progress.value.toDouble()).toLong()
        from = current
        to = target
        progress.snapTo(0f)
        progress.animateTo(1f, spring(dampingRatio = 1f, stiffness = 90f))
    }
    val p = progress.value.toDouble()
    return if (p >= 1.0) to else from + ((to - from) * p).toLong()
}
