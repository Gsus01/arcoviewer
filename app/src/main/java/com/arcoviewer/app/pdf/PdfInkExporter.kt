package com.arcoviewer.app.pdf

import android.content.Context
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolRenderer
import com.arcoviewer.app.music.SymbolVectorGeometry
import com.arcoviewer.app.storage.AtomicFileIO
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Draws ArcoViewer ink into the pages of a PDF ([PageInk]) so that every reader shows it, the Google Drive app
 * included, and takes it out again. Annotations made by other musicians are preserved.
 */
object PdfInkExporter {
    private const val HIGHLIGHTER_MAX_ALPHA = 0.56f
    private const val MAX_PDF_HEAP_BYTES = 32L * 1024 * 1024
    private val STATE_KEY = COSName.getPDFName(PdfAnnotationBackend.STATE_KEY)
    private val PAGE_INK = COSName.getPDFName(PdfAnnotationBackend.PAGE_INK_KEY)
    private val INK_LIST = COSName.getPDFName("InkList")

    suspend fun readArcoAnnotations(pdf: File): EmbeddedAnnotations = withContext(Dispatchers.IO) {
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

    suspend fun stripArcoViewerAnnotations(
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

    /**
     * Produces [destPdf] from [basePdf] with all [strokesByPage] and [symbolsByPage] drawn on its pages.
     * Existing non-ArcoViewer annotations on [basePdf] are left untouched.
     */
    suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>> = emptyMap(),
        state: ByteArray? = null,
        symbolRenderer: MusicSymbolRenderer? = null,
    ) = withContext(Dispatchers.IO) {
        val tmp = AtomicFileIO.createSiblingTempFile(destPdf)
        try {
            loadPdf(basePdf).use { doc ->
                if (doc.isEncrypted) throw ProtectedPdfException()
                doc.pages.forEachIndexed { pageIndex, page ->
                    val symbols = symbolsByPage[pageIndex].orEmpty().mapNotNull { symbol ->
                        symbolRenderer?.let { symbol.colorArgb to it.extractGeometryForPdf(symbol) }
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

    // Large scans do not fit in a tablet's heap, so whatever exceeds the limit goes to a temp file.
    private fun loadPdf(file: File): PDDocument =
        PDDocument.load(file, MemoryUsageSetting.setupMixed(MAX_PDF_HEAP_BYTES))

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
}

class AndroidPdfAnnotationBackend(context: Context) : PdfAnnotationBackend {
    private val appContext = context.applicationContext
    private val symbolRenderer by lazy { MusicSymbolRenderer(appContext) }

    override suspend fun readArcoAnnotations(pdf: File): EmbeddedAnnotations = PdfInkExporter.readArcoAnnotations(pdf)

    override suspend fun stripArcoViewerAnnotations(sourcePdf: File, destPdf: File, keepNames: Set<String>) =
        PdfInkExporter.stripArcoViewerAnnotations(sourcePdf, destPdf, keepNames)

    override suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>>,
        state: ByteArray?,
    ) {
        PdfInkExporter.exportWithStrokes(
            basePdf = basePdf,
            destPdf = destPdf,
            strokesByPage = strokesByPage,
            symbolsByPage = symbolsByPage,
            state = state,
            symbolRenderer = if (symbolsByPage.isNotEmpty()) symbolRenderer else null,
        )
    }
}
