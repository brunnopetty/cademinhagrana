package com.example.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sistema de movimento do app: molas curtas e consistentes para que tudo
 * (abas, cartões, folhas e botões) responda com a mesma "física".
 */
object FinanceMotion {
    /** Curva "emphasized" do Material 3 — entradas suaves e decididas. */
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Mola quase crítica para indicadores: chega rápido e assenta sem balançar. */
    fun <T> bouncy(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.82f, stiffness = 420f)

    /** Mola rápida e sem quique para mudanças de layout. */
    fun <T> snappy(): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

    /** Mola para feedback de toque (pressionar/soltar). */
    fun <T> press(): AnimationSpec<T> =
        spring(dampingRatio = 0.75f, stiffness = 900f)

    fun <T> fadeIn(durationMs: Int = 260, delayMs: Int = 0): FiniteAnimationSpec<T> =
        tween(durationMs, delayMs, EmphasizedDecelerate)

    fun <T> fadeOut(durationMs: Int = 140): FiniteAnimationSpec<T> =
        tween(durationMs, easing = EmphasizedAccelerate)
}

/**
 * Leve redução de escala enquanto o elemento é pressionado, com retorno elástico.
 * Use a mesma [interactionSource] passada ao clickable/Card.
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.975f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = FinanceMotion.press(),
        label = "press_scale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Entrada suave (fade + deslize de baixo para cima) na primeira composição,
 * escalonada por [index] para criar uma cascata elegante em listas e telas.
 */
fun Modifier.enterOnce(
    index: Int = 0,
    stepDelayMs: Long = 30L,
    maxDelayMs: Long = 150L
): Modifier = composed {
    var played by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val progress = remember { Animatable(if (played) 1f else 0f) }
    val distance = with(androidx.compose.ui.platform.LocalDensity.current) { 10.dp.toPx() }
    LaunchedEffect(Unit) {
        if (played) return@LaunchedEffect
        played = true
        delay((index * stepDelayMs).coerceAtMost(maxDelayMs))
        launch {
            progress.animateTo(1f, spring(dampingRatio = 1f, stiffness = 380f))
        }
    }
    graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * distance
    }
}
