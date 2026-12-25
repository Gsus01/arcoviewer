package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.SymbolVectorGeometry
import java.util.Locale
import kotlin.math.hypot

/** Position and size of a PDF page, as both PDFBox flavours report them. */
class PageBox(
    private val lowerLeftX: Float,
    private val lowerLeftY: Float,
    private val width: Float,
    private val height: Float,
    private val rotation: Int,
) {
    fun toPdf(canonicalX: Float, canonicalY: Float): PdfPoint =
        PdfCoordinateConverter.canonicalToPdfPoint(canonicalX, canonicalY, lowerLeftX, lowerLeftY, width, height, rotation)

    fun toCanonical(pdfX: Float, pdfY: Float): PdfPoint =
        PdfCoordinateConverter.pdfToCanonicalPoint(pdfX, pdfY, lowerLeftX, lowerLeftY, width, height, rotation)

    fun toPdfSize(canonicalSize: Float): Float =
        PdfCoordinateConverter.canonicalSizeToPdfPoints(canonicalSize, width, height, rotation)

    val pointsPerUnit: Float
        get() = PdfCoordinateConverter.visualWidth(width, height, rotation) / CoordinateMapper.CANONICAL_PAGE_WIDTH
}

/**
 * PDF drawing operators for the ink of one page. It is part of the page rather than /Ink annotations because
 * Android's PDF renderer, and with it the Google Drive app, silently skips those.
 */
object PageInk {
    private const val MIN_POINT_DIST_PT = 0.6f

    /** [stateName] registers a graphics state with that opacity (and multiply blending) and returns its name. */
    fun operators(
        box: PageBox,
        strokes: List<ArcoStroke>,
        symbols: List<Pair<Int, SymbolVectorGeometry>>,
        stateName: (alpha: Float, multiply: Boolean) -> String,
    ): ByteArray {
        val out = StringBuilder()
        for (stroke in strokes) {
            val points = simplified(stroke, box)
            if (points.isEmpty()) continue
            val alpha = alphaOf(stroke.colorArgb)
            val opacity = if (stroke.isHighlighter) alpha.coerceIn(0.25f, 0.55f) else alpha.coerceIn(0.1f, 1f)
            out.append("q\n/").append(stateName(opacity, stroke.isHighlighter)).append(" gs\n1 J 1 j\n")
            out.numbers(box.toPdfSize(stroke.size)).append("w\n")
            out.color(stroke.colorArgb).append("RG\n")
            // A tiny segment, so that the round cap leaves a clean dot (e.g. a staccato mark).
            out.path(if (points.size == 1) points + PdfPoint(points[0].x + 0.35f, points[0].y) else points)
            out.append("S\nQ\n")
        }
        for ((argb, geometry) in symbols) {
            val contours = geometry.contours.filter { it.points.size >= 2 }
            if (contours.isEmpty()) continue
            out.append("q\n/").append(stateName(alphaOf(argb).coerceIn(0.15f, 1f), false)).append(" gs\n1 J 1 j\n")
            if (!geometry.isFilled) out.numbers(box.toPdfSize(geometry.strokeWidth)).append("w\n")
            out.color(argb).append(if (geometry.isFilled) "rg\n" else "RG\n")
            for (contour in contours) {
                out.path(contour.points.map { box.toPdf(it.x, it.y) })
                if (contour.closed) out.append("h\n")
            }
            // Even-odd fill (`f*`) keeps inner holes in glyphs like 0, 4, p, #, b, ♮ hollow.
            out.append(if (geometry.isFilled) "f*\nQ\n" else "S\nQ\n")
        }
        return out.toString().toByteArray(Charsets.US_ASCII)
    }

    private fun simplified(stroke: ArcoStroke, box: PageBox): List<PdfPoint> {
        val result = ArrayList<PdfPoint>(stroke.points.size)
        stroke.points.forEachIndexed { i, point ->
            val pt = box.toPdf(point.x, point.y)
            val prev = result.lastOrNull()
            if (prev == null || i == stroke.points.lastIndex || hypot(pt.x - prev.x, pt.y - prev.y) >= MIN_POINT_DIST_PT) {
                result += pt
            }
        }
        return result
    }

    private fun alphaOf(argb: Int): Float = (argb ushr 24) / 255f

    private fun StringBuilder.path(points: List<PdfPoint>) =
        points.forEachIndexed { i, pt -> numbers(pt.x, pt.y).append(if (i == 0) "m\n" else "l\n") }

    private fun StringBuilder.color(argb: Int) =
        numbers(((argb shr 16) and 0xFF) / 255f, ((argb shr 8) and 0xFF) / 255f, (argb and 0xFF) / 255f)

    private fun StringBuilder.numbers(vararg values: Float): StringBuilder {
        for (value in values) append(String.format(Locale.US, "%.2f", value)).append(' ')
        return this
    }
}
