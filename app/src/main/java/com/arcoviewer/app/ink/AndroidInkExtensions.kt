package com.arcoviewer.app.ink

import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.storage.decode
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import java.io.ByteArrayInputStream

fun InkToolState.toBrush(): Brush = when (tool) {
    InkTool.HIGHLIGHTER -> Brush.createWithColorIntArgb(
        family = StockBrushes.highlighter(),
        colorIntArgb = activeColorArgb,
        size = highlighterSize,
        epsilon = InkToolState.BRUSH_EPSILON,
    )
    else -> Brush.createWithColorIntArgb(
        family = StockBrushes.pressurePen(),
        colorIntArgb = activeColorArgb,
        size = penSize,
        epsilon = InkToolState.BRUSH_EPSILON,
    )
}

/** A stroke as it is saved ([data]) together with its drawable form, which is expensive to build. */
class InkStroke(val data: ArcoStroke) {
    /** Null if Jetpack Ink rejects the points; the stroke is still kept and synchronised. */
    val ink: Stroke? by lazy { runCatching { data.toJetpackStroke() }.getOrNull() }
}

fun Stroke.toArcoStroke(): ArcoStroke {
    val isHighlighter = brush.family == StockBrushes.highlighter()
    val count = inputs.size
    val points = ArrayList<ArcoStrokePoint>(count)
    val scratch = StrokeInput()
    for (i in 0 until count) {
        inputs.populate(i, scratch)
        points.add(
            ArcoStrokePoint(
                x = scratch.x,
                y = scratch.y,
                pressure = if (scratch.pressure.isFinite() && scratch.pressure >= 0f) scratch.pressure else 0.5f,
                elapsedTimeMillis = scratch.elapsedTimeMillis,
            ),
        )
    }
    return ArcoStroke(
        familyCode = if (isHighlighter) InkToolState.FAMILY_HIGHLIGHTER else InkToolState.FAMILY_PEN,
        colorArgb = brush.colorIntArgb,
        size = brush.size,
        epsilon = brush.epsilon,
        points = points,
    )
}

fun ArcoStroke.toJetpackStroke(): Stroke {
    val safeSize = if (size.isFinite() && size > 0f) size else 4.0f
    val safeEpsilon = if (epsilon.isFinite()) epsilon.coerceAtLeast(0.05f) else InkToolState.BRUSH_EPSILON
    val family = if (isHighlighter) StockBrushes.highlighter() else StockBrushes.pressurePen()
    val brush = Brush.createWithColorIntArgb(
        family = family,
        colorIntArgb = colorArgb,
        size = safeSize,
        epsilon = safeEpsilon,
    )
    val batch = MutableStrokeInputBatch()
    var prevTime = -1L
    for (pt in points) {
        if (!pt.x.isFinite() || !pt.y.isFinite()) continue
        val safeTime = pt.elapsedTimeMillis.coerceIn(0L, Long.MAX_VALUE - 10_000L)
        val time = if (safeTime > prevTime) safeTime else prevTime + 1L
        prevTime = time
        val safePressure = if (pt.pressure.isFinite()) pt.pressure.coerceIn(0f, 1f) else 0.5f
        batch.add(
            type = InputToolType.STYLUS,
            x = pt.x,
            y = pt.y,
            elapsedTimeMillis = time,
            pressure = safePressure,
        )
    }
    return Stroke(brush, batch.toImmutable())
}

fun decodeLegacyV1AndroidStroke(
    familyCode: Int,
    colorArgb: Int,
    size: Float,
    epsilon: Float,
    bytes: ByteArray,
): ArcoStroke? = runCatching {
    val family = if (familyCode == InkToolState.FAMILY_HIGHLIGHTER) {
        StockBrushes.highlighter()
    } else {
        StockBrushes.pressurePen()
    }
    val brush = Brush.createWithColorIntArgb(
        family = family,
        colorIntArgb = colorArgb,
        size = size,
        epsilon = epsilon,
    )
    val batch = StrokeInputBatch.decode(ByteArrayInputStream(bytes))
    Stroke(brush, batch).toArcoStroke()
}.getOrNull()
