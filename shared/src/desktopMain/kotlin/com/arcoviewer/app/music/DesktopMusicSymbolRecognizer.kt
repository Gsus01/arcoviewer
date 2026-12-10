package com.arcoviewer.app.music

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

data class DesktopRecognitionOutcome(
    val symbol: MusicSymbolAnnotation,
    val confidence: Float,
)

/**
 * Desktop musical symbol recognizer using the exact same `music_symbols.tflite` model and
 * 64x64 stroke rasterization contract as Android's `MusicSymbolRecognizer`, executed via
 * pure-Kotlin [DesktopTfliteRunner] (native speed on Windows x64 and Windows ARM64, zero DLLs).
 */
class DesktopMusicSymbolRecognizer : AutoCloseable {

    private val inferenceDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ArcoDesktopML").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private var runner: DesktopTfliteRunner? = null
    private var initFailed = false
    private val closed = AtomicBoolean(false)

    private fun ensureLoaded(): DesktopTfliteRunner? {
        if (closed.get()) return null
        runner?.let { return it }
        if (initFailed) return null
        return try {
            val bytes = DesktopMusicSymbolRecognizer::class.java.classLoader
                ?.getResourceAsStream(MODEL_RESOURCE_PATH)
                ?.use { it.readBytes() }
                ?: error("Missing classpath resource $MODEL_RESOURCE_PATH")
            DesktopTfliteRunner.load(bytes).also {
                runner = it
                ArcoLog.d(TAG, "Desktop TFLite music symbol model loaded (${bytes.size} bytes).")
            }
        } catch (err: Throwable) {
            ArcoLog.e(TAG, "Failed loading $MODEL_RESOURCE_PATH", err)
            initFailed = true
            null
        }
    }

