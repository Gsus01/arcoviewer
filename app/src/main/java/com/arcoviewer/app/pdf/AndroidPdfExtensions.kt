package com.arcoviewer.app.pdf

import android.graphics.Bitmap
import android.graphics.Matrix

fun PageTransform.toPageToViewMatrix(out: Matrix = Matrix()): Matrix {
    out.reset()
    out.setScale(scale, scale)
    out.postTranslate(offsetX, offsetY)
    return out
}

fun PageTransform.toViewToPageMatrix(out: Matrix = Matrix()): Matrix {
    val pageToView = toPageToViewMatrix()
    if (!pageToView.invert(out)) {
        out.reset()
    }
    return out
}

fun MarginCropper.computeCropRect(
    bitmap: Bitmap,
    paddingFraction: Float = 0.02f,
    sampleStep: Int = 4,
): CropRect {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0 || bitmap.isRecycled) return CropRect.FULL

    val step = sampleStep.coerceAtLeast(1)
    val row = IntArray(w)
    var cachedRowY = -1

    return computeCropRect(
        width = w,
        height = h,
        paddingFraction = paddingFraction,
        sampleStep = step,
    ) { x, y ->
        if (y != cachedRowY) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            cachedRowY = y
        }
        isDarkArgbPixel(row[x])
    }
}
