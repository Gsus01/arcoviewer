package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.color.PDColor
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import java.io.ByteArrayOutputStream

/** Adds annotations to the first page the way versions up to 0.5.2 did; those with [state] used the v3 prefix. */
fun withLegacyAnnotations(
    pdf: ByteArray,
    strokes: List<ArcoStroke>,
    symbols: List<MusicSymbolAnnotation> = emptyList(),
    state: ByteArray? = null,
): ByteArray = Loader.loadPDF(pdf).use { doc ->
    val page = doc.getPage(0)
    val box = page.cropBox.let { PageBox(it.lowerLeftX, it.lowerLeftY, it.width, it.height, page.rotation) }
    val prefix = if (state == null) PdfAnnotationBackend.NAME_PREFIX else PdfAnnotationBackend.STATEFUL_NAME_PREFIX
    fun annotation(type: String, name: String) =
        PDAnnotationMarkup(COSDictionary().apply { setName(COSName.SUBTYPE, type) }).apply { annotationName = prefix + name }

    val inks = strokes.mapIndexed { i, stroke ->
        annotation("Ink", "p0_s$i").apply {
            val path = stroke.points.map { box.toPdf(it.x, it.y) }.flatMap { listOf(it.x, it.y) }.toFloatArray()
            cosObject.setItem(COSName.getPDFName("InkList"), COSArray().apply { add(COSArray().apply { setFloatArray(path) }) })
            rectangle = PDRectangle(0f, 0f, 10f, 10f)
            val rgb = floatArrayOf(16f, 8f, 0f).map { ((stroke.colorArgb shr it.toInt()) and 0xFF) / 255f }.toFloatArray()
            color = PDColor(rgb, PDDeviceRGB.INSTANCE)
            constantOpacity = if (stroke.isHighlighter) 0.4f else 1f
            borderStyle = PDBorderStyleDictionary().apply { width = box.toPdfSize(stroke.size) }
        }
    }
    val stamps = symbols.mapIndexed { i, symbol ->
        annotation("Stamp", "sym_p0_s$i").apply {
            val corner = box.toPdf(symbol.centerX - symbol.width / 2, symbol.centerY + symbol.height / 2)
            rectangle = PDRectangle(corner.x, corner.y, box.toPdfSize(symbol.width), box.toPdfSize(symbol.height))
        }
    }
    page.annotations = page.annotations + inks + stamps
    if (state != null) {
        val stream = doc.document.createCOSStream()
        stream.createOutputStream().use { it.write(state) }
        doc.documentCatalog.cosObject.setItem(COSName.getPDFName(PdfAnnotationBackend.STATE_KEY), stream)
    }
    ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
}