    suspend fun recognize(
        strokes: List<ArcoStroke>,
        enabledCategories: Set<SymbolCategory>,
        colorArgb: Int,
        strokeWidth: Float,
    ): DesktopRecognitionOutcome? {
        if (closed.get()) return null
        return try {
            withContext(inferenceDispatcher) {
                if (closed.get() || strokes.isEmpty() || strokes.size > MAX_GROUP_STROKES || enabledCategories.isEmpty()) {
                    return@withContext null
                }

                val polylines = strokes.map { it.toPolyline() }.filter { it.isNotEmpty() }
                if (polylines.isEmpty()) return@withContext null
                val bounds = StrokeGrouping.computeBounds(polylines) ?: return@withContext null
                if (bounds.width < 8f && bounds.height < 8f) return@withContext null

                // 1. Geometric slur detection (exact Bézier span preservation).
                if (polylines.size == 1 && SymbolCategory.SLURS in enabledCategories) {
                    val slur = GeometricSymbolDetector.detectSlur(polylines[0])
                    if (slur != null) {
                        val ann = MusicSymbolAnnotation(
                            id = UUID.randomUUID().toString(),
                            kind = MusicSymbolKind.SLUR,
                            centerX = 0.5f * (slur.left + slur.right),
                            centerY = 0.5f * (slur.top + slur.bottom),
                            width = (slur.right - slur.left).coerceAtLeast(1f),
                            height = (slur.bottom - slur.top).coerceAtLeast(1f),
                            colorArgb = colorArgb,
                            strokeWidth = strokeWidth,
                            startX = slur.startX,
                            startY = slur.startY,
                            controlX = slur.controlX,
                            controlY = slur.controlY,
                            endX = slur.endX,
                            endY = slur.endY,
                        )
                        return@withContext DesktopRecognitionOutcome(ann, confidence = 0.96f)
                    }
                }

                // 2. Pure-Kotlin CNN inference on `music_symbols.tflite`.
                val model = ensureLoaded() ?: return@withContext null
                val patch = rasterizeToFloatArray(polylines, bounds)
                val probs = model.run(patch)
                if (probs.size < MusicSymbolKind.MODEL_CLASS_ORDER.size) return@withContext null

                var bestIdx = 0
                var bestProb = probs[0]
                for (i in 1 until MusicSymbolKind.MODEL_CLASS_ORDER.size) {
                    if (probs[i] > bestProb) {
                        bestProb = probs[i]
                        bestIdx = i
                    }
                }

                val predictedKind = MusicSymbolKind.MODEL_CLASS_ORDER[bestIdx] ?: return@withContext null
                val otherProb = probs[OTHER_CLASS_INDEX]
                val minConf = minConfidenceFor(predictedKind)
                if (bestProb < minConf || otherProb > MAX_OTHER_PROB) return@withContext null

                val refined = GeometricSymbolDetector.refineSymbolKind(
                    predicted = predictedKind,
                    boxWidth = bounds.width,
                    boxHeight = bounds.height,
                    enabledCategories = enabledCategories,
                ) ?: return@withContext null

                val ann = MusicSymbolAnnotation(
                    id = UUID.randomUUID().toString(),
                    kind = refined,
                    centerX = bounds.centerX,
                    centerY = bounds.centerY,
                    width = bounds.width,
                    height = bounds.height,
                    colorArgb = colorArgb,
                    strokeWidth = strokeWidth,
                )
                DesktopRecognitionOutcome(ann, confidence = bestProb)
            }
        } catch (_: RejectedExecutionException) {
            null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runner = null
        inferenceDispatcher.close()
    }

    companion object {
        private const val TAG = "ArcoMusicMLDesktop"
        private const val MODEL_RESOURCE_PATH = "music_symbols.tflite"
        private const val INPUT_SIZE = 64
        private const val TARGET_SPAN = 46.0f
        private const val STROKE_WIDTH_PX = 2.7f
        private const val MAX_GROUP_STROKES = 5
        private const val OTHER_CLASS_INDEX = 23
        private const val MAX_OTHER_PROB = 0.22f

        /**
         * Rasterizes stroke polylines into the exact 64x64 grayscale float32 patch matching
         * `ml/train_music_symbols.py` and Android's `StrokeRasterizer.kt`.
         */
        fun rasterizeToFloatArray(
            strokePolylines: List<List<Point2D>>,
            bounds: StrokeGroupBounds,
        ): FloatArray {
            val scale = TARGET_SPAN / max(bounds.width, bounds.height).coerceAtLeast(1f)
            val cx = bounds.centerX
            val cy = bounds.centerY

            val img = BufferedImage(INPUT_SIZE, INPUT_SIZE, BufferedImage.TYPE_BYTE_GRAY)
            val g = img.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
                g.color = Color.BLACK
                g.fillRect(0, 0, INPUT_SIZE, INPUT_SIZE)

                g.color = Color.WHITE
                g.stroke = BasicStroke(STROKE_WIDTH_PX, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val dotRadius = STROKE_WIDTH_PX * 0.55f

                for (poly in strokePolylines) {
                    if (poly.isEmpty()) continue
                    if (poly.size == 1) {
                        val px = (poly[0].x - cx) * scale + 32f
                        val py = (poly[0].y - cy) * scale + 32f
                        g.fill(Ellipse2D.Float(px - dotRadius, py - dotRadius, dotRadius * 2f, dotRadius * 2f))
                        continue
                    }
                    val path = Path2D.Float()
                    path.moveTo((poly[0].x - cx) * scale + 32f, (poly[0].y - cy) * scale + 32f)
                    for (i in 1 until poly.size) {
                        path.lineTo((poly[i].x - cx) * scale + 32f, (poly[i].y - cy) * scale + 32f)
                    }
                    g.draw(path)
                }
            } finally {
                g.dispose()
            }

            val out = FloatArray(INPUT_SIZE * INPUT_SIZE)
            val raster = img.raster
            for (y in 0 until INPUT_SIZE) {
                val rowOff = y * INPUT_SIZE
                for (x in 0 until INPUT_SIZE) {
                    out[rowOff + x] = raster.getSample(x, y, 0) / 255.0f
                }
            }
            return out
        }

        private fun minConfidenceFor(kind: MusicSymbolKind): Float = when (kind) {
            MusicSymbolKind.FINGER_0,
            MusicSymbolKind.FINGER_1,
            MusicSymbolKind.FINGER_2,
            MusicSymbolKind.FINGER_3,
            MusicSymbolKind.FINGER_4,
            MusicSymbolKind.FINGER_5,
            -> 0.84f
            MusicSymbolKind.BREATH_MARK -> 0.86f
            else -> 0.78f
        }
    }
}
