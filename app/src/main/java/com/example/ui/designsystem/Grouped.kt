package com.example.ui.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalFinanceColors

val GroupCornerRadius = 22.dp

/** Forma de uma linha dentro de um grupo: só a primeira e a última têm cantos arredondados. */
fun groupedShape(index: Int, count: Int, radius: Dp = GroupCornerRadius): Shape {
    val top = if (index == 0) radius else 0.dp
    val bottom = if (index == count - 1) radius else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** Fio de separação recuado até o início do texto, como nas listas agrupadas. */
@Composable
fun InsetDivider(startIndent: Dp = 52.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startIndent),
        thickness = 0.75.dp,
        color = LocalFinanceColors.current.divider
    )
}

/** Empilha linhas com fios entre elas, no lugar de "cartões dentro de cartões". */
@Composable
fun <T> DividedRows(items: List<T>, startIndent: Dp = 52.dp, row: @Composable (T) -> Unit) {
    Column {
        items.forEachIndexed { index, item ->
            if (index > 0) InsetDivider(startIndent)
            row(item)
        }
    }
}

/** Selo circular da categoria. */
@Composable
fun CategoryBadge(emoji: String, color: Color, size: Dp = 40.dp) {
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(color.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Text(text = emoji, fontSize = (size.value * 0.45f).sp)
    }
}

/** Linha de lançamento: selo, descrição, detalhe e valor. Mesma leitura no Início e no Extrato. */
@Composable
fun TransactionRow(
    emoji: String,
    badgeColor: Color,
    title: String,
    subtitle: String,
    amount: String,
    amountColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CategoryBadge(emoji, badgeColor)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(amount, style = MaterialTheme.typography.titleSmall, color = amountColor, maxLines = 1)
    }
}

@Composable
fun LabelValueRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Indica que a linha leva a outra tela. */
@Composable
fun DisclosureChevron() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = LocalFinanceColors.current.textMuted.copy(alpha = 0.7f),
        modifier = Modifier.size(22.dp)
    )
}

/**
 * Linha que revela "Excluir" ao deslizar para a esquerda. O gesto nunca apaga sozinho:
 * ele chama [onDelete], que abre a confirmação, e a linha volta ao lugar.
 * Toque longo e leitores de tela têm a mesma ação.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SwipeToDeleteRow(
    deleteLabel: String,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(GroupCornerRadius),
    content: @Composable () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val requestDelete by rememberUpdatedState(onDelete)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) requestDelete()
            false
        },
        positionalThreshold = { distance -> distance * 0.32f }
    )
    val armed = state.targetValue == SwipeToDismissBoxValue.EndToStart
    LaunchedEffect(armed) {
        if (armed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val iconScale by animateFloatAsState(
        if (armed) 1.2f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "swipe_icon"
    )
    val surface = MaterialTheme.colorScheme.surface
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        modifier = modifier.clip(shape),
        backgroundContent = {
            if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                Box(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error).padding(end = 24.dp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale }
                    )
                }
            }
        }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(surface)
                .combinedClickable(
                    onClick = onClick,
                    onLongClickLabel = deleteLabel,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDelete()
                    }
                )
                .semantics {
                    customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true })
                }
        ) { content() }
    }
}
