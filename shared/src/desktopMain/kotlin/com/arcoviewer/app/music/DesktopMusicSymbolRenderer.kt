package com.arcoviewer.app.music

import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.awt.geom.FlatteningPathIterator
import java.awt.geom.Path2D
import java.awt.geom.PathIterator
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Desktop musical symbol vector engine backed by Steinberg's Bravura (SMuFL) font.
 * Produces identical canonical-space (page width = 1000f) vector contours for both
 * Compose/Skia canvas rendering and PDF `/AP /N` vector export.
 */
class DesktopMusicSymbolRenderer : SymbolVectorProvider {

    private val bravuraFont: Font = loadBravuraFont()
    private val frc = FontRenderContext(AffineTransform(), true, true)
    private val cacheLock = Any()
    private val geometryCache = LinkedHashMap<String, SymbolVectorGeometry>(64, 0.75f, true)

    override fun buildVectorGeometry(symbol: MusicSymbolAnnotation): SymbolVectorGeometry = synchronized(cacheLock) {
        val cacheKey =
            "${symbol.id}_${symbol.kind}_${symbol.centerX}_${symbol.centerY}_${symbol.width}_${symbol.height}_" +
                "${symbol.startX}_${symbol.startY}_${symbol.controlX}_${symbol.controlY}_${symbol.endX}_${symbol.endY}"
        geometryCache[cacheKey]?.let { return it }

        val built = when (symbol.kind) {
            MusicSymbolKind.SLUR -> buildTaperedSlurGeometry(symbol)
            MusicSymbolKind.CRESCENDO -> buildHairpinGeometry(symbol, crescendo = true)
            MusicSymbolKind.DIMINUENDO -> buildHairpinGeometry(symbol, crescendo = false)
            else -> buildSmuflGlyphGeometry(symbol)
        }
        if (geometryCache.size >= 160) {
            val firstKey = geometryCache.keys.firstOrNull()
            if (firstKey != null) geometryCache.remove(firstKey)
        }
        geometryCache[cacheKey] = built
        built
    }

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
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val mt = 1f - t
                val bx = mt * mt * symbol.startX + 2f * mt * t * symbol.controlX + t * t * symbol.endX
                val by = mt * mt * symbol.startY + 2f * mt * t * symbol.controlY + t * t * symbol.endY
                if (distPointToSegment(bx, by, x0, y0, x1, y1) <= radius + 6f) {
                    return true
                }
            }
            return false
        }
        val geom = buildVectorGeometry(symbol)
        val b = geom.bounds
        val pad = max(radius, 14f)
        val left = min(b.left, symbol.centerX - 14f) - pad
        val top = min(b.top, symbol.centerY - 14f) - pad
        val right = max(b.right, symbol.centerX + 14f) + pad
        val bottom = max(b.bottom, symbol.centerY + 14f) + pad
        val segMinX = min(x0, x1)
        val segMaxX = max(x0, x1)
        val segMinY = min(y0, y1)
        val segMaxY = max(y0, y1)
        return segMaxX >= left && segMinX <= right && segMaxY >= top && segMinY <= bottom
    }

    private fun buildSmuflGlyphGeometry(symbol: MusicSymbolAnnotation): SymbolVectorGeometry {
        val glyph = symbol.kind.smuflGlyph ?: return emptyGeometry(symbol)
        val gv = bravuraFont.createGlyphVector(frc, glyph)
        val rawShape = gv.outline
        val rawBounds = rawShape.bounds2D
        if (rawBounds.width < 0.01 || rawBounds.height < 0.01) {
            return emptyGeometry(symbol)
        }

        val targetHeight = (symbol.height * symbol.kind.glyphScaleFactor).coerceIn(18f, 110f)
        val scaleByHeight = targetHeight / rawBounds.height.toFloat()
        val maxTargetWidth = max(symbol.width * 1.25f, targetHeight * 2.4f)
        val scaleByWidth = maxTargetWidth / rawBounds.width.toFloat()
        val scale = min(scaleByHeight, scaleByWidth).toDouble()

        val tx = AffineTransform().apply {
            translate(symbol.centerX.toDouble(), symbol.centerY.toDouble())
            scale(scale, scale)
            translate(-rawBounds.centerX, -rawBounds.centerY)
        }
        val transformed = tx.createTransformedShape(rawShape)
        val contours = flattenShape(transformed, flatness = 0.45, forceClosed = true)
        val tb = transformed.bounds2D
        return SymbolVectorGeometry(
            contours = contours,
            isFilled = true,
            strokeWidth = symbol.strokeWidth.coerceIn(2.0f, 6.5f),
            bounds = RectBounds(tb.minX.toFloat(), tb.minY.toFloat(), tb.maxX.toFloat(), tb.maxY.toFloat()),
        )
    }

    private fun buildHairpinGeometry(symbol: MusicSymbolAnnotation, crescendo: Boolean): SymbolVectorGeometry {
        val halfW = max(symbol.width * 0.5f, 22f)
        val halfH = (symbol.height * 0.5f).coerceIn(7f, 26f)
        val left = symbol.centerX - halfW
        val right = symbol.centerX + halfW
        val top = symbol.centerY - halfH
        val bottom = symbol.centerY + halfH
        val midY = symbol.centerY

        val pts = if (crescendo) {
            listOf(Point2D(right, top), Point2D(left, midY), Point2D(right, bottom))
        } else {
            listOf(Point2D(left, top), Point2D(right, midY), Point2D(left, bottom))
        }
        return SymbolVectorGeometry(
            contours = listOf(SymbolVectorContour(pts, closed = false)),
            isFilled = false,
            strokeWidth = symbol.strokeWidth.coerceIn(2.0f, 6.5f),
            bounds = RectBounds(left, top, right, bottom),
        )
    }

    private fun buildTaperedSlurGeometry(symbol: MusicSymbolAnnotation): SymbolVectorGeometry {
        val dx = symbol.endX - symbol.startX
        val dy = symbol.endY - symbol.startY
        val chord = hypot(dx, dy).coerceAtLeast(1f)
        var nx = -dy / chord
        var ny = dx / chord

        val midX = 0.5f * (symbol.startX + symbol.endX)
        val midY = 0.5f * (symbol.startY + symbol.endY)
        val dot = (symbol.controlX - midX) * nx + (symbol.controlY - midY) * ny
        if (dot < 0f) {
            nx = -nx
            ny = -ny
        }

        val midThickness = (chord * 0.028f).coerceIn(3.2f, 7.2f)
        val outerCtrlX = symbol.controlX + nx * midThickness
        val outerCtrlY = symbol.controlY + ny * midThickness
        val innerCtrlX = symbol.controlX - nx * (midThickness * 0.55f)
        val innerCtrlY = symbol.controlY - ny * (midThickness * 0.55f)

        val path = Path2D.Float(Path2D.WIND_EVEN_ODD).apply {
            moveTo(symbol.startX, symbol.startY)
            quadTo(outerCtrlX, outerCtrlY, symbol.endX, symbol.endY)
            quadTo(innerCtrlX, innerCtrlY, symbol.startX, symbol.startY)
            closePath()
        }
        val contours = flattenShape(path, flatness = 0.45, forceClosed = true)
        val b = path.bounds2D
        return SymbolVectorGeometry(
            contours = contours,
            isFilled = true,
            strokeWidth = symbol.strokeWidth.coerceIn(2.0f, 6.5f),
            bounds = RectBounds(b.minX.toFloat(), b.minY.toFloat(), b.maxX.toFloat(), b.maxY.toFloat()),
        )
    }

    private fun flattenShape(
        shape: java.awt.Shape,
        flatness: Double,
        forceClosed: Boolean,
    ): List<SymbolVectorContour> {
        val contours = mutableListOf<SymbolVectorContour>()
        var current = mutableListOf<Point2D>()
        val iter = FlatteningPathIterator(shape.getPathIterator(null), flatness, 8)
        val coords = DoubleArray(6)
        while (!iter.isDone) {
            when (iter.currentSegment(coords)) {
                PathIterator.SEG_MOVETO -> {
                    if (current.size >= 2) {
                        contours.add(SymbolVectorContour(current, closed = forceClosed))
                    }
                    current = mutableListOf(Point2D(coords[0].toFloat(), coords[1].toFloat()))
                }
                PathIterator.SEG_LINETO -> {
                    current.add(Point2D(coords[0].toFloat(), coords[1].toFloat()))
                }
                PathIterator.SEG_CLOSE -> {
                    if (current.size >= 2) {
                        contours.add(SymbolVectorContour(current, closed = true))
                    }
                    current = mutableListOf()
                }
            }
            iter.next()
        }
        if (current.size >= 2) {
            contours.add(SymbolVectorContour(current, closed = forceClosed))
        }
        return contours
    }

    private fun emptyGeometry(symbol: MusicSymbolAnnotation): SymbolVectorGeometry = SymbolVectorGeometry(
        contours = emptyList(),
        isFilled = true,
        strokeWidth = symbol.strokeWidth.coerceIn(2.0f, 6.5f),
        bounds = RectBounds(symbol.centerX, symbol.centerY, symbol.centerX, symbol.centerY),
    )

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

    companion object {
        private fun loadBravuraFont(): Font {
            val stream = DesktopMusicSymbolRenderer::class.java.classLoader
                ?.getResourceAsStream("fonts/Bravura.otf")
                ?: error("Missing classpath resource fonts/Bravura.otf")
            return stream.use { input ->
                Font.createFont(Font.TRUETYPE_FONT, input).deriveFont(100f)
            }
        }
    }
}
