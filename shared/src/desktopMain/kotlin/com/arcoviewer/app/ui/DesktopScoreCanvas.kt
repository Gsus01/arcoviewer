@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.arcoviewer.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.DesktopMusicSymbolRenderer
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.pdf.CoordinateMapper
import com.arcoviewer.app.pdf.CropRect
import com.arcoviewer.app.pdf.DesktopRenderedPage
import com.arcoviewer.app.pdf.PageDimensions
import com.arcoviewer.app.pdf.PageTransform
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.SpreadNavigation
import com.arcoviewer.app.pdf.VisibleSpreadPage
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Allows keyboard/pedal handlers outside [DesktopScoreCanvas] to scroll CONTINUOUS mode
 * or adjust zoom cleanly.
 */
class DesktopCanvasViewportController {
    internal var onScrollContinuous: ((deltaScreens: Float) -> Unit)? = null
    internal var onAdjustZoom: ((factor: Float) -> Unit)? = null
    internal var onResetZoom: (() -> Unit)? = null

    fun scrollContinuousByViewport(direction: Int) {
        onScrollContinuous?.invoke(direction * 0.85f)
    }

    fun zoomIn() {
        onAdjustZoom?.invoke(1.18f)
    }

    fun zoomOut() {
        onAdjustZoom?.invoke(1f / 1.18f)
    }

    fun resetZoom() {
        onResetZoom?.invoke()
    }
}

private data class LiveStrokeStyle(
    val familyCode: Int,
    val colorArgb: Int,
    val size: Float,
)

private class CachedPathStore {
    val strokePaths = IdentityHashMap<ArcoStroke, Path>()
    val symbolPaths = HashMap<String, Pair<Path, Boolean>>()

    fun pathFor(stroke: ArcoStroke): Path =
        strokePaths.getOrPut(stroke) { buildStrokePath(stroke.points) }

    fun pathFor(symbol: MusicSymbolAnnotation, renderer: DesktopMusicSymbolRenderer): Pair<Path, Boolean>? {
        val key = "${symbol.id}_${symbol.kind}_${symbol.centerX}_${symbol.centerY}_${symbol.width}_${symbol.height}"
        symbolPaths[key]?.let { return it }
        val geom = renderer.buildVectorGeometry(symbol)
        if (geom.contours.isEmpty()) return null
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            for (contour in geom.contours) {
                if (contour.points.size < 2) continue
                moveTo(contour.points[0].x, contour.points[0].y)
                for (i in 1 until contour.points.size) {
                    lineTo(contour.points[i].x, contour.points[i].y)
                }
                if (contour.closed) close()
            }
        }
        val pair = path to geom.isFilled
        if (symbolPaths.size > 400) symbolPaths.clear()
        symbolPaths[key] = pair
        return pair
    }

    fun pruneStrokes(activeStrokes: Map<Int, List<ArcoStroke>>) {
        if (strokePaths.size <= 512) return
        val live = IdentityHashMap<ArcoStroke, Boolean>()
        for (list in activeStrokes.values) {
            for (s in list) live[s] = true
        }
        strokePaths.keys.retainAll(live.keys)
    }
}

/**
 * Compose/Skia Desktop sheet-music PDF renderer + low-latency annotation canvas supporting
 * CONTINUOUS and SINGLE_PAGE (with optional half-page turn), margin crop, zoom/pan/scroll wheel,
 * pen/highlighter/live-preview eraser (including stylus tail eraser), and Bravura SMuFL vector symbols.
 */
