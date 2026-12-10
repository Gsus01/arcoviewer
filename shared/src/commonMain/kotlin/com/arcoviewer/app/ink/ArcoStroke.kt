package com.arcoviewer.app.ink

import com.arcoviewer.app.music.Point2D
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Platform-neutral stroke point in canonical page coordinates (page width = 1000f).
 */
data class ArcoStrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 0.5f,
    val elapsedTimeMillis: Long = 0L,
)

/**
 * Platform-neutral ink stroke shared across Android (bridged to Jetpack Ink) and Desktop (Skia Canvas).
 */
data class ArcoStroke(
    val familyCode: Int = InkToolState.FAMILY_PEN,
    val colorArgb: Int = InkToolState.COLOR_GRAPHITE,
    val size: Float = 4.0f,
    val epsilon: Float = InkToolState.BRUSH_EPSILON,
    val points: List<ArcoStrokePoint>,
) {
    val isHighlighter: Boolean get() = familyCode == InkToolState.FAMILY_HIGHLIGHTER

    fun toPolyline(): List<Point2D> = points.map { Point2D(it.x, it.y) }

    /**
     * Checks whether an eraser sweep segment from (x0, y0) to (x1, y1) intersects this stroke.
     */
    fun intersectsEraserSegment(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        eraserRadius: Float,
    ): Boolean {
        if (points.isEmpty()) return false
        val threshold = eraserRadius + size * 0.5f
        val thresholdSq = threshold * threshold

        val minSegX = min(x0, x1) - threshold
        val maxSegX = max(x0, x1) + threshold
        val minSegY = min(y0, y1) - threshold
        val maxSegY = max(y0, y1) + threshold

        if (points.size == 1) {
            val pt = points[0]
            return pointToSegmentDistSq(pt.x, pt.y, x0, y0, x1, y1) <= thresholdSq
        }

        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            if (max(a.x, b.x) < minSegX || min(a.x, b.x) > maxSegX) continue
            if (max(a.y, b.y) < minSegY || min(a.y, b.y) > maxSegY) continue
            if (segmentToSegmentDistSq(a.x, a.y, b.x, b.y, x0, y0, x1, y1) <= thresholdSq) {
                return true
            }
        }
        return false
    }

    companion object {
        fun simplifyPoints(points: List<ArcoStrokePoint>, minDist: Float = 0.5f): List<ArcoStrokePoint> {
            if (points.size <= 2) return points
            val out = ArrayList<ArcoStrokePoint>(points.size)
            out.add(points.first())
            var last = points.first()
            for (i in 1 until points.size - 1) {
                val p = points[i]
                if (hypot(p.x - last.x, p.y - last.y) >= minDist) {
                    out.add(p)
                    last = p
                }
            }
            out.add(points.last())
            return out
        }

        private fun pointToSegmentDistSq(
            px: Float,
            py: Float,
            ax: Float,
            ay: Float,
            bx: Float,
            by: Float,
        ): Float {
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            if (lenSq <= 1e-6f) {
                val ex = px - ax
                val ey = py - ay
                return ex * ex + ey * ey
            }
            val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
            val cx = ax + t * dx
            val cy = ay + t * dy
            val ex = px - cx
            val ey = py - cy
            return ex * ex + ey * ey
        }

        private fun segmentsCross(
            ax: Float,
            ay: Float,
            bx: Float,
            by: Float,
            cx: Float,
            cy: Float,
            dx: Float,
            dy: Float,
        ): Boolean {
            fun orient(p1x: Float, p1y: Float, p2x: Float, p2y: Float, p3x: Float, p3y: Float): Float =
                (p2x - p1x) * (p3y - p1y) - (p2y - p1y) * (p3x - p1x)

            val d1 = orient(ax, ay, bx, by, cx, cy)
            val d2 = orient(ax, ay, bx, by, dx, dy)
            val d3 = orient(cx, cy, dx, dy, ax, ay)
            val d4 = orient(cx, cy, dx, dy, bx, by)
            return ((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
                ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))
        }

        private fun segmentToSegmentDistSq(
            ax: Float,
            ay: Float,
            bx: Float,
            by: Float,
            cx: Float,
            cy: Float,
            dx: Float,
            dy: Float,
        ): Float {
            if (segmentsCross(ax, ay, bx, by, cx, cy, dx, dy)) return 0f
            val d1 = pointToSegmentDistSq(ax, ay, cx, cy, dx, dy)
            val d2 = pointToSegmentDistSq(bx, by, cx, cy, dx, dy)
            val d3 = pointToSegmentDistSq(cx, cy, ax, ay, bx, by)
            val d4 = pointToSegmentDistSq(dx, dy, ax, ay, bx, by)
            return min(min(d1, d2), min(d3, d4))
        }
    }
}
