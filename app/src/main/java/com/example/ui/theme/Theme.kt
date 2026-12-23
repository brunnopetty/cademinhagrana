package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val AppDarkColorScheme = darkColorScheme(
    primary = CustomPrimaryPurple,
    onPrimary = Color(0xFF1F1166),
    primaryContainer = CustomPrimaryContainer,
    onPrimaryContainer = Color(0xFFE8E3FF),
    secondary = CustomSecondaryBlue,
    onSecondary = Color(0xFF2A2A30),
    secondaryContainer = Color(0xFF3A3166),
    onSecondaryContainer = Color(0xFFE8E3FF),
    tertiary = CustomTertiaryKhaki,
    onTertiary = Color(0xFF00382F),
    tertiaryContainer = Color(0xFF0B4F48),
    onTertiaryContainer = Color(0xFFB8F5EC),
    background = CustomBackground,
    onBackground = Color(0xFFF5F5F7),
    surface = CustomSurface,
    surfaceTint = CustomPrimaryPurple,
    surfaceContainerLowest = CustomBackground, surfaceContainerLow = Color(0xFF161618),
    surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF242427),
    surfaceContainerHighest = Color(0xFF2E2E32),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = CustomSurfaceVariant,
    onSurfaceVariant = Color(0xFFA6A6AE),
    inverseSurface = Color(0xFFF5F5F7),
    inverseOnSurface = Color(0xFF1C1C1E),
    inversePrimary = Color(0xFF5B3FE0),
    outline = Color(0xFF5E5E66),
    outlineVariant = Color(0xFF38383C),
    error = Color(0xFFFF8A93),
    onError = Color(0xFF5C0A14),
    errorContainer = Color(0xFF5A1C25),
    onErrorContainer = Color(0xFFFFDADD)
)

val AppLightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = Color(0xFFE6E1FF),
    onSecondaryContainer = Color(0xFF2B1B78),
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    surfaceTint = LightPrimary,
    surfaceContainerLowest = LightSurface, surfaceContainerLow = Color(0xFFF7F7FA),
    surfaceContainer = Color(0xFFF5F5F8), surfaceContainerHigh = Color(0xFFFAFAFC),
    surfaceContainerHighest = Color(0xFFE9E9EE),
    inverseSurface = Color(0xFF1C1C1E),
    inverseOnSurface = Color(0xFFF5F5F8),
    inversePrimary = Color(0xFFA996FF),
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer
)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun FinanceAppTheme(
    darkTheme: Boolean = false,
    valuesHidden: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) AppDarkColorScheme else AppLightColorScheme
    val extendedColors = if (darkTheme) DarkFinanceExtendedColors else LightFinanceExtendedColors

    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
        LocalFinanceColors provides extendedColors,
        LocalValuesHidden provides valuesHidden,
        // Texto e ícones sem cor explícita acompanham o tema em qualquer tela.
        androidx.compose.material3.LocalContentColor provides colorScheme.onBackground
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = AppShapes,
            content = content
        )
    }
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    FinanceAppTheme(darkTheme = darkTheme, content = content)
}
