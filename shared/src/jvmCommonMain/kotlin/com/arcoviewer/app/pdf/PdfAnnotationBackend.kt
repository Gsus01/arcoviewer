package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import java.io.File
import java.io.IOException

/** An ArcoViewer /Ink annotation found in a PDF; versions up to 0.5.2 wrote ink that way. */
data class EmbeddedInk(
    val pageIndex: Int,
    val stroke: ArcoStroke,
    /** False when written by an app version that did not embed the full state next to it. */
    val hasState: Boolean,
)

/** The same for a musical symbol, a /Stamp annotation; its bounds are in canonical page coordinates. */
data class EmbeddedStamp(
    val name: String,
    val pageIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val hasState: Boolean,
)

class EmbeddedAnnotations(
    /** Output of `ArcoStrokeStore.encodeBundle`: exact ink plus what was erased. */
    val state: ByteArray? = null,
    val inks: List<EmbeddedInk> = emptyList(),
    val stamps: List<EmbeddedStamp> = emptyList(),
    /** Password-protected against changes, so annotations cannot be written into it. */
    val isProtected: Boolean = false,
)

class ProtectedPdfException : IOException("Este PDF está protegido y no admite anotaciones.")

/**
 * Platform PDF annotation backend: reads, strips and embeds ArcoViewer ink, drawn into the pages ([PageInk]),
 * using `pdfbox-android` on Android and Apache PDFBox 3 on Desktop JVM.
 */
interface PdfAnnotationBackend {
    suspend fun readArcoAnnotations(pdf: File): EmbeddedAnnotations

    /** Writes [sourcePdf] to [destPdf] without ArcoViewer's ink, except the old stamps in [keepNames]. */
    suspend fun stripArcoViewerAnnotations(
        sourcePdf: File,
        destPdf: File,
        keepNames: Set<String> = emptySet(),
    )

    /**
     * [basePdf] must already be stripped. [state] travels inside the PDF so another device can merge exact ink.
     * Throws [ProtectedPdfException] if the PDF does not admit changes.
     */
    suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>> = emptyMap(),
        state: ByteArray? = null,
    )

    companion object {
        /** Names of the annotations written by versions up to 0.5.2; those of 0.5.2 came with the state. */
        const val NAME_PREFIX = "arcoviewer_"
        const val STATEFUL_NAME_PREFIX = "arcoviewer_v3_"
        const val STATE_KEY = "ArcoViewerState"

        /** Marks the streams that draw the ink of a page, so that they can be taken out again. */
        const val PAGE_INK_KEY = "ArcoViewerInk"
    }
}
