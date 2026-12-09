package com.arcoviewer.app.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
import com.arcoviewer.app.pdf.CoordinateMapper
import com.arcoviewer.app.pdf.CropRect
import com.arcoviewer.app.pdf.PageTransform
import kotlin.math.abs

/**
 * Combined sheet-music PDF renderer + low-latency Jetpack Ink surface.
 *
 * Input contract for orchestra stand use:
 * - Stylus (TOOL_TYPE_STYLUS / TOOL_TYPE_ERASER) always annotates or erases (side button = temporary eraser).
 * - Finger navigates (pinch-to-zoom, pan when zoomed, edge taps / horizontal swipe to turn pages, center tap toggles toolbar),
 *   unless [toolState.allowFingerDrawing] is explicitly enabled.
 */
@SuppressLint("ViewConstructor")
class ScoreAnnotationView(context: Context) : FrameLayout(context) {

    var onStrokesCommitted: ((List<Stroke>) -> Unit)? = null
    var onPreviousPage: (() -> Unit)? = null
    var onNextPage: (() -> Unit)? = null
    var onToggleToolbar: (() -> Unit)? = null

    private var pageBitmap: Bitmap? = null
    private var autoCropRect: CropRect = CropRect.FULL
    private var autoCropEnabled: Boolean = true
    private var toolState: InkToolState = InkToolState()
    private var finishedStrokes: List<Stroke> = emptyList()

    private var zoomScale: Float = 1f
    private var panX: Float = 0f
    private var panY: Float = 0f
    private var pageTransform: PageTransform = PageTransform(1f, 0f, 0f, 1000f, 1414f)
    private val pageToViewMatrix = Matrix()
    private val viewToPageMatrix = Matrix()

    private val strokeRenderer = CanvasStrokeRenderer.create()
    private val inProgressStrokesView = InProgressStrokesView(context)
    private val predictor = MotionEventPredictor.newInstance(inProgressStrokesView)

    private var activeStrokePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeStrokeId: InProgressStrokeId? = null
    private var isErasing: Boolean = false
    private var lastErasePageX: Float = 0f
    private var lastErasePageY: Float = 0f
    private var eraseDirty: Boolean = false
    private var eraserCursorViewX: Float = -1f
    private var eraserCursorViewY: Float = -1f

    private var isScaling: Boolean = false
    private var lastFingerX: Float = 0f
    private var lastFingerY: Float = 0f
    private var fingerPanActive: Boolean = false

    private val backgroundColorInt = Color.parseColor("#141416")
    private val pageShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCEF4444")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val dryLayerView = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(backgroundColorInt)

            val bmp = pageBitmap ?: return
            val destRect = RectF(
                pageTransform.pageToViewX(0f),
                pageTransform.pageToViewY(0f),
                pageTransform.pageToViewX(pageTransform.pageWidthCanonical),
                pageTransform.pageToViewY(pageTransform.pageHeightCanonical),
            )
            canvas.drawRect(destRect, pageShadowPaint)
            canvas.drawBitmap(bmp, null, destRect, bitmapPaint)

            // CanvasStrokeRenderer expects the canvas to already carry stroke-to-view transform;
            // pageToViewMatrix is also passed so Ink picks the right LOD/antialiasing scale.
            canvas.save()
            canvas.concat(pageToViewMatrix)
            for (stroke in finishedStrokes) {
                strokeRenderer.draw(canvas, stroke, pageToViewMatrix)
            }
            canvas.restore()

