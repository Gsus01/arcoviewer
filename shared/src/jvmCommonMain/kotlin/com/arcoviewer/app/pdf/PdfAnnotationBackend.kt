package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import java.io.File

/**
 * Platform PDF annotation backend: strips/embeds ArcoViewer /Ink + /AP vector annotations
 * using `pdfbox-android` on Android and Apache PDFBox 3 on Desktop JVM.
 */
interface PdfAnnotationBackend {
    suspend fun stripArcoViewerAnnotations(sourcePdf: File, destPdf: File): Boolean

    suspend fun exportWithStrokes(
        basePdf: File,
        destPdf: File,
        strokesByPage: Map<Int, List<ArcoStroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>> = emptyMap(),
    )
}
