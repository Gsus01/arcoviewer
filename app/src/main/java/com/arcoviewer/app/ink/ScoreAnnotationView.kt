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

    /** Called the moment the pen goes up, before the stroke has left the low-latency layer. */
    var onStrokeDrawn: ((documentKey: String, pageIndex: Int, stroke: InkStroke) -> Unit)? = null
    var onErased: ((documentKey: String, pageIndex: Int, strokes: List<InkStroke>, symbols: List<MusicSymbolAnnotation>) -> Unit)? = null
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
    private var strokesByPage: Map<Int, List<InkStroke>> = emptyMap()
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
    private val predictor = MotionEventPredictor.newInstance(this)

    // Jetpack Ink's layer only shows ink while the pen is down. What gets saved is collected here, so that
    // nothing that goes wrong in that layer can lose a stroke.
    private var wetLayer = createWetLayer()
    private var wetStrokeId: InProgressStrokeId? = null

    /** Finished strokes that the wet layer still shows; the page must not draw them twice. */
    private val awaitingHandoff = mutableMapOf<InProgressStrokeId, InkStroke>()
    private val handoffWatchdog: Runnable = Runnable(::checkHandoff)

    // Set while a pointer is drawing or erasing; every other pointer (a resting palm) is ignored meanwhile.
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeIsStylus: Boolean = false
    private var activePageIndex: Int = 0
    private var activeDocumentKey: String = ""
    private var activeTransform: PageTransform? = null
    private var activeTool: InkToolState = InkToolState()
    private val activePoints = ArrayList<ArcoStrokePoint>()
    private var activeStartMs: Long = 0L
    private val isInking: Boolean get() = activePointerId != MotionEvent.INVALID_POINTER_ID

    /** Fingers still down after a pen gesture must not start scrolling or tapping. */
    private var ignoreFingersUntilDown: Boolean = false

    private var isErasing: Boolean = false
    private var lastErasePageIndex: Int = -1
    private var lastErasePageX: Float = 0f
    private var lastErasePageY: Float = 0f
    private val erasedStrokes = mutableMapOf<Int, MutableList<InkStroke>>()
    private val erasedSymbols = mutableMapOf<Int, MutableList<MusicSymbolAnnotation>>()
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

        val strokes = visibleStrokes(pageIndex)
        val symbols = visibleSymbols(pageIndex)
        if (strokes.isNotEmpty() || symbols.isNotEmpty()) {
            transform.toPageToViewMatrix(scratchMatrix)
            canvas.save()
            canvas.concat(scratchMatrix)
            for (stroke in strokes) {
                if (awaitingHandoff.isNotEmpty() && awaitingHandoff.values.any { it === stroke }) continue
                stroke.ink?.let { strokeRenderer.draw(canvas, it, scratchMatrix) }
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

    private fun visibleStrokes(pageIndex: Int): List<InkStroke> {
        val all = strokesByPage[pageIndex].orEmpty()
        val erased = erasedStrokes[pageIndex] ?: return all
        return all.filterNot { stroke -> erased.any { it === stroke } }
    }

    private fun visibleSymbols(pageIndex: Int): List<MusicSymbolAnnotation> {
        val all = symbolsByPage[pageIndex].orEmpty()
        val erased = erasedSymbols[pageIndex] ?: return all
        return all.filterNot { symbol -> erased.any { it.id == symbol.id } }
    }

    private fun createWetLayer(): InProgressStrokesView = InProgressStrokesView(context).also { layer ->
        layer.addFinishedStrokesListener(
            object : InProgressStrokesFinishedListener {
                override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
                    // Same frame: the wet layer lets go of the strokes and the page starts drawing them.
                    try {
                        layer.removeFinishedStrokes(strokes.keys)
                    } catch (_: RuntimeException) {
                    }
                    awaitingHandoff.keys.removeAll(strokes.keys)
                    dryLayerView.invalidate()
                }
            },
        )
        layer.eagerInit()
    }

    private fun checkHandoff() {
        if (awaitingHandoff.isEmpty()) return
        // Ink waits for the pen to go up before handing anything over.
        if (isInking) postDelayed(handoffWatchdog, HANDOFF_TIMEOUT_MS) else replaceWetLayer()
    }

    /**
     * Jetpack Ink stops handing strokes over for good once it loses track of a single one, and then keeps
     * them painted over whatever score is open. Starting afresh is safe: every stroke is already saved.
     */
    private fun replaceWetLayer() {
        removeCallbacks(handoffWatchdog)
        awaitingHandoff.clear()
        wetStrokeId = null
        removeView(wetLayer)
        wetLayer = createWetLayer()
        addView(wetLayer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        dryLayerView.invalidate()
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
        addView(wetLayer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
        strokesByPage: Map<Int, List<InkStroke>>,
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

        if (docChanged || this.pageDimensions != pageDimensions || pvModeChanged || columnsChanged ||
            modeChanged || singlePageChanged || halfTurnChanged
        ) {
            // The page is about to move under the pen: keep what is drawn so far, in the score it belongs to.
            finishGesture(keepInk = true)
            if (awaitingHandoff.isNotEmpty()) replaceWetLayer()
        }

        this.toolState = toolState
        this.renderedPages = renderedPages
        this.strokesByPage = strokesByPage
        this.symbolsByPage = symbolsByPage
        this.cropAxisLocked = cropAxisLocked
        this.halfTurnStep = effectiveStep
        this.pagesPerViewMode = pagesPerViewMode

        if (docChanged || this.pageDimensions != pageDimensions) {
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
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            // The end of the previous gesture never arrived.
            if (isInking) finishGesture(keepInk = true)
            ignoreFingersUntilDown = false
        }
        if (isInking) {
            continueGesture(event)
            return true
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val index = event.actionIndex
            val toolType = event.getToolType(index)
            val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
            if (isStylus || (toolState.allowFingerDrawing && action == MotionEvent.ACTION_DOWN)) {
                // A palm may have landed first and started a scroll.
                if (action == MotionEvent.ACTION_POINTER_DOWN) cancelNavigation(event)
                startGesture(event, index, toolType, isStylus)
                return true
            }
        }
        if (ignoreFingersUntilDown) return true
        return handleNavigationEvent(event)
    }

    private fun startGesture(event: MotionEvent, index: Int, toolType: Int, isStylus: Boolean) {
        if (pageDimensions.isEmpty()) return
        scroller.forceFinished(true)
        parent?.requestDisallowInterceptTouchEvent(true)
        requestUnbufferedDispatch(event)

        val x = event.getX(index)
        val y = event.getY(index)
        val page = findPageAt(x, y)
        val transform = pageTransformFor(page)
        activePointerId = event.getPointerId(index)
        activeIsStylus = isStylus
        activePageIndex = page
        activeDocumentKey = documentKey
        activeTransform = transform
        activeTool = toolState
        activeStartMs = event.eventTime
        activePoints.clear()

        isErasing = toolType == MotionEvent.TOOL_TYPE_ERASER ||
            event.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY) ||
            event.isButtonPressed(MotionEvent.BUTTON_STYLUS_SECONDARY) ||
            toolState.tool == InkTool.ERASER
        if (isErasing) {
            lastErasePageIndex = -1
            eraseTo(x, y)
            return
        }

        addPoint(x, y, event.getPressure(index), event.eventTime)
        predictor.record(event)
        wetStrokeId = runCatching {
            wetLayer.startStroke(
                event = event,
                pointerId = activePointerId,
                brush = toolState.toBrush(),
                motionEventToWorldTransform = transform.toViewToPageMatrix(),
                strokeToWorldTransform = IDENTITY_MATRIX,
            )
        }.getOrNull()
    }

    private fun continueGesture(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index >= 0) followPointer(event, index)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.findPointerIndex(activePointerId)
                val isOurs = event.getPointerId(event.actionIndex) == activePointerId
                if (!isOurs && event.actionMasked == MotionEvent.ACTION_POINTER_UP) return
                if (index >= 0) followPointer(event, index)
                // The system flags a finger as cancelled when it turns out to be a palm.
                val isPalm = !activeIsStylus && event.flags and MotionEvent.FLAG_CANCELED != 0
                finishGesture(keepInk = !isPalm, upEvent = event.takeIf { isOurs })
            }

            // Compose sends its own cancel, without tool type or our pointer, whatever the system cancelled.
            // Ink drawn with a pen was meant; a finger may have been the start of a system gesture.
            MotionEvent.ACTION_CANCEL -> finishGesture(keepInk = activeIsStylus)
        }
    }

    private fun followPointer(event: MotionEvent, index: Int) {
        if (isErasing) {
            for (h in 0 until event.historySize) eraseTo(event.getHistoricalX(index, h), event.getHistoricalY(index, h))
            eraseTo(event.getX(index), event.getY(index))
            return
        }
        for (h in 0 until event.historySize) {
            addPoint(
                event.getHistoricalX(index, h),
                event.getHistoricalY(index, h),
                event.getHistoricalPressure(index, h),
                event.getHistoricalEventTime(h),
            )
        }
        addPoint(event.getX(index), event.getY(index), event.getPressure(index), event.eventTime)

        val wetId = wetStrokeId ?: return
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return
        predictor.record(event)
        val predicted = runCatching { predictor.predict() }.getOrNull()
        try {
            wetLayer.addToStroke(event, activePointerId, wetId, predicted)
        } catch (_: RuntimeException) {
            // Only the live preview is lost; the points are already in activePoints.
            cancelWetStroke()
        } finally {
            predicted?.recycle()
        }
    }

    private fun addPoint(x: Float, y: Float, pressure: Float, timeMs: Long) {
        val transform = activeTransform ?: return
        val px = transform.viewToPageX(x)
        val py = transform.viewToPageY(y)
        if (!px.isFinite() || !py.isFinite()) return
        val last = activePoints.lastOrNull()
        if (last != null && last.x == px && last.y == py) return
        activePoints += ArcoStrokePoint(
            x = px,
            y = py,
            pressure = if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 0.5f,
            elapsedTimeMillis = (timeMs - activeStartMs).coerceAtLeast(0L),
        )
    }

    /** Ends the current gesture, if any. This is the only way out of one, so nothing is left half drawn. */
    private fun finishGesture(keepInk: Boolean, upEvent: MotionEvent? = null) {
        if (!isInking) return
        val pointerId = activePointerId
        activePointerId = MotionEvent.INVALID_POINTER_ID
        ignoreFingersUntilDown = true

        if (isErasing) {
            finishErasing()
            return
        }
        if (!keepInk || activePoints.isEmpty()) {
            cancelWetStroke()
            activePoints.clear()
            return
        }

        val stroke = InkStroke(
            ArcoStroke(
                familyCode = if (activeTool.tool == InkTool.HIGHLIGHTER) InkToolState.FAMILY_HIGHLIGHTER else InkToolState.FAMILY_PEN,
                colorArgb = activeTool.activeColorArgb,
                size = activeTool.activeSize,
                epsilon = InkToolState.BRUSH_EPSILON,
                points = activePoints.toList(),
            ),
        )
        activePoints.clear()

        val wetId = wetStrokeId
        if (wetId != null && upEvent != null) {
            awaitingHandoff[wetId] = stroke
            try {
                wetLayer.finishStroke(upEvent, pointerId, wetId)
                wetStrokeId = null
                removeCallbacks(handoffWatchdog)
                postDelayed(handoffWatchdog, HANDOFF_TIMEOUT_MS)
            } catch (_: RuntimeException) {
                awaitingHandoff.remove(wetId)
            }
        }
        cancelWetStroke()

        if (activeDocumentKey == documentKey) {
            strokesByPage = strokesByPage + (activePageIndex to strokesByPage[activePageIndex].orEmpty() + stroke)
        }
        dryLayerView.invalidate()
        onStrokeDrawn?.invoke(activeDocumentKey, activePageIndex, stroke)
    }

    private fun cancelWetStroke() {
        val wetId = wetStrokeId ?: return
        wetStrokeId = null
        if (runCatching { wetLayer.cancelStroke(wetId, null) }.isFailure) replaceWetLayer()
    }

    private fun eraseTo(viewX: Float, viewY: Float) {
        val page = findPageAt(viewX, viewY)
        val transform = pageTransformFor(page)
        val x = transform.viewToPageX(viewX)
        val y = transform.viewToPageY(viewY)
        eraserCursorViewX = viewX
        eraserCursorViewY = viewY
        if (page == lastErasePageIndex) {
            eraseAtSegment(page, lastErasePageX, lastErasePageY, x, y)
        } else {
            eraseAtSegment(page, x, y, x, y)
        }
        lastErasePageIndex = page
        lastErasePageX = x
        lastErasePageY = y
        dryLayerView.invalidate()
    }

    private fun eraseAtSegment(pageIndex: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val strokes = visibleStrokes(pageIndex)
        if (strokes.isNotEmpty()) {
            val segment = MutableSegment(MutableVec(x0, y0), MutableVec(x1, y1))
            val sweep = MutableParallelogram().populateFromSegmentAndPadding(segment, ERASER_RADIUS_PAGE)
            val touched = strokes.filter { it.ink?.shape?.intersects(sweep, AffineTransform.IDENTITY) == true }
            if (touched.isNotEmpty()) erasedStrokes.getOrPut(pageIndex) { mutableListOf() } += touched
        }
        val touchedSymbols = visibleSymbols(pageIndex).filter {
            symbolRenderer.intersectsEraserSegment(it, x0, y0, x1, y1, ERASER_RADIUS_PAGE)
        }
        if (touchedSymbols.isNotEmpty()) erasedSymbols.getOrPut(pageIndex) { mutableListOf() } += touchedSymbols
    }

    private fun finishErasing() {
        isErasing = false
        eraserCursorViewX = -1f
        eraserCursorViewY = -1f
        val erased = (erasedStrokes.keys + erasedSymbols.keys).associateWith { page ->
            erasedStrokes[page].orEmpty().toList() to erasedSymbols[page].orEmpty().toList()
        }
        for (page in erased.keys) {
            strokesByPage = strokesByPage + (page to visibleStrokes(page))
            symbolsByPage = symbolsByPage + (page to visibleSymbols(page))
        }
        erasedStrokes.clear()
        erasedSymbols.clear()
        dryLayerView.invalidate()
        for ((page, items) in erased) onErased?.invoke(activeDocumentKey, page, items.first, items.second)
    }

    private fun cancelNavigation(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        handleNavigationEvent(cancel)
        cancel.recycle()
        isScaling = false
        fingerDragActive = false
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
        finishGesture(keepInk = true)
        removeCallbacks(handoffWatchdog)
        awaitingHandoff.clear()
        super.onDetachedFromWindow()
    }

    companion object {
        private val IDENTITY_MATRIX = Matrix()
        private const val ERASER_RADIUS_PAGE = 18f

        /** A healthy handoff takes a frame or two. */
        private const val HANDOFF_TIMEOUT_MS = 400L
    }
}
