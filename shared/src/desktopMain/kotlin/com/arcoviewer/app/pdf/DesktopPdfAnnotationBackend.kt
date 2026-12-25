package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.DesktopMusicSymbolRenderer
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.SymbolVectorGeometry
import com.arcoviewer.app.music.SymbolVectorProvider
import com.arcoviewer.app.storage.AtomicFileIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.graphics.blend.BlendMode
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Desktop [PdfAnnotationBackend] powered by Apache PDFBox 3.
 * Writes the same as Android's `PdfInkExporter`, while preserving annotations from other musicians.
 */
class DesktopPdfAnnotationBackend(
    private val symbolVectorProvider: SymbolVectorProvider = DesktopMusicSymbolRenderer(),
) : PdfAnnotationBackend {

    override suspend fun readArcoAnnotations(pdf: File): EmbeddedAnnotations = withContext(Dispatchers.IO) {
        loadPdf(pdf).use { doc ->
            val inks = mutableListOf<EmbeddedInk>()
            val stamps = mutableListOf<EmbeddedStamp>()
            doc.pages.forEachIndexed { pageIndex, page ->
                for (annot in page.annotations) {
                    val name = annot.annotationName.orEmpty()
                    if (!name.startsWith(PdfAnnotationBackend.NAME_PREFIX)) continue
                    val hasState = name.startsWith(PdfAnnotationBackend.STATEFUL_NAME_PREFIX)
                    if (annot.subtype == "Ink") {
                        readInk(page, annot)?.let { inks += EmbeddedInk(pageIndex, it, hasState) }
                    } else {
                        val rect = annot.rectangle ?: continue
                        val a = boxOf(page).toCanonical(rect.lowerLeftX, rect.lowerLeftY)
                        val b = boxOf(page).toCanonical(rect.upperRightX, rect.upperRightY)
                        stamps += EmbeddedStamp(
                            name = name,
                            pageIndex = pageIndex,
                            left = min(a.x, b.x),
                            top = min(a.y, b.y),
                            right = max(a.x, b.x),
                            bottom = max(a.y, b.y),
                            hasState = hasState,
                        )
                    }
                }
            }
            EmbeddedAnnotations(
                state = (doc.documentCatalog.cosObject.getDictionaryObject(STATE_KEY) as? COSStream)
                    ?.createInputStream()?.use { it.readBytes() },
                inks = inks,
                stamps = stamps,
                isProtected = doc.isEncrypted,
            )
        }
    }

    private fun boxOf(page: PDPage): PageBox =
        page.cropBox.let { PageBox(it.lowerLeftX, it.lowerLeftY, it.width, it.height, page.rotation) }

    /** Rebuilds a stroke from a plain /Ink annotation written by an older app version. */
    private fun readInk(page: PDPage, annot: PDAnnotation): ArcoStroke? {
        val path = (annot.cosObject.getDictionaryObject(INK_LIST) as? COSArray)?.getObject(0) as? COSArray ?: return null
        val coords = path.toFloatArray()
        val points = (0 until coords.size / 2).map { i ->
            val pt = boxOf(page).toCanonical(coords[i * 2], coords[i * 2 + 1])
            // Rounded so that every device rebuilds exactly the same stroke, hence the same id.
            ArcoStrokePoint(x = round(pt.x * 100f) / 100f, y = round(pt.y * 100f) / 100f)
        }
        if (points.isEmpty()) return null
        val markup = PDAnnotationMarkup(annot.cosObject)
        val rgb = annot.color?.components?.takeIf { it.size == 3 } ?: floatArrayOf(0f, 0f, 0f)
        fun channel(v: Float) = (v * 255f).roundToInt().coerceIn(0, 255)
        val lineWidth = markup.borderStyle?.width ?: 1f
        val alpha = markup.constantOpacity
        return ArcoStroke(
            familyCode = if (alpha <= HIGHLIGHTER_MAX_ALPHA) InkToolState.FAMILY_HIGHLIGHTER else InkToolState.FAMILY_PEN,
            colorArgb = (channel(alpha) shl 24) or (channel(rgb[0]) shl 16) or (channel(rgb[1]) shl 8) or channel(rgb[2]),
            size = round(lineWidth / boxOf(page).pointsPerUnit * 100f) / 100f,
            points = points,
        )
    }

    override suspend fun stripArcoViewerAnnotations(
        sourcePdf: File,
        destPdf: File,
        keepNames: Set<String>,
    ) = withContext(Dispatchers.IO) {
        val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
        try {
            var changed = false
            loadPdf(sourcePdf).use { doc ->
                val catalog = doc.documentCatalog.cosObject
                val hasState = catalog.containsKey(STATE_KEY)
                for (page in doc.pages) {
                    // Without the state nobody could redraw this ink, so what is on the page stays there.
                    if (hasState && erasePageInk(page)) changed = true
                    val existing = page.annotations
                    val kept = existing.filterNot {
                        val name = it.annotationName.orEmpty()
                        name.startsWith(PdfAnnotationBackend.NAME_PREFIX) && name !in keepNames
                    }
                    if (kept.size != existing.size) {
                        page.annotations = kept
                        changed = true
                    }
                }
                if (hasState) {
                    catalog.removeItem(STATE_KEY)
                    changed = true
                }
                if (changed) doc.save(tmp)
            }
            // Nothing of ours inside: keep the original bytes instead of a rewritten copy.
            if (!changed) sourcePdf.copyTo(tmp, overwrite = true)
            AtomicFileIO.replaceTarget(tmp, destPdf)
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
        state: ByteArray?,
    ) = withContext(Dispatchers.IO) {
        val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
        try {
            loadPdf(basePdf).use { doc ->
                if (doc.isEncrypted) throw ProtectedPdfException()
                doc.pages.forEachIndexed { pageIndex, page ->
                    val symbols = symbolsByPage[pageIndex].orEmpty().mapNotNull { symbol ->
                        symbolVectorProvider.buildVectorGeometry(symbol)?.let { symbol.colorArgb to it }
                    }
                    drawPageInk(doc, page, strokesByPage[pageIndex].orEmpty(), symbols)
                }
                writeState(doc, state)
                doc.save(tmp)
            }
            AtomicFileIO.replaceTarget(tmp, destPdf)
        } catch (t: Throwable) {
            if (tmp.exists()) tmp.delete()
            throw t
        }
    }

    private fun writeState(doc: PDDocument, state: ByteArray?) {
        if (state == null) return
        val stream = doc.document.createCOSStream()
        stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(state) }
        doc.documentCatalog.cosObject.setItem(STATE_KEY, stream)
    }

    // Loaded from memory so Windows never holds a read lock on a file that is about to be replaced.
    private fun loadPdf(file: File): PDDocument = Loader.loadPDF(RandomAccessReadBuffer(file.readBytes()))

    /** Adds the ink on top of the page as streams of our own, marked so that [erasePageInk] can take them out. */
    private fun drawPageInk(
        doc: PDDocument,
        page: PDPage,
        strokes: List<ArcoStroke>,
        symbols: List<Pair<Int, SymbolVectorGeometry>>,
    ) {
        val inkResources = PDResources()
        val stateNames = HashMap<Pair<Float, Boolean>, String>()
        val operators = PageInk.operators(boxOf(page), strokes, symbols) { alpha, multiply ->
            stateNames.getOrPut(alpha to multiply) {
                val state = PDExtendedGraphicsState().apply {
                    strokingAlphaConstant = alpha
                    nonStrokingAlphaConstant = alpha
                    if (multiply) blendMode = BlendMode.MULTIPLY
                }
                inkResources.add(state).name
            }
        }
        if (operators.isEmpty()) return

        fun ownStream(content: ByteArray): COSStream = doc.document.createCOSStream().apply {
            createOutputStream(COSName.FLATE_DECODE).use { it.write(content) }
            setBoolean(PAGE_INK, true)
        }
        val form = PDFormXObject(ownStream(operators)).apply {
            bBox = page.mediaBox
            resources = inkResources
        }

        // Pages often share or inherit these dictionaries, so only copies are touched.
        val pageDict = page.cosObject
        val resources = COSDictionary(page.resources?.cosObject ?: COSDictionary())
        resources.setItem(
            COSName.XOBJECT,
            COSDictionary(resources.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: COSDictionary()),
        )
        val formName = PDResources(resources).add(form).name
        pageDict.setItem(COSName.RESOURCES, resources)

        val contents = COSArray()
        contents.add(ownStream("q\n".toByteArray()))
        when (val original = pageDict.getDictionaryObject(COSName.CONTENTS)) {
            is COSArray -> contents.addAll(original)
            is COSStream -> contents.add(pageDict.getItem(COSName.CONTENTS))
        }
        contents.add(ownStream("\nQ\nq\n/$formName Do\nQ\n".toByteArray()))
        pageDict.setItem(COSName.CONTENTS, contents)
    }

    private fun erasePageInk(page: PDPage): Boolean {
        fun isOurs(item: Any?) = item is COSStream && item.getBoolean(PAGE_INK, false)
        var changed = false
        val contents = page.cosObject.getDictionaryObject(COSName.CONTENTS)
        if (contents is COSArray) {
            for (i in contents.size() - 1 downTo 0) {
                if (isOurs(contents.getObject(i))) {
                    contents.remove(i)
                    changed = true
                }
            }
        }
        val xObjects = page.resources?.cosObject?.getDictionaryObject(COSName.XOBJECT)
        if (xObjects is COSDictionary) {
            for (name in xObjects.keySet().filter { isOurs(xObjects.getDictionaryObject(it)) }) {
                xObjects.removeItem(name)
                changed = true
            }
        }
        return changed
    }

    companion object {
        private const val HIGHLIGHTER_MAX_ALPHA = 0.56f
        private val STATE_KEY = COSName.getPDFName(PdfAnnotationBackend.STATE_KEY)
        private val PAGE_INK = COSName.getPDFName(PdfAnnotationBackend.PAGE_INK_KEY)
        private val INK_LIST = COSName.getPDFName("InkList")
    }
}
