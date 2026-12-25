package com.arcoviewer.app

import com.arcoviewer.app.data.FavoriteFolderEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolKind
import com.arcoviewer.app.pdf.PagesPerView
import com.arcoviewer.app.pdf.ReadingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

class DesktopAppControllerTest {

    // Like the real UI thread: the controller updates its state without locks.
    private val singleThread get() = Dispatchers.Default.limitedParallelism(1)

    @Test
    fun fullLifecycleOpenAnnotateUndoHalfTurnAndPersistAcrossRestarts() = runBlocking {
        val dataDir = Files.createTempDirectory("arco_ctrl_data").toFile()
        val cacheDir = Files.createTempDirectory("arco_ctrl_cache").toFile()
        val scoresDir = Files.createTempDirectory("arco_ctrl_scores").toFile()
        try {
            val pdf1 = File(scoresDir, "01_Bach.pdf")
            val pdf2 = File(scoresDir, "02_Mozart.pdf")
            createBlankPdf(pdf1, pages = 2)
            createBlankPdf(pdf2, pages = 1)

            val ctrl = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                // 1. Add local folder & navigate into it
                ctrl.addLocalFolder(scoresDir)
                waitUntil { ctrl.libraryState.currentLocalItems.size == 2 }
                assertEquals(listOf("01_Bach.pdf", "02_Mozart.pdf"), ctrl.libraryState.currentLocalItems.map { it.name })

                // 2. Open first score from folder -> builds active program
                ctrl.openLocalItem(ctrl.libraryState.currentLocalItems[0])
                waitUntil { ctrl.activeScreen == DesktopAppScreen.VIEWER && ctrl.renderedPages[0] != null }
                assertEquals(2, ctrl.viewerState.pageCount)
                assertEquals(2, ctrl.viewerState.programEntries.size)

                // 3. Test half-page turn in SINGLE_PAGE mode
                ctrl.setReadingMode(ReadingMode.SINGLE_PAGE)
                ctrl.setHalfPageTurnEnabled(true)
                ctrl.stepSinglePage(+1)
                assertEquals(0, ctrl.viewerState.pageIndex)
                assertTrue(ctrl.viewerState.halfTurnActive)
                ctrl.stepSinglePage(+1)
                assertEquals(1, ctrl.viewerState.pageIndex)
                assertFalse(ctrl.viewerState.halfTurnActive)
                ctrl.stepSinglePage(-1)
                assertEquals(0, ctrl.viewerState.pageIndex)

                // 4. Commit stroke, test undo & redo
                val stroke = ArcoStroke(
                    familyCode = InkToolState.FAMILY_PEN,
                    colorArgb = InkToolState.COLOR_DIRECTOR_RED,
                    size = 4f,
                    points = listOf(ArcoStrokePoint(100f, 150f), ArcoStrokePoint(300f, 180f)),
                )
                ctrl.editPage(0, added = DesktopPageAnnotations(strokes = listOf(stroke)))
                assertTrue(ctrl.viewerStateWithAnnotations().hasCurrentPageAnnotations)
                assertTrue(ctrl.viewerState.canUndo)

                ctrl.applyUndo()
                assertFalse(ctrl.viewerStateWithAnnotations().hasCurrentPageAnnotations)
                assertTrue(ctrl.viewerState.canRedo)

                ctrl.applyRedo()
                assertTrue(ctrl.viewerStateWithAnnotations().hasCurrentPageAnnotations)

                // 5. Step to next score in active program
                ctrl.stepProgramScore(+1)
                waitUntil { ctrl.viewerState.title == "02_Mozart" && ctrl.renderedPages[0] != null }
                assertEquals(1, ctrl.viewerState.pageCount)
            } finally {
                ctrl.close()
            }

            // 6. Restart a fresh controller instance and verify prefs & strokes persisted cleanly!
            val restarted = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                assertEquals(ReadingMode.SINGLE_PAGE, restarted.viewerState.readingMode)
                assertTrue(restarted.viewerState.halfPageTurnEnabled)

                restarted.openSingleLocalPdf(pdf1)
                waitUntil {
                    restarted.activeScreen == DesktopAppScreen.VIEWER &&
                        restarted.strokesByPage[0]?.isNotEmpty() == true
                }
                val loaded = restarted.strokesByPage[0]
                assertNotNull(loaded)
                assertEquals(1, loaded!!.size)
                assertEquals(InkToolState.COLOR_DIRECTOR_RED, loaded[0].colorArgb)
            } finally {
                restarted.close()
            }
        } finally {
            dataDir.deleteRecursively()
            cacheDir.deleteRecursively()
            scoresDir.deleteRecursively()
        }
    }

    @Test
    fun closeOnSingleThreadedUiDispatcherDoesNotDeadlockAndIsIdempotent() = runBlocking {
        val dataDir = Files.createTempDirectory("arco_edt_data").toFile()
        val cacheDir = Files.createTempDirectory("arco_edt_cache").toFile()
        val scoresDir = Files.createTempDirectory("arco_edt_scores").toFile()
        val uiExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-fake-edt") }
        val uiDispatcher = uiExecutor.asCoroutineDispatcher()
        try {
            val pdf = File(scoresDir, "Solo.pdf")
            createBlankPdf(pdf, pages = 1)
            val ctrl = DesktopAppController(dataDir, cacheDir, uiDispatcher = uiDispatcher)
            val docId: String
            withContext(uiDispatcher) {
                ctrl.openSingleLocalPdf(pdf)
            }
            waitUntil { ctrl.activeScreen == DesktopAppScreen.VIEWER && ctrl.renderedPages[0] != null }
            docId = ctrl.viewerState.documentId

            val stroke = ArcoStroke(
                familyCode = InkToolState.FAMILY_PEN,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                size = 3.5f,
                points = listOf(ArcoStrokePoint(40f, 50f), ArcoStrokePoint(200f, 90f)),
            )
            // Simulate Swing EDT: commit annotation and immediately close twice on that exact single thread.
            withTimeout(3_000L) {
                withContext(uiDispatcher) {
                    ctrl.editPage(0, added = DesktopPageAnnotations(strokes = listOf(stroke)))
                    ctrl.close()
                    ctrl.close()
                }
            }

            // Verify stroke was flushed cleanly to disk before teardown.
            val persisted = ctrl.strokeStore.loadPage(docId, 0)
            assertEquals(1, persisted.size)
            assertEquals(InkToolState.COLOR_GRAPHITE, persisted[0].colorArgb)
        } finally {
            uiDispatcher.close()
            uiExecutor.shutdownNow()
            dataDir.deleteRecursively()
            cacheDir.deleteRecursively()
            scoresDir.deleteRecursively()
        }
    }

    @Test
    fun autoRecognizeConvertsSlurStrokeAndUndoRestoresOriginalStroke() = runBlocking {
        val dataDir = Files.createTempDirectory("arco_recog_data").toFile()
        val cacheDir = Files.createTempDirectory("arco_recog_cache").toFile()
        val scoresDir = Files.createTempDirectory("arco_recog_scores").toFile()
        try {
            val pdf = File(scoresDir, "SlurTest.pdf")
            createBlankPdf(pdf, pages = 1)
            val ctrl = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                ctrl.openSingleLocalPdf(pdf)
                waitUntil { ctrl.activeScreen == DesktopAppScreen.VIEWER && ctrl.renderedPages[0] != null }

                // Enabling auto-recognize switches to PEN + mouse-drawing ready.
                assertFalse(ctrl.viewerState.autoRecognizeEnabled)
                ctrl.toggleAutoRecognize()
                assertTrue(ctrl.viewerState.autoRecognizeEnabled)
                assertEquals(InkTool.PEN, ctrl.viewerState.toolState.tool)
                assertTrue(ctrl.viewerState.toolState.allowFingerDrawing)

                // Draw a clear upward-arching slur arc.
                val slurPoints = (0..32).map { i ->
                    val t = i / 32f
                    ArcoStrokePoint(
                        x = 120f + t * 240f,
                        y = 280f - sin(t * PI).toFloat() * 56f,
                    )
                }
                val slurStroke = ArcoStroke(
                    familyCode = InkToolState.FAMILY_PEN,
                    colorArgb = InkToolState.COLOR_GRAPHITE,
                    size = 4f,
                    points = slurPoints,
                )
                ctrl.editPage(0, added = DesktopPageAnnotations(strokes = listOf(slurStroke)))

                // Wait for 750ms grouping timeout + pure-Kotlin CNN recognition.
                waitUntil(timeoutMs = 4_000L) {
                    ctrl.viewerState.symbolsByPage[0].orEmpty().any { it.kind == MusicSymbolKind.SLUR }
                }
                assertTrue(ctrl.strokesByPage[0].orEmpty().isEmpty())

                // Undo restores the raw stroke and removes the recognized slur.
                ctrl.applyUndo()
                assertTrue(ctrl.viewerState.symbolsByPage[0].orEmpty().isEmpty())
                assertEquals(1, ctrl.strokesByPage[0].orEmpty().size)
            } finally {
                ctrl.close()
            }
        } finally {
            dataDir.deleteRecursively()
            cacheDir.deleteRecursively()
            scoresDir.deleteRecursively()
        }
    }

    @Test
    fun programOrderUpdatesSynchronouslyAndToolClickEnablesMouseDrawing() = runBlocking {
        val dataDir = Files.createTempDirectory("arco_prog_data").toFile()
        val cacheDir = Files.createTempDirectory("arco_prog_cache").toFile()
        val scoresDir = Files.createTempDirectory("arco_prog_scores").toFile()
        try {
            val pdf1 = File(scoresDir, "01_Alpha.pdf")
            val pdf2 = File(scoresDir, "02_Beta.pdf")
            createBlankPdf(pdf1, pages = 1)
            createBlankPdf(pdf2, pages = 1)

            val ctrl = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                ctrl.addLocalFolder(scoresDir)
                waitUntil { ctrl.libraryState.currentLocalItems.size == 2 }
                ctrl.openLocalItem(ctrl.libraryState.currentLocalItems[0])
                waitUntil { ctrl.activeScreen == DesktopAppScreen.VIEWER && ctrl.viewerState.title == "01_Alpha" }

                // Clicking any drawing tool on Desktop enables mouse drawing; explicit toggle turns it off.
                assertFalse(ctrl.viewerState.toolState.allowFingerDrawing)
                ctrl.updateToolState(ctrl.viewerState.toolState.withTool(InkTool.PEN))
                assertTrue(ctrl.viewerState.toolState.allowFingerDrawing)
                ctrl.updateToolState(ctrl.viewerState.toolState.copy(allowFingerDrawing = false))
                assertFalse(ctrl.viewerState.toolState.allowFingerDrawing)
                ctrl.updateToolState(ctrl.viewerState.toolState.withTool(InkTool.ERASER))
                assertTrue(ctrl.viewerState.toolState.allowFingerDrawing)

                // Reorder active program synchronously so Beta precedes Alpha.
                val reversedIds = ctrl.viewerState.programEntries.map { it.id }.reversed()
                ctrl.commitActiveProgramOrder(reversedIds)
                assertEquals(listOf("02_Beta", "01_Alpha"), ctrl.viewerState.programEntries.map { it.title })

                // Stepping -1 from Alpha (now index 1) immediately navigates to Beta (index 0).
                ctrl.stepProgramScore(-1)
                waitUntil { ctrl.viewerState.title == "02_Beta" }
            } finally {
                ctrl.close()
            }
        } finally {
            dataDir.deleteRecursively()
            cacheDir.deleteRecursively()
            scoresDir.deleteRecursively()
        }
    }

    @Test
    fun multiPageSpreadRollingHalfTurnPreloadsClearsVisibleAndPersistsPagesPerView() = runBlocking {
        val dataDir = Files.createTempDirectory("arco_mp_data").toFile()
        val cacheDir = Files.createTempDirectory("arco_mp_cache").toFile()
        val scoresDir = Files.createTempDirectory("arco_mp_scores").toFile()
        try {
            val pdf = File(scoresDir, "Sonata.pdf")
            createBlankPdf(pdf, pages = 5)

            val ctrl = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                ctrl.openSingleLocalPdf(pdf)
                waitUntil { ctrl.activeScreen == DesktopAppScreen.VIEWER && ctrl.renderedPages[0] != null }

                ctrl.setReadingMode(ReadingMode.SINGLE_PAGE)
                ctrl.setPagesPerView(PagesPerView.TWO)
                ctrl.setEffectivePagesPerView(2)
                ctrl.setHalfPageTurnEnabled(true)

                // Preloads both visible pages and upcoming spread
                waitUntil { ctrl.renderedPages[0] != null && ctrl.renderedPages[1] != null && ctrl.renderedPages[2] != null }

                // Annotate right-hand page (page 1) and verify clearCurrentPage clears it
                val rightStroke = ArcoStroke(
                    familyCode = InkToolState.FAMILY_PEN,
                    colorArgb = InkToolState.COLOR_DIRECTOR_RED,
                    size = 4f,
                    points = listOf(ArcoStrokePoint(100f, 100f), ArcoStrokePoint(220f, 140f)),
                )
                ctrl.editPage(1, added = DesktopPageAnnotations(strokes = listOf(rightStroke)))
                assertTrue(ctrl.viewerStateWithAnnotations().hasCurrentPageAnnotations)
                ctrl.clearCurrentPage()
                assertFalse(ctrl.viewerStateWithAnnotations().hasCurrentPageAnnotations)

                // Rolling half-turn: [0,1] -> [2,1] (halfTurnStep=1) -> [2,3] (pageIndex=2, halfTurnStep=0)
                ctrl.stepSinglePage(+1)
                assertEquals(0, ctrl.viewerState.pageIndex)
                assertEquals(1, ctrl.viewerState.halfTurnStep)
                assertTrue(ctrl.viewerState.halfTurnActive)

                ctrl.stepSinglePage(+1)
                assertEquals(2, ctrl.viewerState.pageIndex)
                assertEquals(0, ctrl.viewerState.halfTurnStep)
                assertFalse(ctrl.viewerState.halfTurnActive)

                // Stepping back returns cleanly to [0,1]
                ctrl.stepSinglePage(-1)
                assertEquals(0, ctrl.viewerState.pageIndex)
                assertEquals(0, ctrl.viewerState.halfTurnStep)
            } finally {
                ctrl.close()
            }

            // Restart and confirm PagesPerView.TWO persisted
            val restarted = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                assertEquals(PagesPerView.TWO, restarted.viewerState.pagesPerView)
            } finally {
                restarted.close()
            }
        } finally {
            dataDir.deleteRecursively()
            cacheDir.deleteRecursively()
            scoresDir.deleteRecursively()
        }
    }

    @Test
    fun rootLocalAndDriveFoldersCanBeFavoritedOpenedAndCleanedUpOnRemoval() = runBlocking {
        val dataDir = Files.createTempDirectory("arco_root_fav_data").toFile()
        val cacheDir = Files.createTempDirectory("arco_root_fav_cache").toFile()
        val scoresDir = Files.createTempDirectory("arco_root_fav_scores").toFile()
        try {
            createBlankPdf(File(scoresDir, "Concierto.pdf"), pages = 1)

            val ctrl = DesktopAppController(dataDir, cacheDir, uiDispatcher = singleThread)
            try {
                // 1. Root local folder: favorite -> open via favorite -> toggle off -> re-favorite -> remove cleans up
                ctrl.addLocalFolder(scoresDir)
                waitUntil { ctrl.libraryState.localFolders.size == 1 }
                val localRoot = ctrl.libraryState.localFolders.single()

                ctrl.toggleRootLocalFolderFavorite(localRoot)
                val expectedLocalKey = FavoriteFolderEntity.localRootKey(localRoot.treeUri)
                waitUntil { expectedLocalKey in ctrl.libraryState.favoriteKeys }
                val localFav = ctrl.libraryState.favoriteFolders.single { it.key == expectedLocalKey }
                assertFalse(localFav.isDrive)
                assertEquals(localRoot.treeUri, localFav.rootId)
                assertEquals(localRoot.treeUri, localFav.folderId)
                assertEquals("", localFav.parentName)

                ctrl.navigateBreadcrumb(-1)
                waitUntil { ctrl.libraryState.isAtRoot }
                ctrl.openFavoriteFolder(localFav)
                waitUntil { ctrl.libraryState.currentLocalItems.map { it.name } == listOf("Concierto.pdf") }

                ctrl.toggleRootLocalFolderFavorite(localRoot)
                waitUntil { expectedLocalKey !in ctrl.libraryState.favoriteKeys }

                ctrl.toggleRootLocalFolderFavorite(localRoot)
                waitUntil { expectedLocalKey in ctrl.libraryState.favoriteKeys }
                ctrl.removeLocalFolder(localRoot)
                waitUntil { ctrl.libraryState.localFolders.isEmpty() && expectedLocalKey !in ctrl.libraryState.favoriteKeys }

                // 2. Root Drive folder: favorite preserves resourceKey, toggles off, and unpin cleans it up
                val pinnedDrive = PinnedFolderEntity(
                    folderId = "drive_root_1",
                    name = "Orquesta",
                    resourceKey = "rk-123",
                    addedAtMs = 1_000L,
                )
                ctrl.togglePinnedDriveFolderFavorite(pinnedDrive)
                val expectedDriveKey = FavoriteFolderEntity.driveKey(pinnedDrive.folderId)
                waitUntil { expectedDriveKey in ctrl.libraryState.favoriteKeys }
                val driveFav = ctrl.libraryState.favoriteFolders.single { it.key == expectedDriveKey }
                assertTrue(driveFav.isDrive)
                assertEquals(pinnedDrive.folderId, driveFav.folderId)
                assertEquals(pinnedDrive.folderId, driveFav.rootId)
                assertEquals("", driveFav.parentName)
                assertEquals("rk-123", driveFav.resourceKey)

                ctrl.togglePinnedDriveFolderFavorite(pinnedDrive)
                waitUntil { expectedDriveKey !in ctrl.libraryState.favoriteKeys }

                ctrl.togglePinnedDriveFolderFavorite(pinnedDrive)
                waitUntil { expectedDriveKey in ctrl.libraryState.favoriteKeys }
                ctrl.unpinDriveFolder(pinnedDrive)
                waitUntil { expectedDriveKey !in ctrl.libraryState.favoriteKeys }

                // 3. Android SAF root key never collides with subfolder documentId key
                val safTree = "content://com.android.externalstorage.documents/tree/primary%3AScores"
                assertFalse(
                    FavoriteFolderEntity.localRootKey(safTree) ==
                        FavoriteFolderEntity.localKey(safTree, "primary:Scores/Sub"),
                )
            } finally {
                ctrl.close()
            }
        } finally {
            dataDir.deleteRecursively()
            cacheDir.deleteRecursively()
            scoresDir.deleteRecursively()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(20L)
            }
        }
    }

    private fun createBlankPdf(target: File, pages: Int) {
        PDDocument().use { doc ->
            repeat(pages) { doc.addPage(PDPage(PDRectangle.A4)) }
            doc.save(target)
        }
    }
}
