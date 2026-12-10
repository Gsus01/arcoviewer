package com.arcoviewer.app.pdf

import android.content.Context
import android.graphics.Color
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolRenderer
import com.arcoviewer.app.storage.AtomicFileIO
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.hypot

/**
 * Injects ArcoViewer Ink strokes as standard PDF /Ink annotations complete with /AP appearance streams
 * so Google Drive Web, Drive Android, Adobe Acrobat, and iPad readers all render them identically,
 * while preserving annotations made by other musicians.
 */
object PdfInkExporter {
    private const val ANNOTATION_NAME_PREFIX = "arcoviewer_"
    private const val MIN_POINT_DIST_PT = 0.6f

    /**
     * Removes only ArcoViewer-created annotations from [sourcePdf] and writes the cleaned base PDF to [destPdf].
     * Returns true if any ArcoViewer annotations were found and stripped.
     */
    suspend fun stripArcoViewerAnnotations(sourcePdf: File, destPdf: File): Boolean = withContext(Dispatchers.IO) {
        val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
        var strippedAny = false
        try {
            var wroteTmp = false
            PDDocument.load(sourcePdf).use { doc ->
                for (page in doc.pages) {
                    val annotations = page.annotations
                    val iterator = annotations.iterator()
                    while (iterator.hasNext()) {
                        val annot = iterator.next()
                        val name = annot.annotationName.orEmpty()
                        if (name.startsWith(ANNOTATION_NAME_PREFIX)) {
                            iterator.remove()
                            strippedAny = true
                        }
                    }
                }
                if (strippedAny || sourcePdf.absolutePath != destPdf.absolutePath) {
                    doc.save(tmp)
                    wroteTmp = true
                }
            }
            if (wroteTmp) {
                AtomicFileIO.replaceTarget(tmp, destPdf)
            } else {
                tmp.delete()
            }
            strippedAny
        } catch (t: Throwable) {
            if (tmp.exists()) tmp.delete()
            throw t
        }
    }

