package com.arcoviewer.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import com.arcoviewer.app.ink.UndoRedoHistory
import com.arcoviewer.app.pdf.PdfDocumentController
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
    private var pageLoadJob: Job? = null
    private var saveJob: Job? = null
    private val history = UndoRedoHistory<List<Stroke>>(emptyList())

    private var uiState by mutableStateOf(ScoreViewerUiState())

    private val openPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some document providers do not grant persistable permissions; still readable for this session.
            }
            openPdfUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        strokeStore = StrokeStore(this)

        // Music stand mode: keep screen awake and hide system bars.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        configureImmersiveMode()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ScoreViewerScreen(
                    state = uiState,
                    onOpenPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                    onOpenSampleScore = { openSampleScore() },
                    onPreviousPage = { goToPage(uiState.pageIndex - 1) },
                    onNextPage = { goToPage(uiState.pageIndex + 1) },
                    onToggleToolbar = { uiState = uiState.copy(toolbarVisible = !uiState.toolbarVisible) },
                    onToggleAutoCrop = { uiState = uiState.copy(autoCropEnabled = !uiState.autoCropEnabled) },
                    onToolStateChange = { uiState = uiState.copy(toolState = it) },
                    onStrokesCommitted = { commitStrokes(it) },
                    onUndo = { applyUndo() },
                    onRedo = { applyRedo() },
                    onClearPage = { commitStrokes(emptyList()) },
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Support Bluetooth page-turn pedals (AirTurn, PageFlip, Donner) and volume keys.
        return when (keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                goToPage(uiState.pageIndex + 1)
                true
            }
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_VOLUME_UP -> {
                goToPage(uiState.pageIndex - 1)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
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
        pageLoadJob?.cancel()
        controller?.close()
        controller = newController
        uiState = uiState.copy(
            title = newController.title,
            pageIndex = 0,
            pageCount = newController.pageCount,
            renderedPage = null,
            strokes = emptyList(),
            canUndo = false,
            canRedo = false,
            errorMessage = null,
        )
        loadPage(0)
    }

    private fun goToPage(target: Int) {
        val doc = controller ?: return
        val clamped = target.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        if (clamped == uiState.pageIndex && uiState.renderedPage != null) return
        loadPage(clamped)
    }

    private fun loadPage(pageIndex: Int) {
        val doc = controller ?: return
        pageLoadJob?.cancel()
        pageLoadJob = lifecycleScope.launch {
            val targetWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1200)
            val rendered = doc.renderPage(pageIndex, targetWidth)
            val loadedStrokes = strokeStore.loadPage(doc.documentId, pageIndex)
            history.reset(loadedStrokes)
            uiState = uiState.copy(
                pageIndex = pageIndex,
                renderedPage = rendered,
                strokes = loadedStrokes,
                canUndo = false,
                canRedo = false,
            )

            // Preload adjacent pages in background for instant page turns.
            launch(Dispatchers.IO) {
                if (pageIndex + 1 < doc.pageCount) doc.renderPage(pageIndex + 1, targetWidth)
                if (pageIndex - 1 >= 0) doc.renderPage(pageIndex - 1, targetWidth)
            }
        }
    }

    private fun commitStrokes(strokes: List<Stroke>) {
        history.commit(strokes)
        uiState = uiState.copy(
            strokes = strokes,
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistCurrentPage(strokes)
    }

    private fun applyUndo() {
        val previous = history.undo() ?: return
        uiState = uiState.copy(
            strokes = previous,
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistCurrentPage(previous)
    }

    private fun applyRedo() {
        val next = history.redo() ?: return
        uiState = uiState.copy(
            strokes = next,
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistCurrentPage(next)
    }

    private fun persistCurrentPage(strokes: List<Stroke>) {
        val doc = controller ?: return
        val pageIndex = uiState.pageIndex
        saveJob?.cancel()
        saveJob = lifecycleScope.launch {
            strokeStore.savePage(doc.documentId, pageIndex, strokes)
        }
    }

    override fun onDestroy() {
        controller?.close()
        controller = null
        super.onDestroy()
    }
}
