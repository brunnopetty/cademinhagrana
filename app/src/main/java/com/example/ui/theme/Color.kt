package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/*
 * Paleta 2.3 — neutros de verdade e uma única cor de marca
 * ------------------------------------------------------------------
 *  • Violeta -> identidade e ações; nunca decoração
 *  • Cinzas neutros -> fundo e superfícies; a hierarquia vem do contraste
 *    entre fundo e cartão, sem bordas
 *  • Verde / coral / âmbar -> significado (entrou, saiu, atenção)
 */
val BrandViolet = Color(0xFF6A4CF5)
val BrandVioletBright = Color(0xFF8B74FF)
val BrandIndigo = Color(0xFF2B2A8C)
val BrandMidnight = Color(0xFF12142A)
val BrandEmerald = Color(0xFF12A374)
val BrandCoral = Color(0xFFE5485D)
val BrandAmber = Color(0xFFE08A00)
val BrandTeal = Color(0xFF0FA39A)

// Aliases mantidos por compatibilidade com código antigo
val BrandPurple = BrandViolet
val BrandLilac = Color(0xFFB9A8FF)
val BrandOrange = Color(0xFFFF8A4C)
val BrandGraphite = BrandMidnight

// --- LIGHT MODE M3 COLOR TOKENS ---
val LightPrimary = Color(0xFF5A3EDC)
val LightOnPrimary = Color(0xFFFFFFFF)
val LightPrimaryContainer = Color(0xFFEDE9FF)
val LightOnPrimaryContainer = Color(0xFF22126B)

val LightSecondary = Color(0xFF55555E)
val LightOnSecondary = Color(0xFFFFFFFF)
val LightSecondaryContainer = Color(0xFFEBEBF0)
val LightOnSecondaryContainer = Color(0xFF2A2A30)

val LightTertiary = Color(0xFF0B8F87)
val LightOnTertiary = Color(0xFFFFFFFF)
val LightTertiaryContainer = Color(0xFFD2F5F1)
val LightOnTertiaryContainer = Color(0xFF003B37)

val LightBackground = Color(0xFFF2F2F7)
val LightOnBackground = Color(0xFF111114)
val LightSurface = Color(0xFFFFFFFF)
val LightOnSurface = Color(0xFF111114)
val LightSurfaceVariant = Color(0xFFEBEBF0)
val LightOnSurfaceVariant = Color(0xFF66666E)
val LightOutline = Color(0xFFB4B4BC)
val LightOutlineVariant = Color(0xFFE2E2E8)
val LightError = Color(0xFFD33447)
val LightOnError = Color(0xFFFFFFFF)
val LightErrorContainer = Color(0xFFFFE3E7)
val LightOnErrorContainer = Color(0xFF5E0B18)

// --- DARK MODE ("Meia-noite") M3 COLOR TOKENS ---
val CustomPrimaryPurple = Color(0xFFA996FF)
val CustomSecondaryBlue = Color(0xFFC7C7D1)
val CustomTertiaryKhaki = Color(0xFF4FD8C9)
val CustomBackground = Color(0xFF000000)
val CustomSurface = Color(0xFF1C1C1E)
val CustomSurfaceVariant = Color(0xFF2C2C2E)
val CustomPrimaryContainer = Color(0xFF352C66)

// Legacy compatibility aliases
val Purple40 = LightPrimary
val PurpleGrey40 = LightSecondary
val Pink40 = LightTertiary

@Immutable
data class FinanceExtendedColors(
    val income: Color,
    val incomeContainer: Color,
    val onIncomeContainer: Color,
    val expense: Color,
    val expenseContainer: Color,
    val onExpenseContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val accentOrange: Color,
    val accentLilac: Color,
    val cardBorder: Color,
    val divider: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val subtleSurface: Color,
    val elevatedSurface: Color,
    val heroStart: Color,
    val heroEnd: Color,
    val heroGlow: Color,
    val heroContainer: Color,
    val onHeroContainer: Color,
    // Barra de navegação flutuante
    val navBar: Color = BrandMidnight,
    val navBarContent: Color = Color(0xFF9EA3C0),
    val navIndicatorStart: Color = BrandVioletBright,
    val navIndicatorEnd: Color = BrandViolet,
    val onNavIndicator: Color = Color.White,
    // Sombra colorida para elementos de destaque
    val glow: Color = BrandViolet
)

val LightFinanceExtendedColors = FinanceExtendedColors(
    income = Color(0xFF0B7F55),
    incomeContainer = Color(0xFFE1F5EC),
    onIncomeContainer = Color(0xFF064E36),
    expense = Color(0xFFCF3048),
    expenseContainer = Color(0xFFFDEBEE),
    onExpenseContainer = Color(0xFF6B1020),
    warning = Color(0xFFA65F00),
    warningContainer = Color(0xFFFFF3DF),
    onWarningContainer = Color(0xFF5E3700),
    accentOrange = BrandOrange,
    accentLilac = BrandLilac,
    cardBorder = Color.Transparent,
    divider = Color(0xFFE6E6EB),
    textSecondary = Color(0xFF66666E),
    textMuted = Color(0xFF6E6E76),
    subtleSurface = Color(0xFFF4F4F8),
    elevatedSurface = Color(0xFFFFFFFF),
    heroStart = Color(0xFF6448F0),
    heroEnd = Color(0xFF4A30C4),
    heroGlow = Color(0xFF9C8BFF),
    heroContainer = Color(0xFF3F33B8),
    onHeroContainer = Color(0xFFFFFFFF),
    navBar = Color(0xFFFFFFFF),
    navBarContent = Color(0xFF5C5C64),
    navIndicatorStart = Color(0xFF6B50F2),
    navIndicatorEnd = Color(0xFF5A3EDC),
    onNavIndicator = Color.White,
    glow = BrandViolet
)

val DarkFinanceExtendedColors = FinanceExtendedColors(
    income = Color(0xFF4CD69A),
    incomeContainer = Color(0xFF12362A),
    onIncomeContainer = Color(0xFFC5F7DF),
    expense = Color(0xFFFF7385),
    expenseContainer = Color(0xFF42191F),
    onExpenseContainer = Color(0xFFFFD9DE),
    warning = Color(0xFFFFC15C),
    warningContainer = Color(0xFF3D2E12),
    onWarningContainer = Color(0xFFFFE6B8),
    accentOrange = BrandOrange,
    accentLilac = BrandLilac,
    cardBorder = Color.Transparent,
    divider = Color(0xFF323236),
    textSecondary = Color(0xFFA6A6AE),
    textMuted = Color(0xFF98989F),
    subtleSurface = Color(0xFF2A2A2D),
    elevatedSurface = Color(0xFF2C2C2E),
    heroStart = Color(0xFF5C42E0),
    heroEnd = Color(0xFF3A269C),
    heroGlow = Color(0xFF8B7BFF),
    heroContainer = Color(0xFF2D2690),
    onHeroContainer = Color(0xFFFFFFFF),
    navBar = Color(0xFF1F1F22),
    navBarContent = Color(0xFFB0B0B8),
    navIndicatorStart = Color(0xFF7A61F7),
    navIndicatorEnd = Color(0xFF6448F0),
    onNavIndicator = Color.White,
    glow = Color(0xFF7C66FF)
)

val LocalFinanceColors = staticCompositionLocalOf { LightFinanceExtendedColors }
val LocalIsDarkTheme = staticCompositionLocalOf { false }
val LocalValuesHidden = compositionLocalOf { false }