@Composable
fun DesktopScoreCanvas(
    modifier: Modifier = Modifier,
    documentKey: String,
    readingMode: ReadingMode,
    pagesPerView: Int = 1,
    halfTurnStep: Int,
    pageDimensions: List<PageDimensions>,
    singlePageIndex: Int,
    renderedPages: Map<Int, DesktopRenderedPage>,
    strokesByPage: Map<Int, List<ArcoStroke>>,
    symbolsByPage: Map<Int, List<MusicSymbolAnnotation>>,
    toolState: InkToolState,
    cropCommandSeq: Int,
    cropCommandValue: Boolean,
    symbolRenderer: DesktopMusicSymbolRenderer,
    viewportController: DesktopCanvasViewportController,
    onAnnotationsCommitted: (pageIndex: Int, strokes: List<ArcoStroke>, symbols: List<MusicSymbolAnnotation>, newlyAdded: List<ArcoStroke>) -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
    onVisiblePageChanged: (Int) -> Unit,
    onRequestPage: (Int) -> Unit,
    onToggleToolbar: () -> Unit,
    onManualViewportAdjusted: () -> Unit,
) {
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var zoomScale by remember(documentKey) { mutableFloatStateOf(1f) }
    var panX by remember(documentKey) { mutableFloatStateOf(0f) }
    var panY by remember(documentKey) { mutableFloatStateOf(0f) }
    var docScrollY by remember(documentKey) { mutableFloatStateOf(0f) }
    var layoutUsesCrop by remember(documentKey) { mutableStateOf(false) }

    var activeStrokePoints by remember(documentKey) { mutableStateOf<List<ArcoStrokePoint>>(emptyList()) }
    var activeStrokeStyle by remember(documentKey) { mutableStateOf<LiveStrokeStyle?>(null) }
    var activeStrokePageIndex by remember(documentKey) { mutableStateOf(-1) }
    var activeStrokeStartMs by remember(documentKey) { mutableStateOf(0L) }
    var eraserCursor by remember(documentKey) { mutableStateOf<Offset?>(null) }
    var erasingPreviewStrokes by remember(documentKey) { mutableStateOf<Map<Int, List<ArcoStroke>>>(emptyMap()) }
    var erasingPreviewSymbols by remember(documentKey) { mutableStateOf<Map<Int, List<MusicSymbolAnnotation>>>(emptyMap()) }

    val pathCache = remember(documentKey) { CachedPathStore() }
    LaunchedEffect(strokesByPage) {
        pathCache.pruneStrokes(strokesByPage)
    }

    val safeCols = pagesPerView.coerceAtLeast(1)
    val continuousSlots = remember(pageDimensions, safeCols) {
        CoordinateMapper.buildContinuousLayout(pageDimensions, columns = safeCols)
    }

    val latestReadingMode by rememberUpdatedState(readingMode)
    val latestPagesPerView by rememberUpdatedState(safeCols)
    val latestHalfTurnStep by rememberUpdatedState(halfTurnStep)
    val latestSinglePage by rememberUpdatedState(singlePageIndex)
    val latestPageDims by rememberUpdatedState(pageDimensions)
    val latestSlots by rememberUpdatedState(continuousSlots)
    val latestRendered by rememberUpdatedState(renderedPages)
    val latestStrokes by rememberUpdatedState(strokesByPage)
    val latestSymbols by rememberUpdatedState(symbolsByPage)
    val latestTool by rememberUpdatedState(toolState)
    val latestOnCommitted by rememberUpdatedState(onAnnotationsCommitted)
    val latestOnPrev by rememberUpdatedState(onPreviousPage)
    val latestOnNext by rememberUpdatedState(onNextPage)
    val latestOnVisible by rememberUpdatedState(onVisiblePageChanged)
    val latestOnRequest by rememberUpdatedState(onRequestPage)
    val latestOnToggleToolbar by rememberUpdatedState(onToggleToolbar)
    val latestOnManualAdjust by rememberUpdatedState(onManualViewportAdjusted)

    // Apply explicit margin-crop commands from toolbar.
    LaunchedEffect(cropCommandSeq, documentKey) {
        if (cropCommandSeq > 0) {
            layoutUsesCrop = cropCommandValue
            zoomScale = 1f
            panX = 0f
            panY = 0f
        }
    }

    // Reset pan on page change in SINGLE_PAGE mode only.
    LaunchedEffect(singlePageIndex, documentKey) {
        if (latestReadingMode == ReadingMode.SINGLE_PAGE) {
            panX = 0f
            panY = 0f
        }
    }

    fun clampContinuousScroll(rawY: Float): Float {
        val slots = latestSlots
        if (slots.isEmpty() || viewSize.width <= 0 || viewSize.height <= 0) return 0f
        val crop = effectiveCrop(latestRendered, latestSinglePage, layoutUsesCrop)
        val minY = CoordinateMapper.minContinuousScrollY(viewSize.height.toFloat())
        val maxY = CoordinateMapper.maxContinuousScrollY(
            slots = slots,
            viewWidth = viewSize.width.toFloat(),
            viewHeight = viewSize.height.toFloat(),
            cropRect = crop,
            zoomScale = zoomScale,
        )
        return rawY.coerceIn(minY, maxY)
    }

    fun reportVisibleContinuousPage(scrollY: Float) {
        val slots = latestSlots
        if (slots.isEmpty() || viewSize.width <= 0 || viewSize.height <= 0) return
        val crop = effectiveCrop(latestRendered, latestSinglePage, layoutUsesCrop)
        val centerY = viewSize.height * 0.5f
        var bestIdx = 0
        var bestDist = Float.MAX_VALUE
        for (slot in slots) {
            val tf = CoordinateMapper.computeContinuousPageTransform(
                slot = slot,
                viewWidth = viewSize.width.toFloat(),
                cropRect = crop,
                zoomScale = zoomScale,
                panX = panX,
                scrollY = scrollY,
            )
            val top = tf.offsetY
            val bottom = top + slot.canonicalHeight * tf.scale
            if (bottom >= -viewSize.height * 0.5f && top <= viewSize.height * 1.5f) {
                latestOnRequest(slot.pageIndex)
            }
            val mid = (top + bottom) * 0.5f
            val d = abs(mid - centerY)
            if (d < bestDist) {
                bestDist = d
                bestIdx = slot.pageIndex
            }
        }
        latestOnVisible(bestIdx)
    }

    // Jump scroll position when switching into CONTINUOUS mode, changing column count, or opening a new document
    // (never during continuous scroll updates, which would snap backward at high zoom).
    LaunchedEffect(readingMode, safeCols, documentKey) {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        if (readingMode == ReadingMode.CONTINUOUS && continuousSlots.isNotEmpty() && viewSize.width > 0) {
            val idx = latestSinglePage.coerceIn(0, continuousSlots.lastIndex)
            val crop = effectiveCrop(latestRendered, idx, layoutUsesCrop)
            val anchorTf = CoordinateMapper.computeContinuousPageTransform(
                slot = continuousSlots[idx],
                viewWidth = viewSize.width.toFloat(),
                cropRect = crop,
                zoomScale = 1f,
                panX = 0f,
                scrollY = 0f,
            )
            docScrollY = clampContinuousScroll(anchorTf.offsetY.coerceAtLeast(0f))
            reportVisibleContinuousPage(docScrollY)
        }
    }

    DisposableEffect(viewportController, documentKey) {
        viewportController.onScrollContinuous = { deltaScreens ->
            if (latestReadingMode == ReadingMode.CONTINUOUS && viewSize.height > 0) {
                docScrollY = clampContinuousScroll(docScrollY + viewSize.height * deltaScreens)
                reportVisibleContinuousPage(docScrollY)
            }
        }
        viewportController.onAdjustZoom = { factor ->
            val next = (zoomScale * factor).coerceIn(CoordinateMapper.MIN_ZOOM, CoordinateMapper.MAX_ZOOM)
            if (next != zoomScale) {
                val ratio = next / zoomScale
                zoomScale = next
                if (latestReadingMode == ReadingMode.CONTINUOUS) {
                    docScrollY = clampContinuousScroll(docScrollY * ratio)
                    reportVisibleContinuousPage(docScrollY)
                }
                latestOnManualAdjust()
            }
        }
        viewportController.onResetZoom = {
            zoomScale = 1f
            panX = 0f
            panY = 0f
        }
        onDispose {
            viewportController.onScrollContinuous = null
            viewportController.onAdjustZoom = null
            viewportController.onResetZoom = null
        }
    }

    fun computeSinglePageTransform(pageIdx: Int): PageTransform? {
        val dims = latestPageDims.getOrNull(pageIdx) ?: return null
        val crop = effectiveCrop(latestRendered, pageIdx, layoutUsesCrop)
        return CoordinateMapper.computePageTransform(
            viewWidth = viewSize.width.toFloat(),
            viewHeight = viewSize.height.toFloat(),
            bitmapWidth = dims.width,
            bitmapHeight = dims.height,
            cropRect = crop,
            zoomScale = zoomScale,
            panX = panX,
            panY = panY,
        )
    }

    fun computeVisibleSpreadTransforms(
        pageIdx: Int = latestSinglePage,
        step: Int = latestHalfTurnStep,
        cols: Int = latestPagesPerView,
        dims: List<PageDimensions> = latestPageDims,
        rendered: Map<Int, DesktopRenderedPage> = latestRendered,
        w: Float = viewSize.width.toFloat(),
        h: Float = viewSize.height.toFloat(),
    ): List<Pair<VisibleSpreadPage, PageTransform>> {
        val visible = SpreadNavigation.visibleSpreadPages(pageIdx, step, cols, dims.size)
        if (visible.isEmpty()) return emptyList()
        val transforms = CoordinateMapper.computeSpreadPageTransforms(
            pages = visible.map { it.pageIndex to dims[it.pageIndex] },
            viewWidth = w,
            viewHeight = h,
            cropRectOf = { idx -> effectiveCrop(rendered, idx, layoutUsesCrop) },
            zoomScale = zoomScale,
            panX = panX,
            panY = panY,
        )
        return visible.zip(transforms) { v, (_, tf) -> v to tf }
    }

    fun transformForPage(pageIdx: Int): PageTransform? {
        if (viewSize.width <= 0 || viewSize.height <= 0 || pageIdx !in latestPageDims.indices) return null
        if (latestReadingMode == ReadingMode.SINGLE_PAGE) {
            if (latestPagesPerView == 1) {
                return computeSinglePageTransform(pageIdx)
            }
            return computeVisibleSpreadTransforms()
                .firstOrNull { it.first.pageIndex == pageIdx }
                ?.second
                ?: computeSinglePageTransform(pageIdx)
        }
        val slot = latestSlots.getOrNull(pageIdx) ?: return null
        return CoordinateMapper.computeContinuousPageTransform(
            slot = slot,
            viewWidth = viewSize.width.toFloat(),
            cropRect = effectiveCrop(latestRendered, latestSinglePage, layoutUsesCrop),
            zoomScale = zoomScale,
            panX = panX,
            scrollY = docScrollY,
        )
    }

    fun findPageAndTransformAt(viewPos: Offset): Pair<Int, PageTransform>? {
        if (viewSize.width <= 0 || viewSize.height <= 0 || latestPageDims.isEmpty()) return null
        if (latestReadingMode == ReadingMode.SINGLE_PAGE) {
            if (latestPagesPerView == 1 && latestHalfTurnStep > 0 && latestSinglePage + 1 < latestPageDims.size) {
                val splitY = viewSize.height * 0.5f
                val targetPage = if (viewPos.y < splitY) latestSinglePage + 1 else latestSinglePage
                val tf = computeSinglePageTransform(targetPage) ?: return null
                return targetPage to tf
            }
            val spread = computeVisibleSpreadTransforms().map { it.first.pageIndex to it.second }
            return CoordinateMapper.findHitPage(viewPos.x, viewPos.y, spread)
        }
        val crop = effectiveCrop(latestRendered, latestSinglePage, layoutUsesCrop)
        val candidates = ArrayList<Pair<Int, PageTransform>>()
        for (slot in latestSlots) {
            val tf = CoordinateMapper.computeContinuousPageTransform(
                slot = slot,
                viewWidth = viewSize.width.toFloat(),
                cropRect = crop,
                zoomScale = zoomScale,
                panX = panX,
                scrollY = docScrollY,
            )
            val top = tf.offsetY
            val bottom = top + slot.canonicalHeight * tf.scale
            if (bottom >= -80f && top <= viewSize.height + 80f) {
                candidates.add(slot.pageIndex to tf)
            }
        }
        return CoordinateMapper.findHitPage(viewPos.x, viewPos.y, candidates)
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141416))
            .onSizeChanged { newSize ->
                viewSize = newSize
                if (latestReadingMode == ReadingMode.CONTINUOUS) {
                    docScrollY = clampContinuousScroll(docScrollY)
                    reportVisibleContinuousPage(docScrollY)
                }
            }
            .pointerInput(documentKey) {
                var isDrawing = false
                var isErasing = false
                var isPanning = false
                var dragMoved = false
                var pressPos = Offset.Zero
                var lastPos = Offset.Zero
                var lastErasePage = -1
                var lastEraseX = 0f
                var lastEraseY = 0f
                val workingStrokes = mutableMapOf<Int, MutableList<ArcoStroke>>()
                val workingSymbols = mutableMapOf<Int, MutableList<MusicSymbolAnnotation>>()
                val dirtyErasedPages = mutableSetOf<Int>()

                fun finishActiveGesture(releasePos: Offset?, allowClickAction: Boolean) {
                    when {
                        isDrawing && activeStrokePageIndex >= 0 -> {
                            val pts = ArcoStroke.simplifyPoints(activeStrokePoints, minDist = 0.5f)
                            val pageIdx = activeStrokePageIndex
                            val style = activeStrokeStyle
                            activeStrokePoints = emptyList()
                            activeStrokeStyle = null
                            activeStrokePageIndex = -1
                            isDrawing = false
                            if (pts.isNotEmpty() && style != null) {
                                val newStroke = ArcoStroke(
                                    familyCode = style.familyCode,
                                    colorArgb = style.colorArgb,
                                    size = style.size,
                                    epsilon = InkToolState.BRUSH_EPSILON,
                                    points = pts,
                                )
                                val existingStrokes = latestStrokes[pageIdx].orEmpty()
                                val existingSymbols = latestSymbols[pageIdx].orEmpty()
                                latestOnCommitted(pageIdx, existingStrokes + newStroke, existingSymbols, listOf(newStroke))
                            }
                        }
                        isErasing -> {
                            isErasing = false
                            eraserCursor = null
                            for (pageIdx in dirtyErasedPages) {
                                val finalStrokes = workingStrokes[pageIdx]?.toList() ?: latestStrokes[pageIdx].orEmpty()
                                val finalSymbols = workingSymbols[pageIdx]?.toList() ?: latestSymbols[pageIdx].orEmpty()
                                latestOnCommitted(pageIdx, finalStrokes, finalSymbols, emptyList())
                            }
                            workingStrokes.clear()
                            workingSymbols.clear()
                            dirtyErasedPages.clear()
                            erasingPreviewStrokes = emptyMap()
                            erasingPreviewSymbols = emptyMap()
                        }
                        isPanning -> {
                            isPanning = false
                            if (allowClickAction && !dragMoved && releasePos != null && viewSize.width > 0) {
                                val xFrac = releasePos.x / viewSize.width.toFloat()
                                if (latestReadingMode == ReadingMode.SINGLE_PAGE && xFrac < 0.16f) {
                                    latestOnPrev()
                                } else if (latestReadingMode == ReadingMode.SINGLE_PAGE && xFrac > 0.84f) {
                                    latestOnNext()
                                } else {
                                    latestOnToggleToolbar()
                                }
                            }
                        }
                    }
                }

                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue

                        // Mouse wheel scroll & Ctrl+Wheel zoom
                        if (event.type == PointerEventType.Scroll) {
                            val scrollDelta = change.scrollDelta
                            if (event.keyboardModifiers.isCtrlPressed) {
                                val factor = if (scrollDelta.y < 0f) 1.12f else 1f / 1.12f
                                val nextZoom = (zoomScale * factor).coerceIn(CoordinateMapper.MIN_ZOOM, CoordinateMapper.MAX_ZOOM)
                                if (nextZoom != zoomScale) {
                                    val ratio = nextZoom / zoomScale
                                    zoomScale = nextZoom
                                    if (latestReadingMode == ReadingMode.CONTINUOUS) {
                                        val anchorY = change.position.y
                                        docScrollY = clampContinuousScroll((docScrollY + anchorY) * ratio - anchorY)
                                        reportVisibleContinuousPage(docScrollY)
                                    } else {
                                        panX *= ratio
                                        panY *= ratio
                                    }
                                    latestOnManualAdjust()
                                }
                            } else if (latestReadingMode == ReadingMode.CONTINUOUS) {
                                docScrollY = clampContinuousScroll(docScrollY + scrollDelta.y * 84f)
                                if (abs(scrollDelta.x) > 0.01f) {
                                    panX -= scrollDelta.x * 64f
                                }
                                reportVisibleContinuousPage(docScrollY)
                            } else {
                                if (scrollDelta.y > 0.1f) latestOnNext()
                                else if (scrollDelta.y < -0.1f) latestOnPrev()
                            }
                            change.consume()
                            continue
                        }

                        if (event.type == PointerEventType.Press) {
                            pressPos = change.position
                            lastPos = change.position
                            dragMoved = false

                            val isStylusTailEraser = change.type == PointerType.Eraser
                            val isStylus = change.type == PointerType.Stylus
                            val isPanButton = event.button == PointerButton.Secondary ||
                                event.button == PointerButton.Tertiary ||
                                event.buttons.isSecondaryPressed ||
                                event.buttons.isTertiaryPressed
                            val shouldUseInkTool = !isPanButton &&
                                (isStylusTailEraser || isStylus || (latestTool.allowFingerDrawing && (event.button == PointerButton.Primary || event.buttons.isPrimaryPressed)))

                            if (shouldUseInkTool) {
                                val hit = findPageAndTransformAt(change.position)
                                if (hit != null) {
                                    val (pageIdx, tf) = hit
                                    val px = tf.viewToPageX(change.position.x)
                                    val py = tf.viewToPageY(change.position.y)
                                    if (isStylusTailEraser || latestTool.tool == InkTool.ERASER) {
                                        isErasing = true
                                        isDrawing = false
                                        isPanning = false
                                        eraserCursor = change.position
                                        lastErasePage = pageIdx
                                        lastEraseX = px
                                        lastEraseY = py
                                        workingStrokes.clear()
                                        workingSymbols.clear()
                                        dirtyErasedPages.clear()
                                        if (applyEraseSegment(
                                                pageIdx, px, py, px, py,
                                                eraserRadius = (24f / tf.scale).coerceIn(12f, 44f),
                                                latestStrokes, latestSymbols, workingStrokes, workingSymbols, dirtyErasedPages, symbolRenderer,
                                            )
                                        ) {
                                            erasingPreviewStrokes = erasingPreviewStrokes + (pageIdx to workingStrokes[pageIdx].orEmpty().toList())
                                            erasingPreviewSymbols = erasingPreviewSymbols + (pageIdx to workingSymbols[pageIdx].orEmpty().toList())
                                        }
                                    } else {
                                        isDrawing = true
                                        isErasing = false
                                        isPanning = false
                                        activeStrokePageIndex = pageIdx
                                        activeStrokeStartMs = System.currentTimeMillis()
                                        activeStrokeStyle = LiveStrokeStyle(
                                            familyCode = if (latestTool.tool == InkTool.HIGHLIGHTER) {
                                                InkToolState.FAMILY_HIGHLIGHTER
                                            } else {
                                                InkToolState.FAMILY_PEN
                                            },
                                            colorArgb = latestTool.activeColorArgb,
                                            size = latestTool.activeSize,
                                        )
                                        val pressure = if (change.pressure.isFinite() && change.pressure > 0f) {
                                            change.pressure.coerceIn(0f, 1f)
                                        } else {
                                            0.5f
                                        }
                                        activeStrokePoints = listOf(ArcoStrokePoint(px, py, pressure, 0L))
                                    }
                                    change.consume()
                                }
                            } else {
                                isPanning = true
                                isDrawing = false
                                isErasing = false
                            }
                            continue
                        }

                        if (event.type == PointerEventType.Move) {
                            // Guard against stuck gesture if focus was lost or pointer released outside window.
                            if ((isDrawing || isErasing || isPanning) && !change.pressed) {
                                finishActiveGesture(releasePos = null, allowClickAction = false)
                                continue
                            }

                            val pos = change.position
                            val distFromPress = hypot(pos.x - pressPos.x, pos.y - pressPos.y)
                            if (distFromPress > 6f) dragMoved = true

                            when {
                                isDrawing && activeStrokePageIndex >= 0 -> {
                                    val tf = transformForPage(activeStrokePageIndex)
                                    if (tf != null) {
                                        val px = tf.viewToPageX(pos.x)
                                        val py = tf.viewToPageY(pos.y)
                                        val lastPt = activeStrokePoints.lastOrNull()
                                        if (lastPt == null || hypot(px - lastPt.x, py - lastPt.y) >= 0.6f) {
                                            val elapsed = (System.currentTimeMillis() - activeStrokeStartMs).coerceAtLeast(0L)
                                            val pressure = if (change.pressure.isFinite() && change.pressure > 0f) {
                                                change.pressure.coerceIn(0f, 1f)
                                            } else {
                                                0.5f
                                            }
                                            activeStrokePoints = activeStrokePoints + ArcoStrokePoint(px, py, pressure, elapsed)
                                        }
                                    }
                                    change.consume()
                                }
                                isErasing -> {
                                    eraserCursor = pos
                                    val hit = findPageAndTransformAt(pos)
                                    if (hit != null) {
                                        val (pageIdx, tf) = hit
                                        val px = tf.viewToPageX(pos.x)
                                        val py = tf.viewToPageY(pos.y)
                                        val x0 = if (pageIdx == lastErasePage) lastEraseX else px
                                        val y0 = if (pageIdx == lastErasePage) lastEraseY else py
                                        if (applyEraseSegment(
                                                pageIdx, x0, y0, px, py,
                                                eraserRadius = (24f / tf.scale).coerceIn(12f, 44f),
                                                latestStrokes, latestSymbols, workingStrokes, workingSymbols, dirtyErasedPages, symbolRenderer,
                                            )
                                        ) {
                                            erasingPreviewStrokes = erasingPreviewStrokes + (pageIdx to workingStrokes[pageIdx].orEmpty().toList())
                                            erasingPreviewSymbols = erasingPreviewSymbols + (pageIdx to workingSymbols[pageIdx].orEmpty().toList())
                                        }
                                        lastErasePage = pageIdx
                                        lastEraseX = px
                                        lastEraseY = py
                                    }
                                    change.consume()
                                }
                                isPanning && dragMoved -> {
                                    val dx = pos.x - lastPos.x
                                    val dy = pos.y - lastPos.y
                                    panX += dx
                                    if (latestReadingMode == ReadingMode.CONTINUOUS) {
                                        docScrollY = clampContinuousScroll(docScrollY - dy)
                                        reportVisibleContinuousPage(docScrollY)
                                    } else {
                                        panY += dy
                                    }
                                    latestOnManualAdjust()
                                    change.consume()
                                }
                            }
                            lastPos = pos
                            continue
                        }

                        if (event.type == PointerEventType.Release) {
                            finishActiveGesture(releasePos = change.position, allowClickAction = true)
                            change.consume()
                        }
                    }
                }
            },
    ) {
        if (pageDimensions.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas

        fun strokesFor(idx: Int): List<ArcoStroke> = erasingPreviewStrokes[idx] ?: strokesByPage[idx].orEmpty()
        fun symbolsFor(idx: Int): List<MusicSymbolAnnotation> = erasingPreviewSymbols[idx] ?: symbolsByPage[idx].orEmpty()

        if (readingMode == ReadingMode.SINGLE_PAGE) {
            if (safeCols == 1 && halfTurnStep > 0 && singlePageIndex + 1 < pageDimensions.size) {
                val splitY = size.height * 0.5f
                clipRect(0f, 0f, size.width, splitY) {
                    val tfNext = computeSinglePageTransform(singlePageIndex + 1)
                    if (tfNext != null) {
                        drawPageLayer(
                            pageIndex = singlePageIndex + 1,
                            tf = tfNext,
                            rendered = renderedPages[singlePageIndex + 1],
                            strokes = strokesFor(singlePageIndex + 1),
                            symbols = symbolsFor(singlePageIndex + 1),
                            activeStrokePageIndex = activeStrokePageIndex,
                            activeStrokePoints = activeStrokePoints,
                            activeStrokeStyle = activeStrokeStyle,
                            symbolRenderer = symbolRenderer,
                            pathCache = pathCache,
                        )
                    }
                }
                clipRect(0f, splitY, size.width, size.height) {
                    val tfCurr = computeSinglePageTransform(singlePageIndex)
                    if (tfCurr != null) {
                        drawPageLayer(
                            pageIndex = singlePageIndex,
                            tf = tfCurr,
                            rendered = renderedPages[singlePageIndex],
                            strokes = strokesFor(singlePageIndex),
                            symbols = symbolsFor(singlePageIndex),
                            activeStrokePageIndex = activeStrokePageIndex,
                            activeStrokePoints = activeStrokePoints,
                            activeStrokeStyle = activeStrokeStyle,
                            symbolRenderer = symbolRenderer,
                            pathCache = pathCache,
                        )
                    }
                }
                drawLine(
                    color = Color(0xCCF59E0B),
                    start = Offset(0f, splitY),
                    end = Offset(size.width, splitY),
                    strokeWidth = 2.5f,
                )
            } else {
                val spread = computeVisibleSpreadTransforms(
                    pageIdx = singlePageIndex,
                    step = halfTurnStep,
                    cols = safeCols,
                    dims = pageDimensions,
                    rendered = renderedPages,
                    w = size.width,
                    h = size.height,
                )
                for ((visiblePage, tf) in spread) {
                    val idx = visiblePage.pageIndex
                    drawPageLayer(
                        pageIndex = idx,
                        tf = tf,
                        rendered = renderedPages[idx],
                        strokes = strokesFor(idx),
                        symbols = symbolsFor(idx),
                        activeStrokePageIndex = activeStrokePageIndex,
                        activeStrokePoints = activeStrokePoints,
                        activeStrokeStyle = activeStrokeStyle,
                        symbolRenderer = symbolRenderer,
                        pathCache = pathCache,
                    )
                    if (visiblePage.isPreTurned) {
                        // Subtle amber top accent bar marks pages pre-turned ahead of the current spread.
                        val barLeft = tf.pageToViewX(tf.visibleLeftCanonical)
                        val barRight = tf.pageToViewX(tf.visibleRightCanonical)
                        val barY = tf.pageToViewY(tf.visibleTopCanonical) + 2f
                        drawLine(
                            color = Color(0xDDF59E0B),
                            start = Offset(barLeft, barY),
                            end = Offset(barRight, barY),
                            strokeWidth = 4f,
                        )
                    }
                }
            }
        } else {
            val crop = effectiveCrop(renderedPages, singlePageIndex, layoutUsesCrop)
            for (slot in continuousSlots) {
                val tf = CoordinateMapper.computeContinuousPageTransform(
                    slot = slot,
                    viewWidth = size.width,
                    cropRect = crop,
                    zoomScale = zoomScale,
                    panX = panX,
                    scrollY = docScrollY,
                )
                val top = tf.offsetY
                val bottom = top + slot.canonicalHeight * tf.scale
                if (bottom < -60f || top > size.height + 60f) continue
                drawPageLayer(
                    pageIndex = slot.pageIndex,
                    tf = tf,
                    rendered = renderedPages[slot.pageIndex],
                    strokes = strokesFor(slot.pageIndex),
                    symbols = symbolsFor(slot.pageIndex),
                    activeStrokePageIndex = activeStrokePageIndex,
                    activeStrokePoints = activeStrokePoints,
                    activeStrokeStyle = activeStrokeStyle,
                    symbolRenderer = symbolRenderer,
                    pathCache = pathCache,
                )
            }
        }

        eraserCursor?.let { center ->
            drawCircle(color = Color(0x33F59E0B), radius = 22f, center = center)
            drawCircle(color = Color(0xCCF59E0B), radius = 22f, center = center, style = Stroke(width = 1.5f))
        }
    }
}

