package com.arcoviewer.app.music

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class SymbolVectorContour(
    val points: List<Point2D>,
    val closed: Boolean,
)

data class SymbolVectorGeometry(
    val contours: List<SymbolVectorContour>,
    val isFilled: Boolean,
    val strokeWidth: Float,
    val bounds: RectF,
)

/**
 * Renders recognized musical symbols in canonical page coordinates (width = 1000f) using
 * Steinberg's Bravura (SMuFL) font for glyphs and crisp engraved vector paths for slurs/hairpins.
 * The same vector geometry drives both on-screen Canvas rendering and PDF /AP vector export.
 */
class MusicSymbolRenderer(context: Context) {

    private val bravuraTypeface: Typeface = Typeface.createFromAsset(context.assets, "fonts/Bravura.otf")

    private val glyphMeasurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bravuraTypeface
        textSize = 100f
        style = Paint.Style.FILL
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val cacheLock = Any()
    private val pathCache = LinkedHashMap<String, Pair<Path, Boolean>>(64, 0.75f, true)

    fun draw(canvas: Canvas, symbol: MusicSymbolAnnotation) {
        val (path, isFilled) = getOrBuildPath(symbol)
        if (isFilled) {
            fillPaint.color = symbol.colorArgb
            canvas.drawPath(path, fillPaint)
        } else {
            strokePaint.color = symbol.colorArgb
            strokePaint.strokeWidth = symbol.strokeWidth.coerceIn(2.0f, 6.5f)
            canvas.drawPath(path, strokePaint)
        }
    }

    /**
     * Tests whether an eraser sweep segment intersects a symbol's visual bounds (or slur curve).
     */
    fun intersectsEraserSegment(
        symbol: MusicSymbolAnnotation,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        radius: Float,
    ): Boolean {
        if (symbol.kind == MusicSymbolKind.SLUR) {
            val steps = 24
            val hitRadius = radius + 8f
            for (i in 0..steps) {
                val t = i / steps.toFloat()
                val mt = 1f - t
                val bx = mt * mt * symbol.startX + 2f * mt * t * symbol.controlX + t * t * symbol.endX
                val by = mt * mt * symbol.startY + 2f * mt * t * symbol.controlY + t * t * symbol.endY
                if (distPointToSegment(bx, by, x0, y0, x1, y1) <= hitRadius) return true
            }
            return false
        }

        // Use the actual rendered vector path bounds so wide/clamped glyphs (e.g. pp, mf, small digits)
        // always erase wherever ink is visible on screen.
        val (path, _) = getOrBuildPath(symbol)
        val bounds = RectF()
        path.computeBounds(bounds, true)
        val left = min(bounds.left, symbol.centerX - max(symbol.width * 0.5f, 14f)) - radius
        val right = max(bounds.right, symbol.centerX + max(symbol.width * 0.5f, 14f)) + radius
        val top = min(bounds.top, symbol.centerY - max(symbol.height * 0.5f, 14f)) - radius
        val bottom = max(bounds.bottom, symbol.centerY + max(symbol.height * 0.5f, 14f)) + radius

        val segMinX = min(x0, x1)
        val segMaxX = max(x0, x1)
        val segMinY = min(y0, y1)
        val segMaxY = max(y0, y1)
        return segMaxX >= left && segMinX <= right && segMaxY >= top && segMinY <= bottom
    }

    /**
     * Flattens the symbol's vector path into clean polyline contours for PDF /AP appearance streams.
     */
    fun extractGeometryForPdf(symbol: MusicSymbolAnnotation): SymbolVectorGeometry = synchronized(cacheLock) {
        val (path, isFilled) = getOrBuildPath(symbol)
        val bounds = RectF()
        path.computeBounds(bounds, true)

        val contours = mutableListOf<SymbolVectorContour>()
        val pm = PathMeasure(path, false)
        val pos = FloatArray(2)
        do {
            val len = pm.length
            if (len > 0.2f) {
                val step = (len / 28f).coerceIn(0.6f, 2.5f)
                val samples = (len / step).toInt().coerceIn(8, 120)
                val pts = ArrayList<Point2D>(samples + 1)
                for (i in 0..samples) {
                    val d = (len * i / samples).coerceAtMost(len)
                    if (pm.getPosTan(d, pos, null)) {
                        pts.add(Point2D(pos[0], pos[1]))
                    }
                }
                if (pts.size >= 2) {
                    contours.add(SymbolVectorContour(pts, closed = isFilled || pm.isClosed))
                }
            }
        } while (pm.nextContour())

        SymbolVectorGeometry(
            contours = contours,
            isFilled = isFilled,
            strokeWidth = symbol.strokeWidth.coerceIn(2.0f, 6.5f),
            bounds = bounds,
        )
    }