            if (isErasing && eraserCursorViewX >= 0f && eraserCursorViewY >= 0f) {
                val radiusPx = ERASER_RADIUS_PAGE * pageTransform.scale
                canvas.drawCircle(eraserCursorViewX, eraserCursorViewY, radiusPx, eraserCursorPaint)
            }
        }
    }

    private val finishedListener = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            if (strokes.isEmpty()) return
            val updated = finishedStrokes + strokes.values
            finishedStrokes = updated
            dryLayerView.invalidate()
            inProgressStrokesView.removeFinishedStrokes(strokes.keys)
            onStrokesCommitted?.invoke(updated)
        }
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val oldScale = zoomScale
                val newScale = (zoomScale * detector.scaleFactor).coerceIn(
                    CoordinateMapper.MIN_ZOOM,
                    CoordinateMapper.MAX_ZOOM,
                )
                if (newScale != oldScale) {
                    val ratio = newScale / oldScale
                    panX = (panX - (detector.focusX - width * 0.5f)) * ratio + (detector.focusX - width * 0.5f)
                    panY = (panY - (detector.focusY - height * 0.5f)) * ratio + (detector.focusY - height * 0.5f)
                    zoomScale = newScale
                    recomputeTransform()
                }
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
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (width <= 0) return false
                val fraction = e.x / width.toFloat()
                when {
                    fraction < 0.28f -> onPreviousPage?.invoke()
                    fraction > 0.72f -> onNextPage?.invoke()
                    else -> onToggleToolbar?.invoke()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (abs(zoomScale - 1f) > 0.05f) {
                    resetZoom()
                } else {
                    zoomScale = 2f
                    panX = (width * 0.5f - e.x) * 0.8f
                    panY = (height * 0.5f - e.y) * 0.8f
                    recomputeTransform()
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (zoomScale > 1.05f) return false
                val dx = e2.x - (e1?.x ?: e2.x)
                val dy = e2.y - (e1?.y ?: e2.y)
                if (abs(dx) > abs(dy) * 1.4f && abs(dx) > 90f && abs(velocityX) > 350f) {
                    if (dx < 0) onNextPage?.invoke() else onPreviousPage?.invoke()
                    return true
                }
                return false
            }
        },
    )

    init {
        setBackgroundColor(backgroundColorInt)
        addView(dryLayerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inProgressStrokesView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inProgressStrokesView.addFinishedStrokesListener(finishedListener)
        inProgressStrokesView.eagerInit()
    }

    fun setPage(bitmap: Bitmap?, cropRect: CropRect, strokes: List<Stroke>, resetViewport: Boolean) {
        val pageChanged = pageBitmap !== bitmap || autoCropRect != cropRect || resetViewport
        if (pageChanged) {
            cancelActiveInk()
            pageBitmap = bitmap
            autoCropRect = cropRect
            if (resetViewport) {
                zoomScale = 1f
                panX = 0f
                panY = 0f
            }
            finishedStrokes = strokes
            recomputeTransform()
        } else if (finishedStrokes !== strokes) {
            finishedStrokes = strokes
            dryLayerView.invalidate()
        }
    }

    fun setStrokes(strokes: List<Stroke>) {
        finishedStrokes = strokes
        dryLayerView.invalidate()
    }

    fun setAutoCropEnabled(enabled: Boolean) {
        if (autoCropEnabled == enabled) return
        autoCropEnabled = enabled
        zoomScale = 1f
        panX = 0f
        panY = 0f
        recomputeTransform()
    }

    fun setToolState(state: InkToolState) {
        toolState = state
    }

    fun resetZoom() {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        recomputeTransform()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeTransform()
    }

    private fun recomputeTransform() {
        val bmp = pageBitmap
        val effectiveCrop = if (autoCropEnabled) autoCropRect else CropRect.FULL
        pageTransform = CoordinateMapper.computePageTransform(
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat(),
            bitmapWidth = bmp?.width ?: 1000,
            bitmapHeight = bmp?.height ?: 1414,
            cropRect = effectiveCrop,
            zoomScale = zoomScale,
            panX = panX,
            panY = panY,
        )
        pageTransform.toPageToViewMatrix(pageToViewMatrix)
        pageTransform.toViewToPageMatrix(viewToPageMatrix)
        dryLayerView.invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pointerIndex = event.actionIndex
        val toolType = event.getToolType(pointerIndex)
        val isStylusEvent = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        val shouldDraw = isStylusEvent || (toolState.allowFingerDrawing && event.pointerCount == 1 && !isScaling)

        // If a stylus is actively drawing/erasing, ignore palm/finger events completely.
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
                parent?.requestDisallowInterceptTouchEvent(true)
                requestUnbufferedDispatch(event)
                val strokeId = inProgressStrokesView.startStroke(
                    event = event,
                    pointerId = pointerId,
                    brush = toolState.toBrush(),
                    motionEventToWorldTransform = viewToPageMatrix,
                    strokeToWorldTransform = IDENTITY_MATRIX,
                )
                activeStrokePointerId = pointerId
                activeStrokeId = strokeId
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val strokeId = activeStrokeId ?: return true
                val idx = event.findPointerIndex(activeStrokePointerId)
                if (idx >= 0) {
                    val predicted = predictor.predict()
                    try {
                        inProgressStrokesView.addToStroke(event, activeStrokePointerId, strokeId, predicted)
                    } finally {
                        predicted?.recycle()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val strokeId = activeStrokeId
                if (strokeId != null && pointerId == activeStrokePointerId) {
                    inProgressStrokesView.finishStroke(event, pointerId, strokeId)
                }
                activeStrokePointerId = MotionEvent.INVALID_POINTER_ID
                activeStrokeId = null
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
        val px = pageTransform.viewToPageX(event.x)
        val py = pageTransform.viewToPageY(event.y)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                isErasing = true
                eraseDirty = false
                lastErasePageX = px
                lastErasePageY = py
                eraserCursorViewX = event.x
                eraserCursorViewY = event.y
                eraseAtSegment(px, py, px, py)
                dryLayerView.invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isErasing) return true
                eraserCursorViewX = event.x
                eraserCursorViewY = event.y
                eraseAtSegment(lastErasePageX, lastErasePageY, px, py)
                lastErasePageX = px
                lastErasePageY = py
                dryLayerView.invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isErasing && eraseDirty) {
                    onStrokesCommitted?.invoke(finishedStrokes)
                }
                isErasing = false
                eraseDirty = false
                eraserCursorViewX = -1f
                eraserCursorViewY = -1f
                dryLayerView.invalidate()
                return true
            }
        }
        return true
    }

    private fun eraseAtSegment(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (finishedStrokes.isEmpty()) return
        val segment = MutableSegment(MutableVec(x0, y0), MutableVec(x1, y1))
        val sweep = MutableParallelogram().populateFromSegmentAndPadding(segment, ERASER_RADIUS_PAGE)
        val remaining = finishedStrokes.filterNot { stroke ->
            stroke.shape.intersects(sweep, AffineTransform.IDENTITY)
        }
        if (remaining.size != finishedStrokes.size) {
            finishedStrokes = remaining
            eraseDirty = true
        }
    }

    private fun handleNavigationEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (!isScaling && zoomScale > 1.01f) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastFingerX = event.x
                    lastFingerY = event.y
                    fingerPanActive = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (fingerPanActive && event.pointerCount == 1) {
                        panX += event.x - lastFingerX
                        panY += event.y - lastFingerY
                        lastFingerX = event.x
                        lastFingerY = event.y
                        recomputeTransform()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    fingerPanActive = false
                }
            }
        }
        return true
    }

    private fun cancelActiveInk() {
        activeStrokeId?.let { inProgressStrokesView.cancelStroke(it, null) }
        activeStrokeId = null
        activeStrokePointerId = MotionEvent.INVALID_POINTER_ID
        isErasing = false
        eraserCursorViewX = -1f
        eraserCursorViewY = -1f
    }

    override fun onDetachedFromWindow() {
        cancelActiveInk()
        inProgressStrokesView.removeFinishedStrokesListener(finishedListener)
        super.onDetachedFromWindow()
    }

    companion object {
        private val IDENTITY_MATRIX = Matrix()
        private const val ERASER_RADIUS_PAGE = 14f
    }
}