private fun effectiveCrop(
    renderedPages: Map<Int, DesktopRenderedPage>,
    pageIndex: Int,
    useCrop: Boolean,
): CropRect {
    if (!useCrop) return CropRect.FULL
    return renderedPages[pageIndex]?.cropRect
        ?: renderedPages.values.firstOrNull()?.cropRect
        ?: CropRect.FULL
}

private fun applyEraseSegment(
    pageIdx: Int,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    eraserRadius: Float,
    latestStrokes: Map<Int, List<ArcoStroke>>,
    latestSymbols: Map<Int, List<MusicSymbolAnnotation>>,
    workingStrokes: MutableMap<Int, MutableList<ArcoStroke>>,
    workingSymbols: MutableMap<Int, MutableList<MusicSymbolAnnotation>>,
    dirtyPages: MutableSet<Int>,
    symbolRenderer: DesktopMusicSymbolRenderer,
): Boolean {
    val strokes = workingStrokes.getOrPut(pageIdx) { latestStrokes[pageIdx].orEmpty().toMutableList() }
    val symbols = workingSymbols.getOrPut(pageIdx) { latestSymbols[pageIdx].orEmpty().toMutableList() }

    val removedStroke = strokes.removeAll { it.intersectsEraserSegment(x0, y0, x1, y1, eraserRadius) }
    val removedSym = symbols.removeAll { symbolRenderer.intersectsEraserSegment(it, x0, y0, x1, y1, eraserRadius) }
    if (removedStroke || removedSym) {
        dirtyPages.add(pageIdx)
        return true
    }
    return false
}

