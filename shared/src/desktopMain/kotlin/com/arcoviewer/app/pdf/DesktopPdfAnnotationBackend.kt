package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.DesktopMusicSymbolRenderer
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.SymbolVectorProvider
import com.arcoviewer.app.storage.AtomicFileIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSFloat
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.blend.BlendMode
import org.apache.pdfbox.pdmodel.graphics.color.PDColor
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import java.io.File
import java.util.Locale
import kotlin.math.hypot

/**
 * Desktop [PdfAnnotationBackend] powered by Apache PDFBox 3.
 * Produces standard PDF `/Ink` and `/Stamp` annotations with explicit `/AP /N` vector appearance streams
 * identical to Android's `PdfInkExporter`, while preserving annotations from other musicians.
 */
class DesktopPdfAnnotationBackend(
    private val symbolVectorProvider: SymbolVectorProvider = DesktopMusicSymbolRenderer(),
) : PdfAnnotationBackend {

    override suspend fun stripArcoViewerAnnotations(sourcePdf: File, destPdf: File): Boolean =
        withContext(Dispatchers.IO) {
            val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
            var strippedAny = false
            try {
                var wroteTmp = false
                // Load from byte buffer so Windows never holds a read lock when sourcePdf == destPdf.
                val sourceBytes = sourcePdf.readBytes()
                Loader.loadPDF(RandomAccessReadBuffer(sourceBytes)).use { doc ->
                    for (page in doc.pages) {
                        val existing = page.annotations
                        val kept = existing.filterNot { it.annotationName.orEmpty().startsWith(ANNOTATION_NAME_PREFIX) }
                        if (kept.size != existing.size) {
                            page.annotations = kept
                            strippedAny = true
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

    override suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>>,
    ) = withContext(Dispatchers.IO) {
        val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
        try {
            val baseBytes = basePdf.readBytes()
            Loader.loadPDF(RandomAccessReadBuffer(baseBytes)).use { doc ->
                val pageCount = doc.numberOfPages
                for (pageIndex in 0 until pageCount) {
                    val page = doc.getPage(pageIndex)
                    val updated = page.annotations
                        .filterNot { it.annotationName.orEmpty().startsWith(ANNOTATION_NAME_PREFIX) }
                        .toMutableList()

                    val pageStrokes = strokesByPage[pageIndex].orEmpty()
                    pageStrokes.forEachIndexed { strokeIdx, stroke ->
                        buildInkAnnotation(doc, page, stroke, pageIndex, strokeIdx)?.let { annot ->
                            updated.add(annot)
                        }
                    }

                    val pageSymbols = symbolsByPage[pageIndex].orEmpty()
                    pageSymbols.forEachIndexed { symIdx, symbol ->
                        buildSymbolAnnotation(doc, page, symbol, pageIndex, symIdx)?.let { annot ->
                            updated.add(annot)
                        }
                    }
                    page.annotations = updated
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
        pageIndex: Int,
        symbolIndex: Int,
    ): PDAnnotationMarkup? {
        val box = page.cropBox ?: page.mediaBox ?: return null
        val rotation = page.rotation
        val geom = symbolVectorProvider.buildVectorGeometry(symbol) ?: return null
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

        val r = argbRed(symbol.colorArgb)
        val g = argbGreen(symbol.colorArgb)
        val b = argbBlue(symbol.colorArgb)
        val alpha = argbAlpha(symbol.colorArgb).coerceIn(0.15f, 1.0f)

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
        val r = argbRed(stroke.colorArgb)
        val g = argbGreen(stroke.colorArgb)
        val b = argbBlue(stroke.colorArgb)
        val alpha = if (isHighlighter) {
            argbAlpha(stroke.colorArgb).coerceIn(0.25f, 0.55f)
        } else {
            argbAlpha(stroke.colorArgb).coerceIn(0.1f, 1.0f)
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

        val inkList = COSArray()
        val pathArray = COSArray()
        for (pt in rawPoints) {
            pathArray.add(COSFloat(pt.x))
            pathArray.add(COSFloat(pt.y))
        }
        inkList.add(pathArray)

        val dict = COSDictionary().apply {
            setItem(COSName.TYPE, COSName.ANNOT)
            setItem(COSName.SUBTYPE, COSName.getPDFName("Ink"))
            setItem(COSName.getPDFName("InkList"), inkList)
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

        val appearance = buildAppearanceStream(
            doc = doc,
            rect = rect,
            points = rawPoints,
            lineWidth = lineWidth,
            r = r,
            g = g,
            b = b,
            alpha = alpha,
            isHighlighter = isHighlighter,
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
        lineWidth: Float,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
        isHighlighter: Boolean,
    ): PDAppearanceStream {
        val stream = PDAppearanceStream(doc)
        stream.bBox = PDRectangle(0f, 0f, rect.width, rect.height)

        val gs = PDExtendedGraphicsState().apply {
            strokingAlphaConstant = alpha
            nonStrokingAlphaConstant = alpha
            if (isHighlighter) {
                blendMode = BlendMode.MULTIPLY
            }
        }
        val resources = PDResources()
        val gsName = resources.add(gs)
        stream.resources = resources

        val sb = StringBuilder(points.size * 18 + 96)
        sb.append("q\n")
        sb.append("/").append(gsName.name).append(" gs\n")
        sb.append("1 J 1 j\n")
        sb.append(fmt(lineWidth)).append(" w\n")
        sb.append(fmt(r)).append(' ').append(fmt(g)).append(' ').append(fmt(b)).append(" RG\n")

        val ox = rect.lowerLeftX
        val oy = rect.lowerLeftY
        val first = points.first()
        sb.append(fmt(first.x - ox)).append(' ').append(fmt(first.y - oy)).append(" m\n")
        if (points.size == 1) {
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

    private fun argbAlpha(argb: Int): Float = ((argb ushr 24) and 0xFF) / 255f
    private fun argbRed(argb: Int): Float = ((argb ushr 16) and 0xFF) / 255f
    private fun argbGreen(argb: Int): Float = ((argb ushr 8) and 0xFF) / 255f
    private fun argbBlue(argb: Int): Float = (argb and 0xFF) / 255f
    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)

    companion object {
        private const val ANNOTATION_NAME_PREFIX = "arcoviewer_"
        private const val MIN_POINT_DIST_PT = 0.6f
    }
}
