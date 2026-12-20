package com.Fusion.Btremix.ui.theme

import android.graphics.Matrix
import android.graphics.Path
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.PointTransformer
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.TransformResult
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath
import kotlin.math.cos
import kotlin.math.sin

/**
 * Material 3 Expressive organic polygon presets built on `androidx.graphics.shapes`.
 */
enum class ExpressiveShapeKind {
    SOFT_BURST,
    COOKIE,
    CLOVER,
    SQUIRCLE,
    PILL_CIRCLE,
}

private fun buildPolygon(kind: ExpressiveShapeKind): RoundedPolygon = when (kind) {
    ExpressiveShapeKind.SOFT_BURST -> RoundedPolygon.star(
        numVerticesPerRadius = 10,
        innerRadius = 0.78f,
        rounding = CornerRounding(0.24f),
        innerRounding = CornerRounding(0.24f),
    ).normalized()

    ExpressiveShapeKind.COOKIE -> RoundedPolygon.star(
        numVerticesPerRadius = 8,
        innerRadius = 0.84f,
        rounding = CornerRounding(0.32f),
        innerRounding = CornerRounding(0.32f),
    ).normalized()

    ExpressiveShapeKind.CLOVER -> RoundedPolygon.star(
        numVerticesPerRadius = 4,
        innerRadius = 0.62f,
        rounding = CornerRounding(0.38f),
        innerRounding = CornerRounding(0.18f),
    ).normalized()

    ExpressiveShapeKind.SQUIRCLE -> RoundedPolygon(
        numVertices = 4,
        rounding = CornerRounding(0.35f),
    ).transformed(
        rotate45Transformer,
    ).normalized()

    ExpressiveShapeKind.PILL_CIRCLE -> RoundedPolygon.circle(
        numVertices = 8,
    ).normalized()
}

private val rotate45Transformer = PointTransformer { x, y ->
    val rad = Math.toRadians(45.0)
    val c = cos(rad).toFloat()
    val s = sin(rad).toFloat()
    TransformResult(x * c - y * s, x * s + y * c)
}

private val polygonCache: Map<ExpressiveShapeKind, RoundedPolygon> =
    ExpressiveShapeKind.entries.associateWith(::buildPolygon)

/**
 * Cached resting [Shape] for one [ExpressiveShapeKind], skipping path generation across recompositions.
 */
data class StaticPolygonShape(
    private val kind: ExpressiveShapeKind,
) : Shape {
    private val matrix = Matrix()
    private val cachedPath = Path()
    private var lastWidth = -1f
    private var lastHeight = -1f

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        if (size.width != lastWidth || size.height != lastHeight) {
            lastWidth = size.width
            lastHeight = size.height
            polygonCache.getValue(kind).toPath(cachedPath)
            matrix.reset()
            matrix.setScale(size.width, size.height)
            cachedPath.transform(matrix)
        }
        return Outline.Generic(cachedPath.asComposePath())
    }
}

/**
 * Compose [Shape] that draws a frame of a [Morph] between two normalized [RoundedPolygon]s.
 */
data class MorphPolygonShape(
    private val morph: Morph,
    private val percentage: Float,
) : Shape {
    private val matrix = Matrix()
    private val cachedPath = Path()
    private var lastWidth = -1f
    private var lastHeight = -1f
    private var lastPercentage = Float.NaN

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        if (size.width != lastWidth || size.height != lastHeight || percentage != lastPercentage) {
            lastWidth = size.width
            lastHeight = size.height
            lastPercentage = percentage
            morph.toPath(progress = percentage, path = cachedPath)
            matrix.reset()
            matrix.setScale(size.width, size.height)
            cachedPath.transform(matrix)
        }
        return Outline.Generic(cachedPath.asComposePath())
    }
}

/**
 * Smoothly morphs between [ExpressiveShapeKind] silhouettes using [DcMotion.bouncySpatial].
 */
@Composable
fun rememberExpressiveMorphShape(target: ExpressiveShapeKind): Shape {
    var previous by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    val morph = remember(previous, target) {
        Morph(
            start = polygonCache.getValue(previous),
            end = polygonCache.getValue(target),
        )
    }

    LaunchedEffect(target) {
        if (target != previous) {
            progress.snapTo(0f)
            progress.animateTo(1f, DcMotion.bouncySpatial)
            previous = target
        }
    }

    return if (previous == target && !progress.isRunning) {
        remember(target) { StaticPolygonShape(target) }
    } else {
        val percentage = progress.value
        remember(morph, percentage) { MorphPolygonShape(morph = morph, percentage = percentage) }
    }
}