private fun DrawScope.drawPageLayer(
    pageIndex: Int,
    tf: PageTransform,
    rendered: DesktopRenderedPage?,
    strokes: List<ArcoStroke>,
    symbols: List<MusicSymbolAnnotation>,
    activeStrokePageIndex: Int,
    activeStrokePoints: List<ArcoStrokePoint>,
    activeStrokeStyle: LiveStrokeStyle?,
    symbolRenderer: DesktopMusicSymbolRenderer,
    pathCache: CachedPathStore,
) {
    if (tf.hasCustomVisibleClip) {
        clipRect(
            left = tf.pageToViewX(tf.visibleLeftCanonical),
            top = tf.pageToViewY(tf.visibleTopCanonical),
            right = tf.pageToViewX(tf.visibleRightCanonical),
            bottom = tf.pageToViewY(tf.visibleBottomCanonical),
        ) {
            drawPageLayerContent(
                pageIndex, tf, rendered, strokes, symbols,
                activeStrokePageIndex, activeStrokePoints, activeStrokeStyle,
                symbolRenderer, pathCache,
            )
        }
    } else {
        drawPageLayerContent(
            pageIndex, tf, rendered, strokes, symbols,
            activeStrokePageIndex, activeStrokePoints, activeStrokeStyle,
            symbolRenderer, pathCache,
        )
    }
}

