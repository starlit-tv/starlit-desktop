package com.nuvio.app.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp

private val ShimmerWaveEasing = CubicBezierEasing(0.35f, 0f, 0.25f, 1f)

@Stable
private class SkeletonAnimation {
    val progress = Animatable(0f)
    var consumers by mutableIntStateOf(0)
}

private class SkeletonGeometry {
    var rootWidth: Float = 0f
    var offsetX: Float = 0f
    private var cachedBandWidth: Float = -1f
    private var cachedBase: Color = Color.Unspecified
    private var cachedHighlight: Color = Color.Unspecified
    private var cachedBrush: Brush? = null

    fun bandBrush(bandWidth: Float, base: Color, highlight: Color): Brush {
        val existing = cachedBrush
        if (existing != null && cachedBandWidth == bandWidth && cachedBase == base && cachedHighlight == highlight) {
            return existing
        }
        val shoulder = lerp(base, highlight, 0.35f)
        val transparentBase = base.copy(alpha = 0f)
        val brush = Brush.linearGradient(
            colorStops = arrayOf(
                0f to transparentBase,
                0.25f to shoulder,
                0.5f to highlight,
                0.75f to shoulder,
                1f to transparentBase,
            ),
            start = Offset.Zero,
            end = Offset(bandWidth, 0f),
        )
        cachedBandWidth = bandWidth
        cachedBase = base
        cachedHighlight = highlight
        cachedBrush = brush
        return brush
    }
}

private val LocalSkeletonAnimation = staticCompositionLocalOf<SkeletonAnimation?> { null }

@Composable
internal fun SkeletonAnimationProvider(content: @Composable () -> Unit) {
    val animation = remember { SkeletonAnimation() }
    val isActive by remember { derivedStateOf { animation.consumers > 0 } }
    if (isActive) {
        LaunchedEffect(animation) {
            animation.progress.snapTo(0f)
            animation.progress.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1350, easing = ShimmerWaveEasing)),
            )
        }
    }
    CompositionLocalProvider(LocalSkeletonAnimation provides animation, content = content)
}

@Composable
internal fun rememberSkeletonProgress(): State<Float> {
    val animation = LocalSkeletonAnimation.current
    SkeletonAnimationConsumer(animation)
    return animation?.progress?.asState() ?: remember { mutableFloatStateOf(0f) }
}

@Composable
private fun SkeletonAnimationConsumer(animation: SkeletonAnimation?) {
    val active = LocalScreenActive.current && LocalWindowFocused.current
    DisposableEffect(animation, active) {
        if (animation != null && active) animation.consumers++
        onDispose {
            if (animation != null && active) animation.consumers--
        }
    }
}

@Composable
internal fun Modifier.skeleton(
    shape: Shape = RoundedCornerShape(6.dp),
): Modifier {
    val progress = rememberSkeletonProgress()
    val base = MaterialTheme.nuvio.colors.skeleton
    val highlight = MaterialTheme.nuvio.colors.shimmer
    val geometry = remember { SkeletonGeometry() }

    return clip(shape)
        .onGloballyPositioned { coordinates ->
            geometry.rootWidth = coordinates.findRootCoordinates().size.width.toFloat()
            geometry.offsetX = coordinates.positionInRoot().x
        }
        .drawWithCache {
            onDrawBehind {
                drawRect(color = base)
                val width = geometry.rootWidth.takeIf { it > 0f } ?: size.width
                val bandWidth = (width * 0.65f).coerceAtLeast(1f)
                val start = (width + bandWidth) * progress.value - bandWidth - geometry.offsetX
                if (start + bandWidth > 0f && start < size.width) {
                    val brush = geometry.bandBrush(bandWidth, base, highlight)
                    translate(left = start) {
                        drawRect(
                            brush = brush,
                            topLeft = Offset.Zero,
                            size = Size(bandWidth, size.height),
                        )
                    }
                }
            }
        }
}

@Composable
internal fun Modifier.shimmer(active: Boolean = true): Modifier {
    if (!active) return this
    val progress = rememberSkeletonProgress()

    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val bandWidth = (size.width * 0.8f).coerceAtLeast(1f)
            val dim = Color.Black.copy(alpha = 0.35f)
            val brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to dim,
                    0.5f to Color.Black,
                    1f to dim,
                ),
                start = Offset.Zero,
                end = Offset(bandWidth, 0f),
            )
            onDrawWithContent {
                drawContent()
                val start = (size.width + bandWidth) * progress.value - bandWidth
                translate(left = start) {
                    drawRect(
                        brush = brush,
                        topLeft = Offset(-start, 0f),
                        size = size,
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
        }
}
