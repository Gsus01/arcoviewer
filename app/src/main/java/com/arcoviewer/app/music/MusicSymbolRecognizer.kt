package com.arcoviewer.app.music

import android.content.Context
import android.util.Log
import androidx.ink.strokes.Stroke
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

data class RecognitionOutcome(
    val symbol: MusicSymbolAnnotation,
    val confidence: Float,
)

/**
 * On-device musical symbol recognizer powered by LiteRT 2.3.2 (`music_symbols.tflite`)
 * combined with geometric detectors for slurs and hairpin/accent disambiguation.
 * Runs confined to a single background thread for thread-safe CompiledModel buffer reuse.
 */
class MusicSymbolRecognizer(private val context: Context) : AutoCloseable {

    private val inferenceDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ArcoLiteRT").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private var model: CompiledModel? = null
    private var inputBuffers: List<TensorBuffer>? = null
    private var outputBuffers: List<TensorBuffer>? = null
    private var initFailed: Boolean = false
    private val closed = AtomicBoolean(false)

    private fun ensureLoaded(): Boolean {
        if (closed.get()) return false
        if (model != null) return true
        if (initFailed) return false
        return try {
            val loaded = CompiledModel.create(
                context.assets,
                MODEL_ASSET_PATH,
                CompiledModel.Options(Accelerator.CPU),
                null,
            )
            model = loaded
            inputBuffers = loaded.createInputBuffers()
            outputBuffers = loaded.createOutputBuffers()
            Log.d(TAG, "LiteRT music symbol model loaded successfully.")
            true
        } catch (err: Throwable) {
            Log.e(TAG, "Failed to load LiteRT model '$MODEL_ASSET_PATH'", err)
            initFailed = true
            false
        }
    }

    suspend fun recognize(
        strokes: List<Stroke>,
        enabledCategories: Set<SymbolCategory>,
        colorArgb: Int,
        strokeWidth: Float,
    ): RecognitionOutcome? {
        if (closed.get()) return null
        return try {
            withContext(inferenceDispatcher) {
                if (closed.get() || strokes.isEmpty() || strokes.size > MAX_GROUP_STROKES || enabledCategories.isEmpty()) {
                    return@withContext null
                }

        val polylines = strokes.map { StrokeRasterizer.extractPoints(it) }.filter { it.isNotEmpty() }
        if (polylines.isEmpty()) return@withContext null
        val bounds = StrokeRasterizer.computeBounds(polylines) ?: return@withContext null

        // Ignore tiny accidental stylus taps.
        if (bounds.width < 8f && bounds.height < 8f) return@withContext null

        // 1. Geometric slur detection (exact curve & span preservation).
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
                return@withContext RecognitionOutcome(ann, confidence = 0.96f)
            }
        }

        // 2. On-device LiteRT CNN classification.
        if (!ensureLoaded()) return@withContext null
        val compiled = model ?: return@withContext null
        val inBufs = inputBuffers ?: return@withContext null
        val outBufs = outputBuffers ?: return@withContext null

        val inputPatch = StrokeRasterizer.rasterizeToFloatArray(polylines, bounds)
        inBufs[0].writeFloat(inputPatch)
        compiled.run(inBufs, outBufs)
        val probs = outBufs[0].readFloat()
        if (probs.size < MusicSymbolKind.MODEL_CLASS_ORDER.size) return@withContext null

        var bestIdx = 0
        var bestProb = probs[0]
        for (i in 1 until MusicSymbolKind.MODEL_CLASS_ORDER.size) {
            if (probs[i] > bestProb) {
                bestProb = probs[i]
                bestIdx = i
            }
        }

        val rawKind = MusicSymbolKind.MODEL_CLASS_ORDER[bestIdx] ?: return@withContext null
        val rejectProb = probs[REJECT_CLASS_INDEX]
        val minConfidence = when (rawKind) {
            MusicSymbolKind.BREATH_MARK -> 0.88f
            MusicSymbolKind.FINGER_1 -> 0.85f
            else -> 0.78f
        }
        if (bestProb < minConfidence || rejectProb > 0.22f) {
            Log.d(TAG, "Rejected stroke group: top=${rawKind.modelLabel} (${"%.2f".format(bestProb)}), reject=${"%.2f".format(rejectProb)}")
            return@withContext null
        }

        val refinedKind = GeometricSymbolDetector.refineSymbolKind(
            predicted = rawKind,
            boxWidth = bounds.width,
            boxHeight = bounds.height,
            enabledCategories = enabledCategories,
        ) ?: return@withContext null

        Log.d(TAG, "Recognized ${refinedKind.modelLabel} (${"%.2f".format(bestProb)})")
        val ann = MusicSymbolAnnotation(
            id = UUID.randomUUID().toString(),
            kind = refinedKind,
            centerX = bounds.centerX,
            centerY = bounds.centerY,
            width = bounds.width,
            height = bounds.height,
            colorArgb = colorArgb,
            strokeWidth = strokeWidth,
        )
        RecognitionOutcome(ann, bestProb)
            }
        } catch (_: RejectedExecutionException) {
            null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            inferenceDispatcher.executor.execute {
                try {
                    model?.close()
                } catch (_: Throwable) {
                }
                model = null
                inputBuffers = null
                outputBuffers = null
            }
        } catch (_: RejectedExecutionException) {
        }
        inferenceDispatcher.close()
    }

    companion object {
        private const val TAG = "ArcoMusicML"
        private const val MODEL_ASSET_PATH = "music_symbols.tflite"
        private const val MAX_GROUP_STROKES = 5
        private const val REJECT_CLASS_INDEX = 23
    }
}