private fun DrawScope.drawPageLayerContent(
    pageIndex: Int,
    tf: PageTransform,
    rendered: DesktopRenderedPage?,
    strokes: List<ArcoStroke>,
    symbols: List<MusicSymbolAnnotation>,
    activeStrokePageIndex: Int,
    activeStrokePoints: List<ArcoStrokePoint>,
    activeStrokeStyle: LiveStrokeStyle?,
    symbolRenderer: DesktopMusicSymbolRenderer,
    pathCache: CachedPathStore,
) {
    val pageW = tf.pageWidthCanonical * tf.scale
    val pageH = tf.pageHeightCanonical * tf.scale
    val dstOffset = IntOffset(tf.offsetX.roundToInt(), tf.offsetY.roundToInt())
    val dstSize = IntSize(pageW.roundToInt().coerceAtLeast(1), pageH.roundToInt().coerceAtLeast(1))

    drawRect(
        color = Color.White,
        topLeft = Offset(tf.offsetX, tf.offsetY),
        size = Size(pageW, pageH),
    )

    if (rendered != null) {
        drawImage(image = rendered.image, dstOffset = dstOffset, dstSize = dstSize)
    }

    withTransform({
        translate(left = tf.offsetX, top = tf.offsetY)
        scale(scaleX = tf.scale, scaleY = tf.scale, pivot = Offset.Zero)
    }) {
        for (stroke in strokes) {
            if (stroke.isHighlighter) drawCachedStroke(stroke, pathCache)
        }
        for (stroke in strokes) {
            if (!stroke.isHighlighter) drawCachedStroke(stroke, pathCache)
        }
        for (symbol in symbols) {
            drawCachedMusicSymbol(symbol, symbolRenderer, pathCache)
        }
        if (activeStrokePageIndex == pageIndex && activeStrokePoints.isNotEmpty() && activeStrokeStyle != null) {
            drawLiveStroke(activeStrokePoints, activeStrokeStyle)
        }
    }
}

