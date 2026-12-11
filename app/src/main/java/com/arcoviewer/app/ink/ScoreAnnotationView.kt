package com.arcoviewer.app.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.MutableParallelogram
import androidx.ink.geometry.MutableSegment
import androidx.ink.geometry.MutableVec
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolRenderer
import com.arcoviewer.app.pdf.ContinuousPageSlot
import com.arcoviewer.app.pdf.CoordinateMapper
import com.arcoviewer.app.pdf.CropRect
import com.arcoviewer.app.pdf.PageDimensions
import com.arcoviewer.app.pdf.PageTransform
import com.arcoviewer.app.pdf.PagesPerView
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.RenderedPage
import com.arcoviewer.app.pdf.SpreadNavigation
import com.arcoviewer.app.pdf.VisibleSpreadPage
import com.arcoviewer.app.pdf.toPageToViewMatrix
import com.arcoviewer.app.pdf.toViewToPageMatrix
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Combined sheet-music PDF renderer + low-latency Jetpack Ink surface supporting both
 * SINGLE_PAGE and CONTINUOUS (Drive-style) reading modes with free zoom & drag.
 */
@SuppressLint("ViewConstructor")
class ScoreAnnotationView(context: Context) : FrameLayout(context) {

    var onAnnotationsCommitted: ((pageIndex: Int, strokes: List<Stroke>, symbols: List<MusicSymbolAnnotation>, newlyAddedStrokes: List<Stroke>) -> Unit)? = null
    var onPreviousPage: (() -> Unit)? = null
    var onNextPage: (() -> Unit)? = null
    var onVisiblePageChanged: ((Int) -> Unit)? = null
    var onAutoColumnsChanged: ((Int) -> Unit)? = null
    var onRequestPage: ((Int) -> Unit)? = null
    var onToggleToolbar: (() -> Unit)? = null
    var onManualViewportAdjusted: (() -> Unit)? = null

    private var readingMode: ReadingMode = ReadingMode.CONTINUOUS
    private var pagesPerViewMode: PagesPerView = PagesPerView.AUTO
    private var pagesPerView: Int = 1
    private var halfTurnStep: Int = 0
    private var documentKey: String = ""
    private var pageDimensions: List<PageDimensions> = emptyList()
    private var continuousSlots: List<ContinuousPageSlot> = emptyList()
    private var renderedPages: Map<Int, RenderedPage> = emptyMap()
    private var strokesByPage: Map<Int, List<Stroke>> = emptyMap()
    private var symbolsByPage: Map<Int, List<MusicSymbolAnnotation>> = emptyMap()
    private var currentSinglePageIndex: Int = 0

    // Base crop rect currently applied to layout math; preserved when user pans/zooms manually
    // so unchecking the "Recorte" button never causes the page to jump.
    private var layoutUsesCrop: Boolean = false
    private var latchedContinuousCrop: CropRect? = null
    private var cropAxisLocked: Boolean = false
    private var toolState: InkToolState = InkToolState()

    private var zoomScale: Float = 1f
    private var panX: Float = 0f
    private var panY: Float = 0f
    private var docScrollY: Float = 0f
    private var lastReportedVisiblePage: Int = -1

    private val scroller = OverScroller(context)
    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val symbolRenderer = MusicSymbolRenderer(context)
    private val inProgressStrokesView = InProgressStrokesView(context)
    private val predictor = MotionEventPredictor.newInstance(inProgressStrokesView)

    private var activeStrokePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeStrokeId: InProgressStrokeId? = null
    private var activeStrokePageIndex: Int = 0
    private var activeStrokeDocumentKey: String = ""

    private var isErasing: Boolean = false
    private var lastErasePageIndex: Int = -1
    private var lastErasePageX: Float = 0f
    private var lastErasePageY: Float = 0f
    private val dirtyErasedPages = mutableSetOf<Int>()
    private var eraserCursorViewX: Float = -1f
    private var eraserCursorViewY: Float = -1f

    private var isScaling: Boolean = false
    private var prevFocusX: Float = 0f
    private var prevFocusY: Float = 0f
    private var fingerDragActive: Boolean = false
    private var dragMovedEnough: Boolean = false
    private var lastFingerX: Float = 0f
    private var lastFingerY: Float = 0f
    private var dragStartX: Float = 0f
    private var dragStartY: Float = 0f

