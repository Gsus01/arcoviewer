package com.arcoviewer.app.pdf

/**
 * Pure conversion from ArcoViewer's canonical page space (width = 1000, origin top-left, post-rotation)
 * into PDF user-space points (origin bottom-left of CropBox, pre-rotation).
 */
data class PdfPoint(val x: Float, val y: Float)

object PdfCoordinateConverter {

    fun visualWidth(boxWidth: Float, boxHeight: Float, rotationDegrees: Int): Float {
        val rot = normalizeRotation(rotationDegrees)
        return if (rot == 90 || rot == 270) boxHeight else boxWidth
    }

    fun visualHeight(boxWidth: Float, boxHeight: Float, rotationDegrees: Int): Float {
        val rot = normalizeRotation(rotationDegrees)
        return if (rot == 90 || rot == 270) boxWidth else boxHeight
    }

    fun canonicalToPdfPoint(
        canonicalX: Float,
        canonicalY: Float,
        boxLowerLeftX: Float,
        boxLowerLeftY: Float,
        boxWidth: Float,
        boxHeight: Float,
        rotationDegrees: Int,
    ): PdfPoint {
        val rot = normalizeRotation(rotationDegrees)
        val visW = visualWidth(boxWidth, boxHeight, rot).coerceAtLeast(1f)
        val visH = visualHeight(boxWidth, boxHeight, rot).coerceAtLeast(1f)
        val canonicalH = CoordinateMapper.CANONICAL_PAGE_WIDTH * (visH / visW)

        val u = canonicalX / CoordinateMapper.CANONICAL_PAGE_WIDTH
        val v = canonicalY / canonicalH

        return when (rot) {
            90 -> PdfPoint(
                x = boxLowerLeftX + v * boxWidth,
                y = boxLowerLeftY + u * boxHeight,
            )
            180 -> PdfPoint(
                x = boxLowerLeftX + (1f - u) * boxWidth,
                y = boxLowerLeftY + v * boxHeight,
            )
            270 -> PdfPoint(
                x = boxLowerLeftX + (1f - v) * boxWidth,
                y = boxLowerLeftY + (1f - u) * boxHeight,
            )
            else -> PdfPoint(
                x = boxLowerLeftX + u * boxWidth,
                y = boxLowerLeftY + (1f - v) * boxHeight,
            )
        }
    }

    /** Inverse of [canonicalToPdfPoint]. */
    fun pdfToCanonicalPoint(
        pdfX: Float,
        pdfY: Float,
        boxLowerLeftX: Float,
        boxLowerLeftY: Float,
        boxWidth: Float,
        boxHeight: Float,
        rotationDegrees: Int,
    ): PdfPoint {
        val rot = normalizeRotation(rotationDegrees)
        val visW = visualWidth(boxWidth, boxHeight, rot).coerceAtLeast(1f)
        val visH = visualHeight(boxWidth, boxHeight, rot).coerceAtLeast(1f)
        val fx = (pdfX - boxLowerLeftX) / boxWidth.coerceAtLeast(1f)
        val fy = (pdfY - boxLowerLeftY) / boxHeight.coerceAtLeast(1f)
        val (u, v) = when (rot) {
            90 -> fy to fx
            180 -> (1f - fx) to fy
            270 -> (1f - fy) to (1f - fx)
            else -> fx to (1f - fy)
        }
        return PdfPoint(
            x = u * CoordinateMapper.CANONICAL_PAGE_WIDTH,
            y = v * CoordinateMapper.CANONICAL_PAGE_WIDTH * (visH / visW),
        )
    }

    fun canonicalSizeToPdfPoints(
        canonicalSize: Float,
        boxWidth: Float,
        boxHeight: Float,
        rotationDegrees: Int,
    ): Float {
        val visW = visualWidth(boxWidth, boxHeight, rotationDegrees)
        return (canonicalSize * (visW / CoordinateMapper.CANONICAL_PAGE_WIDTH)).coerceAtLeast(0.5f)
    }

    private fun normalizeRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360
}