    /**
     * Produces [destPdf] from [basePdf] with all [strokesByPage] and [symbolsByPage] embedded as
     * standard PDF annotations with explicit /AP /N vector appearance streams.
     * Existing non-ArcoViewer annotations on [basePdf] are left untouched.
     */
    suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>> = emptyMap(),
        symbolRenderer: MusicSymbolRenderer? = null,
    ) = withContext(Dispatchers.IO) {
        val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
        try {
            PDDocument.load(basePdf).use { doc ->
                val pageCount = doc.numberOfPages
                for (pageIndex in 0 until pageCount) {
                    val page = doc.getPage(pageIndex)
                    val annotations = page.annotations

                    // Replace only previous ArcoViewer annotations so other musicians' markings remain intact.
                    annotations.removeAll { it.annotationName.orEmpty().startsWith(ANNOTATION_NAME_PREFIX) }

                    val pageStrokes = strokesByPage[pageIndex].orEmpty()
                    pageStrokes.forEachIndexed { strokeIdx, stroke ->
                        buildInkAnnotation(doc, page, stroke, pageIndex, strokeIdx)?.let { annot ->
                            annotations.add(annot)
                        }
                    }

                    val pageSymbols = symbolsByPage[pageIndex].orEmpty()
                    if (pageSymbols.isNotEmpty() && symbolRenderer != null) {
                        pageSymbols.forEachIndexed { symIdx, symbol ->
                            buildSymbolAnnotation(doc, page, symbol, symbolRenderer, pageIndex, symIdx)?.let { annot ->
                                annotations.add(annot)
                            }
                        }
                    }
                }
                doc.save(tmp)
            }
            AtomicFileIO.replaceTarget(tmp, destPdf)
        } catch (t: Throwable) {
            if (tmp.exists()) tmp.delete()
            throw t
        }
    }

    private fun buildSymbolAnnotation(
        doc: PDDocument,
        page: PDPage,
        symbol: MusicSymbolAnnotation,
        renderer: MusicSymbolRenderer,
        pageIndex: Int,
        symbolIndex: Int,
    ): PDAnnotationMarkup? {
        val box = page.cropBox ?: page.mediaBox ?: return null
        val rotation = page.rotation
        val geom = renderer.extractGeometryForPdf(symbol)
        if (geom.contours.isEmpty()) return null

        val pdfContours = geom.contours.map { contour ->
            contour.points.map { pt ->
                PdfCoordinateConverter.canonicalToPdfPoint(
                    canonicalX = pt.x,
                    canonicalY = pt.y,
                    boxLowerLeftX = box.lowerLeftX,
                    boxLowerLeftY = box.lowerLeftY,
                    boxWidth = box.width,
                    boxHeight = box.height,
                    rotationDegrees = rotation,
                )
            } to contour.closed
        }

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for ((pts, _) in pdfContours) {
            for (pt in pts) {
                if (pt.x < minX) minX = pt.x
                if (pt.x > maxX) maxX = pt.x
                if (pt.y < minY) minY = pt.y
                if (pt.y > maxY) maxY = pt.y
            }
        }
        if (minX > maxX || minY > maxY) return null

        val lineWidth = PdfCoordinateConverter.canonicalSizeToPdfPoints(
            canonicalSize = geom.strokeWidth,
            boxWidth = box.width,
            boxHeight = box.height,
            rotationDegrees = rotation,
        )
        val pad = if (geom.isFilled) 2f else lineWidth + 2f
        val rect = PDRectangle(
            minX - pad,
            minY - pad,
            (maxX - minX) + pad * 2f,
            (maxY - minY) + pad * 2f,
        )

        val r = Color.red(symbol.colorArgb) / 255f
        val g = Color.green(symbol.colorArgb) / 255f
        val b = Color.blue(symbol.colorArgb) / 255f
        val alpha = (Color.alpha(symbol.colorArgb) / 255f).coerceIn(0.15f, 1.0f)

        val dict = COSDictionary().apply {
            setItem(COSName.TYPE, COSName.ANNOT)
            setItem(COSName.SUBTYPE, COSName.getPDFName("Stamp"))
        }
        val annot = PDAnnotationMarkup(dict)
        annot.rectangle = rect
        annot.annotationName = "${ANNOTATION_NAME_PREFIX}sym_p${pageIndex}_s${symbolIndex}"
        annot.isPrinted = true
        annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
        annot.constantOpacity = alpha

        val stream = PDAppearanceStream(doc)
        stream.bBox = PDRectangle(0f, 0f, rect.width, rect.height)
        val gs = PDExtendedGraphicsState().apply {
            strokingAlphaConstant = alpha
            nonStrokingAlphaConstant = alpha
        }
        val resources = PDResources()
        val gsName = resources.add(gs)
        stream.resources = resources

        val ox = rect.lowerLeftX
        val oy = rect.lowerLeftY
        val sb = StringBuilder(512)
        sb.append("q\n")
        sb.append("/").append(gsName.name).append(" gs\n")
        if (geom.isFilled) {
            sb.append(fmt(r)).append(' ').append(fmt(g)).append(' ').append(fmt(b)).append(" rg\n")
        } else {
            sb.append("1 J 1 j\n")
            sb.append(fmt(lineWidth)).append(" w\n")
            sb.append(fmt(r)).append(' ').append(fmt(g)).append(' ').append(fmt(b)).append(" RG\n")
        }

        for ((pts, closed) in pdfContours) {
            if (pts.size < 2) continue
            val first = pts.first()
            sb.append(fmt(first.x - ox)).append(' ').append(fmt(first.y - oy)).append(" m\n")
            for (i in 1 until pts.size) {
                val p = pts[i]
                sb.append(fmt(p.x - ox)).append(' ').append(fmt(p.y - oy)).append(" l\n")
            }
            if (closed) sb.append("h\n")
        }
        // Even-odd fill (`f*`) keeps inner holes in glyphs like 0, 4, p, #, b, ♮ hollow.
        sb.append(if (geom.isFilled) "f*\nQ\n" else "S\nQ\n")

        stream.cosObject.createOutputStream().use { out ->
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        }
        annot.appearance = PDAppearanceDictionary().apply {
            setNormalAppearance(stream)
        }
        return annot
    }

    private fun buildInkAnnotation(
        doc: PDDocument,
        page: PDPage,
        stroke: ArcoStroke,
        pageIndex: Int,
        strokeIndex: Int,
    ): PDAnnotationMarkup? {
        val count = stroke.points.size
        if (count <= 0) return null

        val box = page.cropBox ?: page.mediaBox ?: return null
        val rotation = page.rotation
        val rawPoints = ArrayList<PdfPoint>(count)

        var lastPt: PdfPoint? = null
        for (i in 0 until count) {
            val sPt = stroke.points[i]
            val pt = PdfCoordinateConverter.canonicalToPdfPoint(
                canonicalX = sPt.x,
                canonicalY = sPt.y,
                boxLowerLeftX = box.lowerLeftX,
                boxLowerLeftY = box.lowerLeftY,
                boxWidth = box.width,
                boxHeight = box.height,
                rotationDegrees = rotation,
            )
            val prev = lastPt
            if (prev == null || i == count - 1 || hypot(pt.x - prev.x, pt.y - prev.y) >= MIN_POINT_DIST_PT) {
                rawPoints.add(pt)
                lastPt = pt
            }
        }
        if (rawPoints.isEmpty()) return null

        val isHighlighter = stroke.isHighlighter
        val lineWidth = PdfCoordinateConverter.canonicalSizeToPdfPoints(
            canonicalSize = stroke.size,
            boxWidth = box.width,
            boxHeight = box.height,
            rotationDegrees = rotation,
        )
        val argb = stroke.colorArgb
        val r = Color.red(argb) / 255f
        val g = Color.green(argb) / 255f
        val b = Color.blue(argb) / 255f
        val alpha = if (isHighlighter) {
            (Color.alpha(argb) / 255f).coerceIn(0.25f, 0.55f)
        } else {
            (Color.alpha(argb) / 255f).coerceIn(0.1f, 1.0f)
        }

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (pt in rawPoints) {
            if (pt.x < minX) minX = pt.x
            if (pt.x > maxX) maxX = pt.x
            if (pt.y < minY) minY = pt.y
            if (pt.y > maxY) maxY = pt.y
        }
        val pad = lineWidth + 2f
        val rect = PDRectangle(
            minX - pad,
            minY - pad,
            (maxX - minX) + pad * 2f,
            (maxY - minY) + pad * 2f,
        )

        val dict = COSDictionary().apply {
            setItem(COSName.TYPE, COSName.ANNOT)
            setItem(COSName.SUBTYPE, COSName.getPDFName("Ink"))
        }
        val annot = PDAnnotationMarkup(dict)
        annot.rectangle = rect
        annot.annotationName = "${ANNOTATION_NAME_PREFIX}p${pageIndex}_s${strokeIndex}"
        annot.isPrinted = true
        annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
        annot.constantOpacity = alpha
        annot.borderStyle = PDBorderStyleDictionary().apply {
            width = lineWidth
            style = PDBorderStyleDictionary.STYLE_SOLID
        }

        // Standard PDF /InkList: array of stroke coordinate arrays [ [x0, y0, x1, y1, ...] ].
        val pathArray = COSArray()
        for (pt in rawPoints) {
            pathArray.add(COSFloat(pt.x))
            pathArray.add(COSFloat(pt.y))
        }
        val inkList = COSArray().apply { add(pathArray) }
        annot.cosObject.setItem(COSName.getPDFName("InkList"), inkList)

        // Build explicit /AP /N appearance stream so Google Drive Web & Android PdfRenderer display strokes accurately.
        val appearance = buildAppearanceStream(
            doc = doc,
            rect = rect,
            points = rawPoints,
            r = r,
            g = g,
            b = b,
            alpha = alpha,
            lineWidth = lineWidth,
            useMultiply = isHighlighter,
        )
        annot.appearance = PDAppearanceDictionary().apply {
            setNormalAppearance(appearance)
        }
        return annot
    }

    private fun buildAppearanceStream(
        doc: PDDocument,
        rect: PDRectangle,
        points: List<PdfPoint>,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
        lineWidth: Float,
        useMultiply: Boolean,
    ): PDAppearanceStream {
        val stream = PDAppearanceStream(doc)
        stream.bBox = PDRectangle(0f, 0f, rect.width, rect.height)

        val gs = PDExtendedGraphicsState().apply {
            strokingAlphaConstant = alpha
            nonStrokingAlphaConstant = alpha
            if (useMultiply) {
                blendMode = BlendMode.MULTIPLY
            }
        }
        val resources = PDResources()
        val gsName = resources.add(gs)
        stream.resources = resources

        val sb = StringBuilder(points.size * 20 + 96)
        sb.append("q\n")
        sb.append("/").append(gsName.name).append(" gs\n")
        // Round line cap (1 J) and round line join (1 j) give smooth calligraphic / musical strokes.
        sb.append("1 J 1 j\n")
        sb.append(fmt(lineWidth)).append(" w\n")
        sb.append(fmt(r)).append(' ').append(fmt(g)).append(' ').append(fmt(b)).append(" RG\n")

        val ox = rect.lowerLeftX
        val oy = rect.lowerLeftY
        val first = points.first()
        sb.append(fmt(first.x - ox)).append(' ').append(fmt(first.y - oy)).append(" m\n")
        if (points.size == 1) {
            // Tiny segment so round cap renders a clean dot (e.g., staccato mark).
            sb.append(fmt(first.x - ox + 0.35f)).append(' ').append(fmt(first.y - oy)).append(" l\n")
        } else {
            for (i in 1 until points.size) {
                val p = points[i]
                sb.append(fmt(p.x - ox)).append(' ').append(fmt(p.y - oy)).append(" l\n")
            }
        }
        sb.append("S\nQ\n")

        stream.cosObject.createOutputStream().use { out ->
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        }
        return stream
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)
}

class AndroidPdfAnnotationBackend(context: Context) : PdfAnnotationBackend {
    private val appContext = context.applicationContext
    private val symbolRenderer by lazy { MusicSymbolRenderer(appContext) }

    override suspend fun stripArcoViewerAnnotations(sourcePdf: File, destPdf: File): Boolean =
        PdfInkExporter.stripArcoViewerAnnotations(sourcePdf, destPdf)

    override suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>>,
    ) {
        PdfInkExporter.exportWithStrokes(
            basePdf = basePdf,
            destPdf = destPdf,
            strokesByPage = strokesByPage,
            symbolsByPage = symbolsByPage,
            symbolRenderer = if (symbolsByPage.isNotEmpty()) symbolRenderer else null,
        )
    }
}
