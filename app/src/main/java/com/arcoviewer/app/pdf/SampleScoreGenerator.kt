package com.arcoviewer.app.pdf

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream

/**
 * Generates a lightweight 3-page vector staff PDF with wide white margins so stylus latency,
 * page turns, and automatic margin cropping can be tested immediately on the tablet.
 */
object SampleScoreGenerator {
    private const val FILE_NAME = "arcoviewer_sample_score.pdf"

    fun ensureSampleScore(context: Context): File {
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists() && file.length() > 0L) return file

        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val marginLeft = 72f
        val marginRight = 72f
        val staffRight = pageWidth - marginRight

        val staffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            strokeWidth = 0.9f
        }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            strokeWidth = 1.4f
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 20f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = 11f
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            textAlign = Paint.Align.CENTER
        }
        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = 9f
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        val totalPages = 3
        var measureNumber = 1

        for (pageNum in 1..totalPages) {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            var y = 92f
            if (pageNum == 1) {
                canvas.drawText("Sinfonía de Prueba — Violín I", pageWidth / 2f, y, titlePaint)
                y += 18f
                canvas.drawText("Allegro con brio  (Prueba de lápiz, arcos y recorte)", pageWidth / 2f, y, subtitlePaint)
                y += 34f
            } else {
                canvas.drawText("Violín I — Página $pageNum", pageWidth / 2f, y - 16f, subtitlePaint)
                y += 12f
            }

            val staffSpacing = 7f
            val systemGap = 62f
            val systems = if (pageNum == 1) 7 else 8

            for (s in 0 until systems) {
                val staffTop = y
                val staffBottom = staffTop + staffSpacing * 4f
                canvas.drawText(measureNumber.toString(), marginLeft, staffTop - 6f, measurePaint)

                for (line in 0 until 5) {
                    val ly = staffTop + line * staffSpacing
                    canvas.drawLine(marginLeft, ly, staffRight, ly, staffPaint)
                }

                val measuresPerSystem = 4
                val measureWidth = (staffRight - marginLeft) / measuresPerSystem
                for (m in 0..measuresPerSystem) {
                    val bx = marginLeft + m * measureWidth
                    canvas.drawLine(bx, staffTop, bx, staffBottom, barPaint)

                    // Draw simple placeholder quarter notes so the user has targets to mark bowings over.
                    if (m < measuresPerSystem) {
                        for (beat in 0 until 4) {
                            val nx = bx + 20f + beat * (measureWidth - 28f) / 4f
                            val step = ((measureNumber + beat + s) % 5)
                            val ny = staffBottom - step * (staffSpacing * 0.75f)
                            canvas.drawOval(nx - 4.2f, ny - 3f, nx + 4.2f, ny + 3f, notePaint)
                            canvas.drawLine(nx + 3.8f, ny, nx + 3.8f, ny - 22f, barPaint)
                        }
                        measureNumber++
                    }
                }

                y = staffBottom + systemGap
            }

            doc.finishPage(page)
        }

        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        FileOutputStream(tmp).use { doc.writeTo(it) }
        doc.close()
        tmp.renameTo(file)
        return file
    }
}
