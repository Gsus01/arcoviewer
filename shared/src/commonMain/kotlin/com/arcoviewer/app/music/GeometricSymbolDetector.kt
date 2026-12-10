package com.arcoviewer.app.music

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Point2D(val x: Float, val y: Float)

data class FittedSlur(
    val startX: Float,
    val startY: Float,
    val controlX: Float,
    val controlY: Float,
    val endX: Float,
    val endY: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Pure-math geometric detectors for spatial-span musical markings (slurs/ties & hairpin disambiguation).
 */
object GeometricSymbolDetector {

    fun detectSlur(points: List<Point2D>): FittedSlur? {
        if (points.size < 8) return null

        val p0 = points.first()
        val pEnd = points.last()
        val dx = pEnd.x - p0.x
        val dy = pEnd.y - p0.y
        val chordLen = hypot(dx, dy)
        if (chordLen < 32f) return null

        if (abs(dy) > abs(dx) * 0.72f) return null

        val ux = dx / chordLen
        val uy = dy / chordLen
        val nx = -uy
        val ny = ux

        var pathLen = 0f
        var prevT = 0f
        var maxBacktrack = 0f
        var maxAbsPerp = 0f
        var signedMaxPerp = 0f
        var peakT = 0.5f
        var posCount = 0
        var negCount = 0

        for (i in points.indices) {
            val pt = points[i]
            if (i > 0) {
                pathLen += hypot(pt.x - points[i - 1].x, pt.y - points[i - 1].y)
            }
            val vx = pt.x - p0.x
            val vy = pt.y - p0.y
            val t = (vx * ux + vy * uy) / chordLen
            val perp = vx * nx + vy * ny

            if (i > 0 && t < prevT) {
                maxBacktrack = max(maxBacktrack, prevT - t)
            }
            prevT = max(prevT, t)

            if (t in 0.12f..0.88f) {
                if (perp > 0f) posCount++ else if (perp < 0f) negCount++
            }
            if (abs(perp) > maxAbsPerp) {
                maxAbsPerp = abs(perp)
                signedMaxPerp = perp
                peakT = t
            }
        }

        val lengthRatio = pathLen / chordLen
        if (lengthRatio < 1.012f || lengthRatio > 1.45f) return null
        if (maxBacktrack > 0.12f) return null

        val totalSide = posCount + negCount
        if (totalSide > 0) {
            val dominant = max(posCount, negCount).toFloat() / totalSide.toFloat()
            if (dominant < 0.85f) return null
        }

        val archRatio = maxAbsPerp / chordLen
        if (archRatio < 0.065f || archRatio > 0.38f) return null
        if (peakT !in 0.22f..0.78f) return null

        val midX = 0.5f * (p0.x + pEnd.x)
        val midY = 0.5f * (p0.y + pEnd.y)
        val ctrlX = midX + nx * (signedMaxPerp * 2.0f)
        val ctrlY = midY + ny * (signedMaxPerp * 2.0f)

        var sumSq = 0f
        for (pt in points) {
            val vx = pt.x - p0.x
            val vy = pt.y - p0.y
            val t = ((vx * ux + vy * uy) / chordLen).coerceIn(0f, 1f)
            val mt = 1f - t
            val bx = mt * mt * p0.x + 2f * mt * t * ctrlX + t * t * pEnd.x
            val by = mt * mt * p0.y + 2f * mt * t * ctrlY + t * t * pEnd.y
            val ex = pt.x - bx
            val ey = pt.y - by
            sumSq += ex * ex + ey * ey
        }
        val rms = sqrt(sumSq / points.size.toFloat())
        if (rms / chordLen > 0.052f) return null

        var quarterSum = 0f
        var quarterCount = 0
        for (pt in points) {
            val vx = pt.x - p0.x
            val vy = pt.y - p0.y
            val t = (vx * ux + vy * uy) / chordLen
            if (t in 0.18f..0.32f || t in 0.68f..0.82f) {
                quarterSum += abs(vx * nx + vy * ny)
                quarterCount++
            }
        }
        if (quarterCount > 0) {
            val avgQuarterRatio = (quarterSum / quarterCount) / maxAbsPerp
            if (avgQuarterRatio < 0.60f) return null
        }

        val (sx, sy, ex, ey) = if (p0.x <= pEnd.x) {
            Quad4(p0.x, p0.y, pEnd.x, pEnd.y)
        } else {
            Quad4(pEnd.x, pEnd.y, p0.x, p0.y)
        }

        val apexX = 0.25f * sx + 0.5f * ctrlX + 0.25f * ex
        val apexY = 0.25f * sy + 0.5f * ctrlY + 0.25f * ey
        val left = min(min(sx, ex), apexX)
        val right = max(max(sx, ex), apexX)
        val top = min(min(sy, ey), apexY)
        val bottom = max(max(sy, ey), apexY)

        return FittedSlur(
            startX = sx,
            startY = sy,
            controlX = ctrlX,
            controlY = ctrlY,
            endX = ex,
            endY = ey,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
        )
    }

    fun refineSymbolKind(
        predicted: MusicSymbolKind,
        boxWidth: Float,
        boxHeight: Float,
        enabledCategories: Set<SymbolCategory>,
    ): MusicSymbolKind? {
        val aspect = boxWidth / boxHeight.coerceAtLeast(1f)
        return when (predicted) {
            MusicSymbolKind.DIMINUENDO -> {
                when {
                    aspect >= 1.65f && SymbolCategory.DYNAMICS in enabledCategories -> MusicSymbolKind.DIMINUENDO
                    aspect < 1.65f && SymbolCategory.EXPRESSION in enabledCategories -> MusicSymbolKind.ACCENT
                    SymbolCategory.DYNAMICS in enabledCategories && aspect >= 1.25f -> MusicSymbolKind.DIMINUENDO
                    else -> null
                }
            }
            MusicSymbolKind.ACCENT -> {
                when {
                    aspect >= 1.75f && SymbolCategory.DYNAMICS in enabledCategories -> MusicSymbolKind.DIMINUENDO
                    SymbolCategory.EXPRESSION in enabledCategories -> MusicSymbolKind.ACCENT
                    else -> null
                }
            }
            MusicSymbolKind.CRESCENDO -> {
                if (aspect >= 1.2f && SymbolCategory.DYNAMICS in enabledCategories) MusicSymbolKind.CRESCENDO else null
            }
            else -> if (predicted.category in enabledCategories) predicted else null
        }
    }

    private data class Quad4(val a: Float, val b: Float, val c: Float, val d: Float)
}