private fun buildStrokePath(pts: List<ArcoStrokePoint>): Path = Path().apply {
    if (pts.size >= 2) {
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size - 1) {
            val cur = pts[i]
            val nxt = pts[i + 1]
            quadraticTo(cur.x, cur.y, (cur.x + nxt.x) * 0.5f, (cur.y + nxt.y) * 0.5f)
        }
        val last = pts.last()
        lineTo(last.x, last.y)
    }
}

private fun DrawScope.drawCachedStroke(stroke: ArcoStroke, pathCache: CachedPathStore) {
    val pts = stroke.points
    if (pts.isEmpty()) return
    val color = Color(stroke.colorArgb)
    val blend = if (stroke.isHighlighter) BlendMode.Multiply else BlendMode.SrcOver
    if (pts.size == 1) {
        drawCircle(
            color = color,
            radius = (stroke.size * 0.5f).coerceAtLeast(0.8f),
            center = Offset(pts[0].x, pts[0].y),
            blendMode = blend,
        )
        return
    }
    drawPath(
        path = pathCache.pathFor(stroke),
        color = color,
        style = Stroke(
            width = stroke.size.coerceAtLeast(1f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
        blendMode = blend,
    )
}

private fun DrawScope.drawLiveStroke(pts: List<ArcoStrokePoint>, style: LiveStrokeStyle) {
    val color = Color(style.colorArgb)
    val blend = if (style.familyCode == InkToolState.FAMILY_HIGHLIGHTER) BlendMode.Multiply else BlendMode.SrcOver
    if (pts.size == 1) {
        drawCircle(
            color = color,
            radius = (style.size * 0.5f).coerceAtLeast(0.8f),
            center = Offset(pts[0].x, pts[0].y),
            blendMode = blend,
        )
        return
    }
    drawPath(
        path = buildStrokePath(pts),
        color = color,
        style = Stroke(
            width = style.size.coerceAtLeast(1f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
        blendMode = blend,
    )
}

private fun DrawScope.drawCachedMusicSymbol(
    symbol: MusicSymbolAnnotation,
    symbolRenderer: DesktopMusicSymbolRenderer,
    pathCache: CachedPathStore,
) {
    val (path, isFilled) = pathCache.pathFor(symbol, symbolRenderer) ?: return
    val color = Color(symbol.colorArgb)
    if (isFilled) {
        drawPath(path = path, color = color)
    } else {
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = symbol.strokeWidth.coerceIn(2.0f, 6.5f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}
