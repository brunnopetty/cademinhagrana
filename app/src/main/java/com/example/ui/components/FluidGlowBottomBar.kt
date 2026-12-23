package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.CurrentTab
import com.example.ui.designsystem.BackdropState
import com.example.ui.designsystem.glass
import com.example.ui.theme.FinanceMotion
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.LocalIsDarkTheme
import com.example.ui.theme.pressScale

data class NavigationTabItem(
    val tab: CurrentTab,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

fun primaryNavigationItems(): List<NavigationTabItem> = listOf(
    NavigationTabItem(
        tab = CurrentTab.INICIO,
        label = "Início",
        selectedIcon = Icons.Filled.Home,
        unselectedIcon = Icons.Outlined.Home,
        testTag = "nav_tab_inicio"
    ),
    NavigationTabItem(
        tab = CurrentTab.MOVIMENTACOES,
        label = "Extrato",
        selectedIcon = Icons.AutoMirrored.Filled.ReceiptLong,
        unselectedIcon = Icons.AutoMirrored.Outlined.ReceiptLong,
        testTag = "nav_tab_movimentacoes"
    ),
    NavigationTabItem(
        tab = CurrentTab.ANALISES,
        label = "Análises",
        selectedIcon = Icons.Filled.Insights,
        unselectedIcon = Icons.Outlined.Insights,
        testTag = "nav_tab_analises"
    ),
    NavigationTabItem(
        tab = CurrentTab.AJUSTES,
        label = "Ajustes",
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_tab_ajustes"
    )
)

/** Altura da barra flutuante e respiro até a borda, usados também no recuo das listas. */
val FloatingBarHeight = 62.dp
val FloatingBarGap = 8.dp

/**
 * Barra flutuante de vidro com as quatro áreas e, ao lado, o botão de novo lançamento.
 * O botão vive fora da lista, então nunca cobre um valor. A pílula desliza até a aba
 * escolhida com mola quase crítica; nada mais se move.
 */
@Composable
fun FluidGlowBottomBar(
    activeTab: CurrentTab,
    onTabSelected: (CurrentTab) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: BackdropState? = null,
    onQuickAddClick: (() -> Unit)? = null,
    pagerState: androidx.compose.foundation.pager.PagerState? = null
) {
    val items = remember { primaryNavigationItems() }
    val index = items.indexOfFirst { it.tab == activeTab }.coerceAtLeast(0)
    val palette = LocalFinanceColors.current
    val scheme = MaterialTheme.colorScheme
    val dark = LocalIsDarkTheme.current
    val haptic = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val position by animateFloatAsState(index.toFloat(), FinanceMotion.bouncy(), label = "nav_pill")
    val pillColor = scheme.primary.copy(alpha = if (dark) 0.24f else 0.11f)
    val shape = RoundedCornerShape(percent = 50)

    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = FloatingBarGap)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier
                .weight(1f, fill = false)
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .height(FloatingBarHeight)
                .glass(
                    state = backdrop,
                    shape = shape,
                    tint = palette.navBar.copy(alpha = if (dark) 0.72f else 0.76f),
                    hairline = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.06f),
                    shadow = Color.Black.copy(alpha = if (dark) 0.50f else 0.16f)
                )
                .padding(5.dp)
                .drawBehind {
                    val cell = size.width / items.size
                    // Com as abas deslizando, a pílula acompanha o dedo.
                    val live = pagerState?.let { it.currentPage + it.currentPageOffsetFraction } ?: position
                    val slot = if (rtl) items.size - 1 - live else live
                    drawRoundRect(
                        color = pillColor,
                        topLeft = Offset(cell * slot, 0f),
                        size = Size(cell, size.height),
                        cornerRadius = CornerRadius(size.height / 2f)
                    )
                }
                .selectableGroup()
                .testTag("bottom_nav_bar")
        ) {
            items.forEach { item ->
                val selected = item.tab == activeTab
                val tint by animateColorAsState(
                    if (selected) scheme.primary else palette.navBarContent,
                    FinanceMotion.snappy(),
                    label = "nav_tint"
                )
                var focused by remember { mutableStateOf(false) }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onFocusChanged { focused = it.isFocused }
                        .then(if (focused) Modifier.border(1.5.dp, scheme.primary, shape) else Modifier)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTabSelected(item.tab)
                            }
                        )
                        .semantics { contentDescription = item.label }
                        .testTag(item.testTag),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    // Só a aba atual mostra o nome; as outras ficam só com o ícone, maior e centrado.
                    val iconSize by animateDpAsState(if (selected) 24.dp else 26.dp, FinanceMotion.snappy(), label = "nav_icon")
                    Icon(
                        if (selected) item.selectedIcon else item.unselectedIcon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(iconSize)
                    )
                    AnimatedVisibility(
                        visible = selected,
                        enter = expandVertically(FinanceMotion.snappy(), expandFrom = Alignment.Top) + fadeIn(),
                        exit = shrinkVertically(FinanceMotion.snappy(), shrinkTowards = Alignment.Top) + fadeOut()
                    ) {
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = tint
                        )
                    }
                }
            }
        }
        if (onQuickAddClick != null) QuickAddButton(onQuickAddClick)
    }
}

@Composable
private fun QuickAddButton(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val palette = LocalFinanceColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(FloatingBarHeight)
            .pressScale(interaction, pressedScale = 0.92f)
            .shadow(12.dp, CircleShape, ambientColor = scheme.primary, spotColor = scheme.primary)
            .background(palette.navIndicatorEnd, CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = Color.White),
                role = Role.Button,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            )
            .semantics { contentDescription = "Novo lançamento rápido" }
            .testTag("quick_add_fab"),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Filled.Add, contentDescription = null, tint = palette.onNavIndicator, modifier = Modifier.size(28.dp))
    }
}

/**
 * Adaptive NavigationRail for Medium/Expanded windows (tablets, foldables, ChromeOS).
 */
@Composable
fun FinanceNavigationRail(
    activeTab: CurrentTab,
    onTabSelected: (CurrentTab) -> Unit,
    onQuickAddClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val items = remember { primaryNavigationItems() }
    val financeColors = LocalFinanceColors.current

    NavigationRail(
        modifier = modifier
            .fillMaxHeight()
            .testTag("side_nav_rail"),
        containerColor = MaterialTheme.colorScheme.surface,
        header = {
            Spacer(modifier = Modifier.height(12.dp))
            FloatingActionButton(
                onClick = onQuickAddClick,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.testTag("quick_add_fab")
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Novo Lançamento")
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    ) {
        items.forEach { item ->
            val selected = activeTab == item.tab
            NavigationRailItem(
                selected = selected,
                onClick = { onTabSelected(item.tab) },
                icon = {
                    Icon(
                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                        contentDescription = item.label
                    )
                },
                label = {
                    Text(
                        text = item.label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = financeColors.textSecondary,
                    unselectedTextColor = financeColors.textSecondary
                ),
                modifier = Modifier.testTag(item.testTag)
            )
        }
    }
}
