package com.arcoviewer.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.ink.strokes.Stroke
import androidx.lifecycle.lifecycleScope
import com.arcoviewer.app.ink.DocumentUndoHistory
import com.arcoviewer.app.ink.ScoreAnnotationView
import com.arcoviewer.app.pdf.PdfDocumentController
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.SampleScoreGenerator
import com.arcoviewer.app.storage.StrokeStore
import com.arcoviewer.app.ui.ScoreViewerScreen
import com.arcoviewer.app.ui.ScoreViewerUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var strokeStore: StrokeStore
    private var controller: PdfDocumentController? = null
    private var annotationViewRef: ScoreAnnotationView? = null
    private val inFlightPages = mutableSetOf<Int>()
    private val saveJobs = mutableMapOf<Int, Job>()
    private val history = DocumentUndoHistory<List<Stroke>>()

    private var lastStylusButtonTimeMs = 0L
    private var lastStylusButtonId = -1

    private var uiState by mutableStateOf(ScoreViewerUiState())

    private val openPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            openPdfUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        strokeStore = StrokeStore(this)

        val savedModeName = getPreferences(MODE_PRIVATE).getString(PREF_READING_MODE, ReadingMode.CONTINUOUS.name)
        val savedMode = ReadingMode.entries.firstOrNull { it.name == savedModeName } ?: ReadingMode.CONTINUOUS
        uiState = uiState.copy(readingMode = savedMode)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        configureImmersiveMode()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ScoreViewerScreen(
                    state = uiState,
                    onViewCreated = { annotationViewRef = it },
                    onOpenPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                    onOpenSampleScore = { openSampleScore() },
                    onPreviousPage = { goToPage(uiState.pageIndex - 1) },
                    onNextPage = { goToPage(uiState.pageIndex + 1) },
                    onVisiblePageChanged = { visibleIdx ->
                        if (uiState.pageIndex != visibleIdx) {
                            uiState = uiState.copy(pageIndex = visibleIdx)
                            ensurePageLoaded(visibleIdx)
                            ensurePageLoaded(visibleIdx + 1)
                            ensurePageLoaded(visibleIdx - 1)
                        }
                    },
                    onRequestPage = { ensurePageLoaded(it) },
                    onToggleToolbar = { uiState = uiState.copy(toolbarVisible = !uiState.toolbarVisible) },
                    onToggleAutoCrop = {
                        val nextCrop = !uiState.cropFitted
                        uiState = uiState.copy(
                            cropFitted = nextCrop,
                            cropCommandSeq = uiState.cropCommandSeq + 1,
                            cropCommandValue = nextCrop,
                        )
                    },
                    onManualViewportAdjusted = {
                        if (uiState.cropFitted) {
                            uiState = uiState.copy(cropFitted = false)
                        }
                    },
                    onOpenSettings = { uiState = uiState.copy(settingsOpen = true) },
                    onCloseSettings = { uiState = uiState.copy(settingsOpen = false) },
                    onReadingModeChange = { mode ->
                        getPreferences(MODE_PRIVATE).edit().putString(PREF_READING_MODE, mode.name).apply()
                        uiState = uiState.copy(
                            readingMode = mode,
                            cropFitted = true,
                            cropCommandSeq = uiState.cropCommandSeq + 1,
                            cropCommandValue = true,
                        )
                        ensurePageLoaded(uiState.pageIndex)
                        ensurePageLoaded(uiState.pageIndex + 1)
                    },
                    onToolStateChange = { uiState = uiState.copy(toolState = it) },
                    onStrokesCommitted = { pageIdx, strokes -> commitStrokes(pageIdx, strokes) },
                    onUndo = { applyUndo() },
                    onRedo = { applyRedo() },
                    onClearCurrentPage = { commitStrokes(uiState.pageIndex, emptyList()) },
                )
            }
        }

        val incomingUri = intent?.data
        if (incomingUri != null && intent.action == Intent.ACTION_VIEW) {
            openPdfUri(incomingUri)
        } else {
            openSampleScore()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) configureImmersiveMode()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val deviceName = event.device?.name.orEmpty()
        val isStylusDevice = deviceName.contains("Pen", ignoreCase = true) ||
            deviceName.contains("Stylus", ignoreCase = true)

        val stylusButton = when {
            event.keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY -> 1
            event.keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY -> 2
            isStylusDevice && (event.scanCode == SCAN_STYLUS_BTN_1 || event.keyCode == KeyEvent.KEYCODE_PAGE_UP || event.keyCode == KeyEvent.KEYCODE_F19) -> 1
            isStylusDevice && (event.scanCode == SCAN_STYLUS_BTN_2 || event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN || event.keyCode == KeyEvent.KEYCODE_F20) -> 2
            else -> 0
        }

        if (stylusButton != 0) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                // On Xiaomi Pad 6, near-screen presses fire both NVTCapacitivePen and Xiaomi Smart Pen Keyboard ~100ms apart.
                val now = SystemClock.uptimeMillis()
                if (stylusButton != lastStylusButtonId || now - lastStylusButtonTimeMs > STYLUS_DEBOUNCE_MS) {
                    lastStylusButtonId = stylusButton
                    lastStylusButtonTimeMs = now
                    val nextTools = if (stylusButton == 1) {
                        uiState.toolState.toggleEraser()
                    } else {
                        uiState.toolState.togglePenHighlighter()
                    }
                    uiState = uiState.copy(toolState = nextTools)
                }
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (uiState.readingMode == ReadingMode.CONTINUOUS) {
                        annotationViewRef?.scrollContinuousByScreenFraction(0.85f)
                    } else {
                        goToPage(uiState.pageIndex + 1)
                    }
                    return true
                }
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (uiState.readingMode == ReadingMode.CONTINUOUS) {
                        annotationViewRef?.scrollContinuousByScreenFraction(-0.85f)
                    } else {
                        goToPage(uiState.pageIndex - 1)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun configureImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun openSampleScore() {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { SampleScoreGenerator.ensureSampleScore(this@MainActivity) }
            runCatching {
                PdfDocumentController.openFile(file, "Partitura de prueba")
            }.onSuccess { opened ->
                attachDocument(opened)
            }.onFailure { err ->
                uiState = uiState.copy(errorMessage = err.message ?: "Error al crear la partitura de prueba")
            }
        }
    }

    private fun openPdfUri(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { PdfDocumentController.openUri(this@MainActivity, uri) }
            }
            result.onSuccess { opened ->
                attachDocument(opened)
            }.onFailure { err ->
                uiState = uiState.copy(errorMessage = err.message ?: "No se pudo abrir el archivo PDF")
            }
        }
    }

    private fun attachDocument(newController: PdfDocumentController) {
        inFlightPages.clear()
        saveJobs.values.forEach { it.cancel() }
        saveJobs.clear()
        history.clear()
        controller?.close()
        controller = newController

        uiState = uiState.copy(
            documentId = newController.documentId,
            title = newController.title,
            pageIndex = 0,
            pageCount = newController.pageCount,
            pageDimensions = newController.pageDimensions,
            renderedPages = emptyMap(),
            strokesByPage = emptyMap(),
            canUndo = false,
            canRedo = false,
            cropFitted = true,
            cropCommandSeq = uiState.cropCommandSeq + 1,
            cropCommandValue = true,
            errorMessage = null,
        )
        ensurePageLoaded(0)
        ensurePageLoaded(1)
    }

    private fun goToPage(target: Int) {
        val doc = controller ?: return
        val clamped = target.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        if (clamped == uiState.pageIndex && uiState.renderedPages[clamped] != null) return
        uiState = uiState.copy(pageIndex = clamped)
        ensurePageLoaded(clamped)
        ensurePageLoaded(clamped + 1)
        ensurePageLoaded(clamped - 1)
    }

    private fun ensurePageLoaded(pageIndex: Int) {
        val doc = controller ?: return
        if (pageIndex !in 0 until doc.pageCount) return
        val hasBitmap = uiState.renderedPages.containsKey(pageIndex)
        val hasStrokes = uiState.strokesByPage.containsKey(pageIndex)
        if (hasBitmap && hasStrokes) return
        if (!inFlightPages.add(pageIndex)) return

        val docId = doc.documentId
        lifecycleScope.launch {
            try {
                val targetWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1200)
                val rendered = if (hasBitmap) uiState.renderedPages[pageIndex] else doc.renderPage(pageIndex, targetWidth)
                val strokes = if (hasStrokes) {
                    uiState.strokesByPage[pageIndex].orEmpty()
                } else {
                    strokeStore.loadPage(docId, pageIndex)
                }

                // Ignore stale results if user opened another document meanwhile.
                if (controller?.documentId != docId) return@launch

                val updatedPages = if (rendered != null) {
                    prunePageCache(uiState.renderedPages + (pageIndex to rendered), uiState.pageIndex)
                } else {
                    uiState.renderedPages
                }
                val updatedStrokes = if (!uiState.strokesByPage.containsKey(pageIndex)) {
                    uiState.strokesByPage + (pageIndex to strokes)
                } else {
                    uiState.strokesByPage
                }
                uiState = uiState.copy(
                    renderedPages = updatedPages,
                    strokesByPage = updatedStrokes,
                )
            } finally {
                inFlightPages.remove(pageIndex)
            }
        }
    }

    private fun prunePageCache(
        pages: Map<Int, com.arcoviewer.app.pdf.RenderedPage>,
        centerPage: Int,
    ): Map<Int, com.arcoviewer.app.pdf.RenderedPage> {
        if (pages.size <= MAX_RESIDENT_BITMAPS) return pages
        return pages.entries
            .sortedBy { kotlin.math.abs(it.key - centerPage) }
            .take(MAX_RESIDENT_BITMAPS)
            .associate { it.key to it.value }
    }

    private fun commitStrokes(pageIndex: Int, newStrokes: List<Stroke>) {
        val previous = uiState.strokesByPage[pageIndex].orEmpty()
        history.record(pageIndex, previous, newStrokes)
        uiState = uiState.copy(
            strokesByPage = uiState.strokesByPage + (pageIndex to newStrokes),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(pageIndex, newStrokes)
    }

    private fun applyUndo() {
        val edit = history.undo() ?: return
        uiState = uiState.copy(
            strokesByPage = uiState.strokesByPage + (edit.pageIndex to edit.before),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(edit.pageIndex, edit.before)
    }

    private fun applyRedo() {
        val edit = history.redo() ?: return
        uiState = uiState.copy(
            strokesByPage = uiState.strokesByPage + (edit.pageIndex to edit.after),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(edit.pageIndex, edit.after)
    }

    private fun persistPage(pageIndex: Int, strokes: List<Stroke>) {
        val doc = controller ?: return
        val docId = doc.documentId
        saveJobs[pageIndex]?.cancel()
        saveJobs[pageIndex] = lifecycleScope.launch {
            strokeStore.savePage(docId, pageIndex, strokes)
        }
    }

    override fun onDestroy() {
        controller?.close()
        controller = null
        super.onDestroy()
    }

    companion object {
        private const val PREF_READING_MODE = "reading_mode"
        private const val MAX_RESIDENT_BITMAPS = 6
        private const val SCAN_STYLUS_BTN_1 = 104
        private const val SCAN_STYLUS_BTN_2 = 109
        private const val STYLUS_DEBOUNCE_MS = 250L
    }
}