    private fun getOrBuildPath(symbol: MusicSymbolAnnotation): Pair<Path, Boolean> = synchronized(cacheLock) {
        val cacheKey = "${symbol.id}_${symbol.kind}_${symbol.centerX}_${symbol.centerY}_${symbol.width}_${symbol.height}"
        pathCache[cacheKey]?.let { return it }

        val built = when (symbol.kind) {
            MusicSymbolKind.SLUR -> buildTaperedSlurPath(symbol) to true
            MusicSymbolKind.CRESCENDO -> buildHairpinPath(symbol, crescendo = true) to false
            MusicSymbolKind.DIMINUENDO -> buildHairpinPath(symbol, crescendo = false) to false
            else -> buildSmuflGlyphPath(symbol) to true
        }
        if (pathCache.size >= 120) {
            val firstKey = pathCache.keys.firstOrNull()
            if (firstKey != null) pathCache.remove(firstKey)
        }
        pathCache[cacheKey] = built
        built
    }

    private fun buildSmuflGlyphPath(symbol: MusicSymbolAnnotation): Path {
        val glyph = symbol.kind.smuflGlyph ?: return Path()
        val rawPath = Path()
        glyphMeasurePaint.getTextPath(glyph, 0, glyph.length, 0f, 0f, rawPath)
        val rawBounds = RectF()
        rawPath.computeBounds(rawBounds, true)
        if (rawBounds.width() <= 0.1f || rawBounds.height() <= 0.1f) return rawPath

        val targetHeight = (symbol.height * symbol.kind.glyphScaleFactor).coerceIn(18f, 110f)
        val scaleByHeight = targetHeight / rawBounds.height()
        // Prevent ultra-wide dynamics (like sfz/mf) from overflowing horizontally past drawn box.
        val maxTargetWidth = max(symbol.width * 1.25f, targetHeight * 2.4f)
        val scaleByWidth = maxTargetWidth / rawBounds.width()
        val scale = min(scaleByHeight, scaleByWidth)

        val matrix = Matrix().apply {
            postTranslate(-rawBounds.centerX(), -rawBounds.centerY())
            postScale(scale, scale)
            postTranslate(symbol.centerX, symbol.centerY)
        }
        rawPath.transform(matrix)
        rawPath.fillType = Path.FillType.EVEN_ODD
        return rawPath
    }

    private fun buildHairpinPath(symbol: MusicSymbolAnnotation, crescendo: Boolean): Path {
        val halfW = max(symbol.width * 0.5f, 22f)
        val halfH = (symbol.height * 0.5f).coerceIn(7f, 26f)
        val left = symbol.centerX - halfW
        val right = symbol.centerX + halfW
        val top = symbol.centerY - halfH
        val bottom = symbol.centerY + halfH
        val midY = symbol.centerY

        return Path().apply {
            if (crescendo) {
                moveTo(right, top)
                lineTo(left, midY)
                lineTo(right, bottom)
            } else {
                moveTo(left, top)
                lineTo(right, midY)
                lineTo(left, bottom)
            }
        }
    }

    /**
     * Engraved music slur: two quadratic Bézier curves sharing exact endpoints with a tapered
     * center thickness (thickest at the arch peak, pointed at both tips).
     */
    private fun buildTaperedSlurPath(symbol: MusicSymbolAnnotation): Path {
        val dx = symbol.endX - symbol.startX
        val dy = symbol.endY - symbol.startY
        val chord = hypot(dx, dy).coerceAtLeast(1f)
        var nx = -dy / chord
        var ny = dx / chord

        // Ensure normal points outward in the same direction as the arch.
        val midX = 0.5f * (symbol.startX + symbol.endX)
        val midY = 0.5f * (symbol.startY + symbol.endY)
        val dot = (symbol.controlX - midX) * nx + (symbol.controlY - midY) * ny
        if (dot < 0f) {
            nx = -nx
            ny = -ny
        }

        // Musical slur thickness scales subtly with span (classic engraving weight).
        val midThickness = (chord * 0.028f).coerceIn(3.2f, 7.2f)
        val outerCtrlX = symbol.controlX + nx * midThickness
        val outerCtrlY = symbol.controlY + ny * midThickness
        val innerCtrlX = symbol.controlX - nx * (midThickness * 0.55f)
        val innerCtrlY = symbol.controlY - ny * (midThickness * 0.55f)

        return Path().apply {
            moveTo(symbol.startX, symbol.startY)
            quadTo(outerCtrlX, outerCtrlY, symbol.endX, symbol.endY)
            quadTo(innerCtrlX, innerCtrlY, symbol.startX, symbol.startY)
            close()
            fillType = Path.FillType.EVEN_ODD
        }
    }

    private fun distPointToSegment(px: Float, py: Float, x0: Float, y0: Float, x1: Float, y1: Float): Float {
        val dx = x1 - x0
        val dy = y1 - y0
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-4f) return hypot(px - x0, py - y0)
        val t = (((px - x0) * dx + (py - y0) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = x0 + t * dx
        val projY = y0 + t * dy
        return hypot(px - projX, py - projY)
    }
}
