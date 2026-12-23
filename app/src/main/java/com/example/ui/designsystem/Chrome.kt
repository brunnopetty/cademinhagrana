package com.example.ui.designsystem

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Espaço ocupado pelas barras flutuantes (status em cima, navegação embaixo).
 * As listas usam isto como contentPadding, então o conteúdo rola por trás do vidro
 * em vez de ser cortado em linha reta.
 */
val LocalChromePadding = compositionLocalOf { PaddingValues(0.dp) }

/** Muda a cada toque na aba já ativa; a tela visível responde voltando ao topo. */
val LocalScrollToTopSignal = compositionLocalOf { 0 }

@Composable
fun ScrollToTopEffect(listState: LazyListState) {
    val signal = LocalScrollToTopSignal.current
    val initial = remember { signal }
    LaunchedEffect(signal) {
        if (signal == initial) return@LaunchedEffect
        // Em listas longas, aproxima antes de animar para o gesto ser sempre curto.
        if (listState.firstVisibleItemIndex > 12) listState.scrollToItem(12)
        listState.animateScrollToItem(0)
    }
}

@Composable
fun screenContentPadding(): PaddingValues {
    val chrome = LocalChromePadding.current
    return PaddingValues(
        start = 16.dp,
        end = 16.dp,
        top = chrome.calculateTopPadding() + 8.dp,
        bottom = chrome.calculateBottomPadding() + 20.dp
    )
}

/** Conteúdo capturado uma única vez por quadro e reaproveitado pelos vidros sobre ele. */
@Stable
class BackdropState {
    internal var layer: GraphicsLayer? by mutableStateOf(null)
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberBackdropState(): BackdropState = remember { BackdropState() }

private val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

fun Modifier.backdropSource(state: BackdropState): Modifier =
    if (!supportsBlur) this else composed {
        val layer = rememberGraphicsLayer()
        androidx.compose.runtime.SideEffect { state.layer = layer }
        onGloballyPositioned { state.origin = it.positionInRoot() }
            .drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }
    }

/**
 * Vidro fosco: desfoca o que passa atrás (Android 12+) e aplica uma tinta translúcida.
 * Em versões anteriores usa a mesma tinta quase opaca: mesma forma, sem custo extra.
 */
fun Modifier.glass(
    state: BackdropState?,
    shape: Shape,
    tint: Color,
    hairline: Color,
    shadow: Color,
    blurRadius: Dp = 22.dp
): Modifier = composed {
    val blurLayer = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    val path = remember { Path() }
    val shadowPaint = remember { Paint().asFrameworkPaint().apply { isAntiAlias = true } }
    onGloballyPositioned { position = it.positionInRoot() }
        .drawWithContent {
            path.reset()
            path.addOutline(shape.createOutline(size, layoutDirection, this))
            // Sombra só do lado de fora, para não escurecer o vidro.
            clipPath(path, ClipOp.Difference) {
                drawIntoCanvas {
                    shadowPaint.color = shadow.toArgb()
                    shadowPaint.setShadowLayer(18.dp.toPx(), 0f, 6.dp.toPx(), shadow.toArgb())
                    it.nativeCanvas.drawPath(path.asAndroidPath(), shadowPaint)
                }
            }
            val source = state?.layer
            if (supportsBlur && source != null) {
                val r = blurRadius.toPx()
                blurLayer.renderEffect = BlurEffect(r, r, TileMode.Clamp)
                blurLayer.record {
                    translate(state.origin.x - position.x, state.origin.y - position.y) { drawLayer(source) }
                }
                clipPath(path) {
                    drawLayer(blurLayer)
                    drawRect(tint)
                }
            } else {
                drawPath(path, tint.copy(alpha = 0.97f))
            }
            drawPath(path, hairline, style = Stroke(0.75.dp.toPx()))
            drawContent()
        }
}

/** Esmaece o conteúdo sob a barra de status, sem linha de corte. */
@Composable
fun StatusBarFade(height: Dp, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height + 10.dp)
            .background(
                Brush.verticalGradient(
                    0f to color.copy(alpha = 0.96f),
                    0.68f to color.copy(alpha = 0.86f),
                    1f to color.copy(alpha = 0f)
                )
            )
    )
}