    private val scratchMatrix = Matrix()
    private val backgroundColorInt = Color.parseColor("#141416")
    private val pagePlaceholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCEF4444")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val halfTurnDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DDF59E0B")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * context.resources.displayMetrics.density
    }

    private val dryLayerView = object : View(context) {
        override fun computeScroll() {
            if (readingMode == ReadingMode.CONTINUOUS && scroller.computeScrollOffset()) {
                docScrollY = scroller.currY.toFloat().coerceIn(minContinuousScroll(), maxContinuousScroll())
                updateReportedVisiblePage()
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(backgroundColorInt)
            if (pageDimensions.isEmpty() || width <= 0 || height <= 0) return

            if (readingMode == ReadingMode.SINGLE_PAGE) {
                val safeSingleIdx = currentSinglePageIndex.coerceIn(0, pageDimensions.lastIndex)
                if (pagesPerView == 1 && halfTurnStep > 0 && safeSingleIdx + 1 < pageDimensions.size) {
                    val splitY = height * 0.5f
                    val nextPageIdx = safeSingleIdx + 1

                    // Top half shows upcoming page; bottom half keeps current page readable.
                    canvas.save()
                    canvas.clipRect(0f, 0f, width.toFloat(), splitY)
                    drawPage(canvas, nextPageIdx, computeSinglePageTransform(nextPageIdx))
                    canvas.restore()

                    canvas.save()
                    canvas.clipRect(0f, splitY, width.toFloat(), height.toFloat())
                    drawPage(canvas, safeSingleIdx, computeSinglePageTransform(safeSingleIdx))
                    canvas.restore()

                    canvas.drawLine(0f, splitY, width.toFloat(), splitY, halfTurnDividerPaint)
                } else {
                    for ((visiblePage, tf) in computeVisibleSpreadTransforms()) {
                        drawPage(canvas, visiblePage.pageIndex, tf)
                        if (visiblePage.isPreTurned) {
                            val topY = tf.pageToViewY(tf.visibleTopCanonical) + halfTurnDividerPaint.strokeWidth * 0.5f
                            canvas.drawLine(
                                tf.pageToViewX(tf.visibleLeftCanonical),
                                topY,
                                tf.pageToViewX(tf.visibleRightCanonical),
                                topY,
                                halfTurnDividerPaint,
                            )
                        }
                    }
                }
            } else {
                drawVisibleContinuousPages(canvas)
            }

            if (isErasing && eraserCursorViewX >= 0f && eraserCursorViewY >= 0f) {
                val scale = currentReferenceScale()
                canvas.drawCircle(eraserCursorViewX, eraserCursorViewY, ERASER_RADIUS_PAGE * scale, eraserCursorPaint)
            }
        }
    }

    private fun drawVisibleContinuousPages(canvas: Canvas) {
        var centerPage = -1
        var bestCenterDist = Float.MAX_VALUE
        val viewCenterY = height * 0.5f
        var firstVisibleIdx = Int.MAX_VALUE
        var lastVisibleIdx = -1

        for (slot in continuousSlots) {
            val transform = computeContinuousTransform(slot)
            val topView = transform.pageToViewY(0f)
            val bottomView = transform.pageToViewY(slot.canonicalHeight)
            if (bottomView < 0f || topView > height.toFloat()) continue

            if (slot.pageIndex < firstVisibleIdx) firstVisibleIdx = slot.pageIndex
            if (slot.pageIndex > lastVisibleIdx) lastVisibleIdx = slot.pageIndex
            drawPage(canvas, slot.pageIndex, transform)

            val pageCenterY = (topView + bottomView) * 0.5f
            val dist = abs(pageCenterY - viewCenterY)
            if (dist < bestCenterDist) {
                bestCenterDist = dist
                centerPage = slot.pageIndex
            }
        }

        // Pre-request only 1 row above & 1 row below visible rows so min-zoom never thrashes the bitmap cache.
        if (lastVisibleIdx >= 0 && continuousSlots.isNotEmpty()) {
            val cols = continuousSlots.first().columns.coerceAtLeast(1)
            val startReq = (firstVisibleIdx - cols).coerceAtLeast(0)
            val endReq = (lastVisibleIdx + cols).coerceAtMost(continuousSlots.lastIndex)
            for (idx in startReq..endReq) {
                if (renderedPages[idx] == null) {
                    onRequestPage?.invoke(idx)
                }
            }
        }

        if (centerPage >= 0 && centerPage != lastReportedVisiblePage) {
            lastReportedVisiblePage = centerPage
            onVisiblePageChanged?.invoke(centerPage)
        }
    }

    private fun drawPage(canvas: Canvas, pageIndex: Int, transform: PageTransform) {
        val clipped = transform.hasCustomVisibleClip
        if (clipped) {
            canvas.save()
            canvas.clipRect(
                transform.pageToViewX(transform.visibleLeftCanonical),
                transform.pageToViewY(transform.visibleTopCanonical),
                transform.pageToViewX(transform.visibleRightCanonical),
                transform.pageToViewY(transform.visibleBottomCanonical),
            )
        }
        val destRect = RectF(
            transform.pageToViewX(0f),
            transform.pageToViewY(0f),
            transform.pageToViewX(transform.pageWidthCanonical),
            transform.pageToViewY(transform.pageHeightCanonical),
        )
        canvas.drawRect(destRect, pagePlaceholderPaint)

        val rendered = renderedPages[pageIndex]
        if (rendered != null && !rendered.bitmap.isRecycled) {
            canvas.drawBitmap(rendered.bitmap, null, destRect, bitmapPaint)
        } else {
            onRequestPage?.invoke(pageIndex)
        }

        val strokes = strokesByPage[pageIndex].orEmpty()
        val symbols = symbolsByPage[pageIndex].orEmpty()
        if (strokes.isNotEmpty() || symbols.isNotEmpty()) {
            transform.toPageToViewMatrix(scratchMatrix)
            canvas.save()
            canvas.concat(scratchMatrix)
            for (stroke in strokes) {
                strokeRenderer.draw(canvas, stroke, scratchMatrix)
            }
            for (symbol in symbols) {
                symbolRenderer.draw(canvas, symbol)
            }
            canvas.restore()
        }
        if (clipped) {
            canvas.restore()
        }
    }

    private val finishedListener = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            if (strokes.isEmpty()) return
            try {
                inProgressStrokesView.removeFinishedStrokes(strokes.keys)
            } catch (_: RuntimeException) {
            }
            val targetPage = activeStrokePageIndex
            if (activeStrokeDocumentKey != documentKey || targetPage !in pageDimensions.indices) return
            val added = strokes.values.toList()
            val existing = strokesByPage[targetPage].orEmpty()
            val updated = existing + added
            strokesByPage = strokesByPage + (targetPage to updated)
            dryLayerView.invalidate()
            onAnnotationsCommitted?.invoke(targetPage, updated, symbolsByPage[targetPage].orEmpty(), added)
        }
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                // In "Ajustar" mode, zoom is locked so accidental pinches never disturb the fitted view.
                if (cropAxisLocked) return false
                scroller.forceFinished(true)
                isScaling = true
                prevFocusX = detector.focusX
                prevFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (cropAxisLocked) return false
                val oldZoom = zoomScale
                val newZoom = (zoomScale * detector.scaleFactor).coerceIn(
                    CoordinateMapper.MIN_ZOOM,
                    CoordinateMapper.MAX_ZOOM,
                )
                val focusDx = detector.focusX - prevFocusX
                val focusDy = detector.focusY - prevFocusY
                prevFocusX = detector.focusX
                prevFocusY = detector.focusY

                val ratio = if (oldZoom > 0f) newZoom / oldZoom else 1f
                // Keep the content under the two-finger midpoint anchored while zooming and panning simultaneously.
                panX = (panX - (detector.focusX - width * 0.5f)) * ratio + (detector.focusX - width * 0.5f) + focusDx
                if (readingMode == ReadingMode.SINGLE_PAGE) {
                    panY = (panY - (detector.focusY - height * 0.5f)) * ratio + (detector.focusY - height * 0.5f) + focusDy
                    zoomScale = newZoom
                } else {
                    val anchor = findContinuousAnchor(detector.focusX, detector.focusY)
                    val oldCols = continuousSlots.firstOrNull()?.columns ?: pagesPerView
                    zoomScale = newZoom
                    if (isAutoContinuousLayout()) {
                        val newCols = computeAutoContinuousCols(newZoom)
                        if (newCols != oldCols) {
                            pagesPerView = newCols
                            continuousSlots = CoordinateMapper.buildContinuousLayout(pageDimensions, columns = newCols)
                            panX = 0f
                            onAutoColumnsChanged?.invoke(newCols)
                        }
                    }
                    val targetSlot = continuousSlots.getOrNull(anchor.first)
                    if (targetSlot != null) {
                        val unshifted = CoordinateMapper.computeContinuousPageTransform(
                            slot = targetSlot,
                            viewWidth = width.toFloat(),
                            cropRect = continuousCropRect(),
                            zoomScale = newZoom,
                            panX = panX,
                            scrollY = 0f,
                            explicitScale = explicitContinuousScale(newZoom),
                        )
                        val newScroll = unshifted.pageToViewY(anchor.second) - detector.focusY - focusDy
                        docScrollY = newScroll.coerceIn(minContinuousScroll(), maxContinuousScroll())
                    } else {
                        val docFocusY = docScrollY + detector.focusY
                        val newScroll = docFocusY * ratio - detector.focusY - focusDy
                        docScrollY = newScroll.coerceIn(minContinuousScroll(), maxContinuousScroll())
                    }
                    updateReportedVisiblePage()
                }
                onManualViewportAdjusted?.invoke()
                dryLayerView.invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (width <= 0) return false
                if (readingMode == ReadingMode.CONTINUOUS) {
                    // In continuous mode, a tap anywhere only toggles the UI.
                    onToggleToolbar?.invoke()
                    return true
                }
                val fraction = e.x / width.toFloat()
                when {
                    fraction < 0.25f -> onPreviousPage?.invoke()
                    fraction > 0.75f -> onNextPage?.invoke()
                    else -> onToggleToolbar?.invoke()
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (readingMode == ReadingMode.CONTINUOUS) {
                    scroller.fling(
                        0,
                        docScrollY.roundToInt(),
                        0,
                        (-velocityY).roundToInt(),
                        0,
                        0,
                        minContinuousScroll().roundToInt(),
                        maxContinuousScroll().roundToInt(),
                    )
                    dryLayerView.postInvalidateOnAnimation()
                    return true
                }
                if (zoomScale <= 1.05f && abs(panX) < 30f) {
                    val dx = e2.x - (e1?.x ?: e2.x)
                    val dy = e2.y - (e1?.y ?: e2.y)
                    if (abs(dx) > abs(dy) * 1.4f && abs(dx) > 90f && abs(velocityX) > 450f) {
                        if (dx < 0) onNextPage?.invoke() else onPreviousPage?.invoke()
                        return true
                    }
                }
                return false
            }
        },
    )

    init {
        setBackgroundColor(backgroundColorInt)
        scaleDetector.isQuickScaleEnabled = false
        scaleDetector.isStylusScaleEnabled = false
        addView(dryLayerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inProgressStrokesView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inProgressStrokesView.addFinishedStrokesListener(finishedListener)
        inProgressStrokesView.eagerInit()
    }

    fun updateState(
        documentKey: String,
        readingMode: ReadingMode,
        pagesPerViewMode: PagesPerView,
        pagesPerView: Int,
        halfTurnStep: Int,
        pageDimensions: List<PageDimensions>,
        singlePageIndex: Int,
        renderedPages: Map<Int, RenderedPage>,
        strokesByPage: Map<Int, List<Stroke>>,
        symbolsByPage: Map<Int, List<MusicSymbolAnnotation>>,
        toolState: InkToolState,
        cropAxisLocked: Boolean,
    ) {
        val safeCols = pagesPerView.coerceAtLeast(1)
        val docChanged = this.documentKey != documentKey
        val modeChanged = this.readingMode != readingMode
        val pvModeChanged = this.pagesPerViewMode != pagesPerViewMode
        val autoCont = readingMode == ReadingMode.CONTINUOUS && pagesPerViewMode == PagesPerView.AUTO
        val columnsChanged = !autoCont && this.pagesPerView != safeCols
        val effectiveStep = if (readingMode == ReadingMode.SINGLE_PAGE) halfTurnStep.coerceAtLeast(0) else 0
        val halfTurnChanged = this.halfTurnStep != effectiveStep
        val singlePageChanged = readingMode == ReadingMode.SINGLE_PAGE && this.currentSinglePageIndex != singlePageIndex

        this.toolState = toolState
        this.renderedPages = renderedPages
        // Do not overwrite in-progress eraser edits if Compose recomposes mid-gesture (e.g. Drive sync status).
        if (!isErasing) {
            this.strokesByPage = strokesByPage
            this.symbolsByPage = symbolsByPage
        }
        this.cropAxisLocked = cropAxisLocked
        this.halfTurnStep = effectiveStep
        this.pagesPerViewMode = pagesPerViewMode

        if (docChanged || this.pageDimensions != pageDimensions) {
            cancelActiveInk()
            scroller.forceFinished(true)
            this.documentKey = documentKey
            this.pageDimensions = pageDimensions
            this.readingMode = readingMode
            this.latchedContinuousCrop = null
            this.zoomScale = 1f
            this.panX = 0f
            this.panY = 0f
            this.docScrollY = 0f
            this.lastReportedVisiblePage = -1
            this.currentSinglePageIndex = singlePageIndex
            val initCols = if (autoCont && width > 0 && height > 0) computeAutoContinuousCols(1f) else safeCols
            this.pagesPerView = initCols
            this.continuousSlots = CoordinateMapper.buildContinuousLayout(pageDimensions, columns = initCols)
            if (autoCont && width > 0 && height > 0) {
                onAutoColumnsChanged?.invoke(initCols)
            }
        } else if (pvModeChanged || columnsChanged) {
            cancelActiveInk()
            scroller.forceFinished(true)
            val anchorPage = if (this.readingMode == ReadingMode.CONTINUOUS) {
                lastReportedVisiblePage.coerceIn(0, (pageDimensions.size - 1).coerceAtLeast(0))
            } else {
                singlePageIndex.coerceIn(0, (pageDimensions.size - 1).coerceAtLeast(0))
            }
            this.readingMode = readingMode
            this.zoomScale = 1f
            this.panX = 0f
            this.panY = 0f
            val nextCols = if (autoCont && width > 0 && height > 0) computeAutoContinuousCols(1f) else safeCols
            this.pagesPerView = nextCols
            this.continuousSlots = CoordinateMapper.buildContinuousLayout(pageDimensions, columns = nextCols)
            if (autoCont && width > 0 && height > 0) {
                onAutoColumnsChanged?.invoke(nextCols)
            }
            if (readingMode == ReadingMode.CONTINUOUS) {
                scrollToPage(anchorPage)
            }
        }

        if (modeChanged) {
            cancelActiveInk()
            scroller.forceFinished(true)
            val targetPage = if (readingMode == ReadingMode.CONTINUOUS) {
                this.currentSinglePageIndex
            } else {
                lastReportedVisiblePage.coerceIn(0, (pageDimensions.size - 1).coerceAtLeast(0))
            }
            this.readingMode = readingMode
            this.currentSinglePageIndex = singlePageIndex
            this.zoomScale = 1f
            this.panX = 0f
            this.panY = 0f
            val nextCols = if (autoCont && width > 0 && height > 0) computeAutoContinuousCols(1f) else safeCols
            this.pagesPerView = nextCols
            this.continuousSlots = CoordinateMapper.buildContinuousLayout(pageDimensions, columns = nextCols)
            if (autoCont && width > 0 && height > 0) {
                onAutoColumnsChanged?.invoke(nextCols)
            }
            if (readingMode == ReadingMode.CONTINUOUS) {
                scrollToPage(targetPage)
            }
        } else if (singlePageChanged || halfTurnChanged) {
            cancelActiveInk()
            this.currentSinglePageIndex = singlePageIndex
            if (singlePageChanged) {
                this.zoomScale = 1f
                this.panX = 0f
                this.panY = 0f
            }
        }

        dryLayerView.invalidate()
    }

    /**
     * Explicitly applies or resets automatic margin crop fit (triggered by the user tapping "Recorte").
     */
    fun applyCropFit(useCrop: Boolean) {
        scroller.forceFinished(true)
        val anchor = if (readingMode == ReadingMode.CONTINUOUS && width > 0 && height > 0) {
            findContinuousAnchor(width * 0.5f, height * 0.5f)
        } else {
            null
        }
        layoutUsesCrop = useCrop
        latchedContinuousCrop = if (useCrop) {
            renderedPages[lastReportedVisiblePage]?.cropRect
                ?: renderedPages[0]?.cropRect
                ?: renderedPages.values.firstOrNull()?.cropRect
        } else {
            null
        }
        zoomScale = 1f
        panX = 0f
        if (readingMode == ReadingMode.SINGLE_PAGE) {
            panY = 0f
        } else {
            if (isAutoContinuousLayout()) {
                val newCols = computeAutoContinuousCols(1f)
                if (newCols != pagesPerView || continuousSlots.firstOrNull()?.columns != newCols) {
                    pagesPerView = newCols
                    continuousSlots = CoordinateMapper.buildContinuousLayout(pageDimensions, columns = newCols)
                    onAutoColumnsChanged?.invoke(newCols)
                }
            }
            val targetSlot = anchor?.let { continuousSlots.getOrNull(it.first) }
            if (anchor != null && targetSlot != null && width > 0 && height > 0) {
                val unshifted = CoordinateMapper.computeContinuousPageTransform(
                    slot = targetSlot,
                    viewWidth = width.toFloat(),
                    cropRect = continuousCropRect(),
                    zoomScale = 1f,
                    panX = 0f,
                    scrollY = 0f,
                    explicitScale = explicitContinuousScale(1f),
                )
                docScrollY = (unshifted.pageToViewY(anchor.second) - height * 0.5f)
                    .coerceIn(minContinuousScroll(), maxContinuousScroll())
            } else {
                docScrollY = docScrollY.coerceIn(minContinuousScroll(), maxContinuousScroll())
            }
            updateReportedVisiblePage()
        }
        dryLayerView.invalidate()
    }

    fun scrollContinuousByScreenFraction(fraction: Float) {
        if (readingMode != ReadingMode.CONTINUOUS || height <= 0) return
        scroller.forceFinished(true)
        val delta = height * fraction
        docScrollY = (docScrollY + delta).coerceIn(minContinuousScroll(), maxContinuousScroll())
        updateReportedVisiblePage()
        dryLayerView.invalidate()
    }

    private fun scrollToPage(pageIndex: Int) {
        val slot = continuousSlots.getOrNull(pageIndex) ?: return
        val scale = currentReferenceScale()
        docScrollY = (slot.topDocY * scale).coerceIn(0f, maxContinuousScroll())
        lastReportedVisiblePage = pageIndex
    }

    private fun updateReportedVisiblePage() {
        if (readingMode != ReadingMode.CONTINUOUS || continuousSlots.isEmpty()) return
        val center = height * 0.5f
        var bestIdx = lastReportedVisiblePage.coerceAtLeast(0)
        var bestDist = Float.MAX_VALUE
        for (slot in continuousSlots) {
            val t = computeContinuousTransform(slot)
            val mid = (t.pageToViewY(0f) + t.pageToViewY(slot.canonicalHeight)) * 0.5f
            val dist = abs(mid - center)
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = slot.pageIndex
            }
        }
        if (bestIdx != lastReportedVisiblePage) {
            lastReportedVisiblePage = bestIdx
            onVisiblePageChanged?.invoke(bestIdx)
        }
    }

    private fun effectiveCropRect(pageIndex: Int): CropRect {
        if (!layoutUsesCrop) return CropRect.FULL
        return renderedPages[pageIndex]?.cropRect
            ?: renderedPages.values.firstOrNull()?.cropRect
            ?: CropRect.FULL
    }

    private fun continuousCropRect(): CropRect {
        if (!layoutUsesCrop) return CropRect.FULL
        latchedContinuousCrop?.let { return it }
        val resolved = renderedPages[lastReportedVisiblePage]?.cropRect
            ?: renderedPages[0]?.cropRect
            ?: renderedPages.values.firstOrNull()?.cropRect
        if (resolved != null) {
            latchedContinuousCrop = resolved
            return resolved
        }
        return CropRect.FULL
    }

    private fun computeSinglePageTransform(pageIndex: Int): PageTransform {
        val dims = pageDimensions.getOrNull(pageIndex) ?: PageDimensions(1000, 1414)
        return CoordinateMapper.computePageTransform(
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat(),
            bitmapWidth = dims.width,
            bitmapHeight = dims.height,
            cropRect = effectiveCropRect(pageIndex),
            zoomScale = zoomScale,
            panX = panX,
            panY = panY,
        )
    }

    private fun isAutoContinuousLayout(): Boolean =
        readingMode == ReadingMode.CONTINUOUS && pagesPerViewMode == PagesPerView.AUTO && width > 0 && height > 0

    private fun referenceCanonicalHeight(): Float =
        pageDimensions.firstOrNull()?.canonicalHeight ?: (CoordinateMapper.CANONICAL_PAGE_WIDTH * 1.414f)

    private fun explicitContinuousScale(zoom: Float = zoomScale): Float? {
        if (!isAutoContinuousLayout()) return null
        return CoordinateMapper.computeAutoContinuousScale(
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat(),
            cropRect = continuousCropRect(),
            zoomScale = zoom,
            referenceCanonicalHeight = referenceCanonicalHeight(),
        )
    }

    private fun computeAutoContinuousCols(zoom: Float = zoomScale): Int =
        CoordinateMapper.computeAutoContinuousColumns(
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat(),
            cropRect = continuousCropRect(),
            zoomScale = zoom,
            pageCount = pageDimensions.size,
            referenceCanonicalHeight = referenceCanonicalHeight(),
        )

    private fun findContinuousAnchor(focusX: Float, focusY: Float): Pair<Int, Float> {
        val fallbackPage = lastReportedVisiblePage.coerceIn(0, (pageDimensions.size - 1).coerceAtLeast(0))
        if (continuousSlots.isEmpty() || width <= 0 || height <= 0) return fallbackPage to 0f
        val candidates = ArrayList<Pair<Int, PageTransform>>()
        for (slot in continuousSlots) {
            val tf = computeContinuousTransform(slot)
            val top = tf.pageToViewY(0f)
            val bottom = tf.pageToViewY(slot.canonicalHeight)
            if (bottom >= -height && top <= height * 2f) {
                candidates.add(slot.pageIndex to tf)
            }
        }
        val hit = CoordinateMapper.findHitPage(focusX, focusY, candidates) ?: return fallbackPage to 0f
        return hit.first to hit.second.viewToPageY(focusY)
    }

    private fun computeContinuousTransform(slot: ContinuousPageSlot): PageTransform =
        CoordinateMapper.computeContinuousPageTransform(
            slot = slot,
            viewWidth = width.toFloat(),
            cropRect = continuousCropRect(),
            zoomScale = zoomScale,
            panX = panX,
            scrollY = docScrollY,
            explicitScale = explicitContinuousScale(),
        )

    private fun minContinuousScroll(): Float =
        CoordinateMapper.minContinuousScrollY(height.toFloat())

    private fun maxContinuousScroll(): Float =
        CoordinateMapper.maxContinuousScrollY(
            slots = continuousSlots,
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat(),
            cropRect = continuousCropRect(),
            zoomScale = zoomScale,
            explicitScale = explicitContinuousScale(),
        )

    private fun computeVisibleSpreadTransforms(): List<Pair<VisibleSpreadPage, PageTransform>> {
        if (pageDimensions.isEmpty()) return emptyList()
        val visible = SpreadNavigation.visibleSpreadPages(
            pageIndex = currentSinglePageIndex,
            halfTurnStep = halfTurnStep,
            columns = pagesPerView,
            pageCount = pageDimensions.size,
        )
        val transforms = CoordinateMapper.computeSpreadPageTransforms(
            pages = visible.map { it.pageIndex to pageDimensions[it.pageIndex] },
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat(),
            cropRectOf = ::effectiveCropRect,
            zoomScale = zoomScale,
            panX = panX,
            panY = panY,
        )
        return visible.zip(transforms) { v, (_, tf) -> v to tf }
    }

    private fun currentReferenceScale(): Float =
        if (readingMode == ReadingMode.SINGLE_PAGE) {
            if (pagesPerView == 1) {
                computeSinglePageTransform(currentSinglePageIndex).scale
            } else {
                computeVisibleSpreadTransforms().firstOrNull()?.second?.scale ?: 1f
            }
        } else {
            val slot = continuousSlots.firstOrNull() ?: return 1f
            computeContinuousTransform(slot).scale
        }

    private fun pageTransformFor(pageIndex: Int): PageTransform =
        if (readingMode == ReadingMode.SINGLE_PAGE) {
            if (pagesPerView == 1) {
                computeSinglePageTransform(pageIndex)
            } else {
                computeVisibleSpreadTransforms()
                    .firstOrNull { it.first.pageIndex == pageIndex }
                    ?.second
                    ?: computeSinglePageTransform(pageIndex)
            }
        } else {
            val slot = continuousSlots.getOrNull(pageIndex)
                ?: ContinuousPageSlot(pageIndex, 0f, 1414f, 1414f)
            computeContinuousTransform(slot)
        }

    private fun findPageAt(viewX: Float, viewY: Float): Int {
        if (pageDimensions.isEmpty()) return 0
        val maxIdx = pageDimensions.lastIndex
        if (readingMode == ReadingMode.SINGLE_PAGE || continuousSlots.isEmpty()) {
            val safeSingleIdx = currentSinglePageIndex.coerceIn(0, maxIdx)
            if (pagesPerView == 1) {
                if (halfTurnStep > 0 && safeSingleIdx + 1 < pageDimensions.size && viewY < height * 0.5f) {
                    return safeSingleIdx + 1
                }
                return safeSingleIdx
            }
            val spread = computeVisibleSpreadTransforms().map { it.first.pageIndex to it.second }
            return CoordinateMapper.findHitPage(viewX, viewY, spread)?.first?.coerceIn(0, maxIdx) ?: safeSingleIdx
        }
        val candidates = ArrayList<Pair<Int, PageTransform>>()
        for (slot in continuousSlots) {
            val t = computeContinuousTransform(slot)
            val top = t.pageToViewY(0f)
            val bottom = t.pageToViewY(slot.canonicalHeight)
            if (bottom >= -80f && top <= height + 80f) {
                candidates.add(slot.pageIndex to t)
            }
        }
        return CoordinateMapper.findHitPage(viewX, viewY, candidates)?.first?.coerceIn(0, maxIdx) ?: 0
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pointerIndex = event.actionIndex
        if (pointerIndex !in 0 until event.pointerCount) return false
        val toolType = event.getToolType(pointerIndex)
        val isStylusEvent = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        val shouldDraw = isStylusEvent || (toolState.allowFingerDrawing && event.pointerCount == 1 && !isScaling)

        if (activeStrokeId != null || isErasing) {
            if (!isStylusEvent && !toolState.allowFingerDrawing) return true
            return handleInkEvent(event, toolType)
        }

        if (shouldDraw) {
            return handleInkEvent(event, toolType)
        }

        return handleNavigationEvent(event)
    }

    private fun handleInkEvent(event: MotionEvent, toolType: Int): Boolean {
        val action = event.actionMasked
        val pointerIndex = event.actionIndex
        if (pointerIndex !in 0 until event.pointerCount) return true
        val pointerId = event.getPointerId(pointerIndex)

        val sideButtonPressed = event.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY) ||
            event.isButtonPressed(MotionEvent.BUTTON_STYLUS_SECONDARY)
        val useEraser = toolType == MotionEvent.TOOL_TYPE_ERASER ||
            sideButtonPressed ||
            toolState.tool == InkTool.ERASER

        if (isErasing || (action == MotionEvent.ACTION_DOWN && useEraser)) {
            return handleEraseEvent(event)
        }

        predictor.record(event)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (pageDimensions.isEmpty()) return true
                scroller.forceFinished(true)
                parent?.requestDisallowInterceptTouchEvent(true)
                requestUnbufferedDispatch(event)

                val targetPage = findPageAt(event.x, event.y)
                activeStrokePageIndex = targetPage
                activeStrokeDocumentKey = documentKey
                val viewToPage = pageTransformFor(targetPage).toViewToPageMatrix()

                try {
                    val strokeId = inProgressStrokesView.startStroke(
                        event = event,
                        pointerId = pointerId,
                        brush = toolState.toBrush(),
                        motionEventToWorldTransform = viewToPage,
                        strokeToWorldTransform = IDENTITY_MATRIX,
                    )
                    activeStrokePointerId = pointerId
                    activeStrokeId = strokeId
                } catch (_: RuntimeException) {
                    activeStrokePointerId = MotionEvent.INVALID_POINTER_ID
                    activeStrokeId = null
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val strokeId = activeStrokeId ?: return true
                val idx = event.findPointerIndex(activeStrokePointerId)
                if (idx >= 0) {
                    val predicted = predictor.predict()
                    try {
                        inProgressStrokesView.addToStroke(event, activeStrokePointerId, strokeId, predicted)
                    } catch (_: RuntimeException) {
                        cancelActiveInk()
                    } finally {
                        predicted?.recycle()
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val strokeId = activeStrokeId
                if (strokeId != null && pointerId == activeStrokePointerId) {
                    try {
                        inProgressStrokesView.finishStroke(event, pointerId, strokeId)
                    } catch (_: RuntimeException) {
                        cancelActiveInk()
                    }
                    activeStrokePointerId = MotionEvent.INVALID_POINTER_ID
                    activeStrokeId = null
                } else if (action == MotionEvent.ACTION_UP) {
                    cancelActiveInk()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveInk()
                return true
            }
        }
        return true
    }

    private fun handleEraseEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val pageIdx = findPageAt(event.x, event.y)
        val transform = pageTransformFor(pageIdx)
        val px = transform.viewToPageX(event.x)
        val py = transform.viewToPageY(event.y)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                parent?.requestDisallowInterceptTouchEvent(true)
                isErasing = true
                dirtyErasedPages.clear()
                lastErasePageIndex = pageIdx
                lastErasePageX = px
                lastErasePageY = py
                eraserCursorViewX = event.x
                eraserCursorViewY = event.y
                eraseAtSegment(pageIdx, px, py, px, py)
                dryLayerView.invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isErasing) return true
                eraserCursorViewX = event.x
                eraserCursorViewY = event.y
                if (pageIdx == lastErasePageIndex) {
                    eraseAtSegment(pageIdx, lastErasePageX, lastErasePageY, px, py)
                } else {
                    eraseAtSegment(pageIdx, px, py, px, py)
                }
                lastErasePageIndex = pageIdx
                lastErasePageX = px
                lastErasePageY = py
                dryLayerView.invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isErasing && dirtyErasedPages.isNotEmpty()) {
                    for (dirtyPage in dirtyErasedPages) {
                        onAnnotationsCommitted?.invoke(
                            dirtyPage,
                            strokesByPage[dirtyPage].orEmpty(),
                            symbolsByPage[dirtyPage].orEmpty(),
                            emptyList(),
                        )
                    }
                }
                isErasing = false
                dirtyErasedPages.clear()
                lastErasePageIndex = -1
                eraserCursorViewX = -1f
                eraserCursorViewY = -1f
                dryLayerView.invalidate()
                return true
            }
        }
        return true
    }

    private fun eraseAtSegment(pageIndex: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val currentStrokes = strokesByPage[pageIndex].orEmpty()
        if (currentStrokes.isNotEmpty()) {
            val segment = MutableSegment(MutableVec(x0, y0), MutableVec(x1, y1))
            val sweep = MutableParallelogram().populateFromSegmentAndPadding(segment, ERASER_RADIUS_PAGE)
            val remainingStrokes = currentStrokes.filterNot { stroke ->
                stroke.shape.intersects(sweep, AffineTransform.IDENTITY)
            }
            if (remainingStrokes.size != currentStrokes.size) {
                strokesByPage = strokesByPage + (pageIndex to remainingStrokes)
                dirtyErasedPages.add(pageIndex)
            }
        }

        val currentSymbols = symbolsByPage[pageIndex].orEmpty()
        if (currentSymbols.isNotEmpty()) {
            val remainingSymbols = currentSymbols.filterNot { sym ->
                symbolRenderer.intersectsEraserSegment(sym, x0, y0, x1, y1, ERASER_RADIUS_PAGE)
            }
            if (remainingSymbols.size != currentSymbols.size) {
                symbolsByPage = symbolsByPage + (pageIndex to remainingSymbols)
                dirtyErasedPages.add(pageIndex)
            }
        }
    }

    private fun handleNavigationEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (!isScaling) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    scroller.forceFinished(true)
                    dragStartX = event.x
                    dragStartY = event.y
                    lastFingerX = event.x
                    lastFingerY = event.y
                    fingerDragActive = true
                    dragMovedEnough = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    fingerDragActive = false
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // Seamlessly hand off to the remaining finger when lifting one finger after a pinch.
                    if (event.pointerCount == 2) {
                        val remainingIndex = if (event.actionIndex == 0) 1 else 0
                        if (remainingIndex < event.pointerCount) {
                            lastFingerX = event.getX(remainingIndex)
                            lastFingerY = event.getY(remainingIndex)
                            fingerDragActive = true
                            dragMovedEnough = true
                        } else {
                            fingerDragActive = false
                        }
                    } else {
                        fingerDragActive = false
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (fingerDragActive && event.pointerCount == 1) {
                        val dx = event.x - lastFingerX
                        val dy = event.y - lastFingerY
                        lastFingerX = event.x
                        lastFingerY = event.y

                        if (!dragMovedEnough) {
                            val totalDx = event.x - dragStartX
                            val totalDy = event.y - dragStartY
                            if (abs(totalDx) > 8f || abs(totalDy) > 8f) {
                                dragMovedEnough = true
                            }
                        }

                        if (dragMovedEnough) {
                            if (readingMode == ReadingMode.SINGLE_PAGE) {
                                // In "Ajustar" mode on single page, keep the fitted page fixed; free drag when unlocked.
                                if (!cropAxisLocked) {
                                    panX += dx
                                    panY += dy
                                }
                            } else {
                                // In "Ajustar" mode on continuous scroll, allow vertical rail scrolling only.
                                if (!cropAxisLocked) {
                                    panX += dx
                                }
                                docScrollY = (docScrollY - dy).coerceIn(minContinuousScroll(), maxContinuousScroll())
                                updateReportedVisiblePage()
                            }
                            dryLayerView.invalidate()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    fingerDragActive = false
                    dragMovedEnough = false
                }
            }
        }
        return true
    }

    private fun cancelActiveInk() {
        activeStrokeId?.let {
            try {
                inProgressStrokesView.cancelStroke(it, null)
            } catch (_: RuntimeException) {
            }
        }
        activeStrokeId = null
        activeStrokePointerId = MotionEvent.INVALID_POINTER_ID
        isErasing = false
        dirtyErasedPages.clear()
        eraserCursorViewX = -1f
        eraserCursorViewY = -1f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (readingMode == ReadingMode.CONTINUOUS && w > 0 && h > 0 && pageDimensions.isNotEmpty()) {
            val anchorPage = lastReportedVisiblePage.coerceIn(0, pageDimensions.lastIndex)
            if (pagesPerViewMode == PagesPerView.AUTO) {
                val newCols = computeAutoContinuousCols(zoomScale)
                if (newCols != pagesPerView || continuousSlots.firstOrNull()?.columns != newCols) {
                    pagesPerView = newCols
                    continuousSlots = CoordinateMapper.buildContinuousLayout(pageDimensions, columns = newCols)
                    panX = 0f
                    onAutoColumnsChanged?.invoke(newCols)
                }
            }
            if (oldw > 0 && oldh > 0) {
                scrollToPage(anchorPage)
            }
            docScrollY = docScrollY.coerceIn(minContinuousScroll(), maxContinuousScroll())
            updateReportedVisiblePage()
        }
    }

    override fun onDetachedFromWindow() {
        cancelActiveInk()
        inProgressStrokesView.removeFinishedStrokesListener(finishedListener)
        super.onDetachedFromWindow()
    }

    companion object {
        private val IDENTITY_MATRIX = Matrix()
        private const val ERASER_RADIUS_PAGE = 18f
    }
}
