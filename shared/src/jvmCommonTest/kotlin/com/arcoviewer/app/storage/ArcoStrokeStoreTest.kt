package com.arcoviewer.app.storage

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files

class ArcoStrokeStoreTest {

    @Test
    fun v2SaveOverwriteAndMultiPageBundleRoundTripPreservesStrokesAndSymbols() = runTest {
        val dirA = Files.createTempDirectory("arco_store_a").toFile()
        val dirB = Files.createTempDirectory("arco_store_b").toFile()
        try {
            val storeA = ArcoStrokeStore(dirA)
            val storeB = ArcoStrokeStore(dirB)

            // Reading a non-existent doc must not create empty directories on disk.
            assertTrue(storeA.loadPage("unannotated", 0).isEmpty())
            assertFalse(File(dirA, "annotations/unannotated").exists())

            val penStroke = ArcoStroke(
                familyCode = InkToolState.FAMILY_PEN,
                colorArgb = InkToolState.COLOR_DIRECTOR_RED,
                size = 4.5f,
                epsilon = 0.25f,
                points = listOf(
                    ArcoStrokePoint(100f, 200f, 0.4f, 0L),
                    ArcoStrokePoint(120f, 210f, 0.7f, 12L),
                    ArcoStrokePoint(150f, 230f, 0.6f, 25L),
                ),
            )
            val hiStroke = ArcoStroke(
                familyCode = InkToolState.FAMILY_HIGHLIGHTER,
                colorArgb = InkToolState.COLOR_HIGHLIGHT_YELLOW,
                size = 24f,
                epsilon = 0.25f,
                points = listOf(
                    ArcoStrokePoint(300f, 400f, 0.5f, 0L),
                    ArcoStrokePoint(600f, 400f, 0.5f, 20L),
                ),
            )
            val sym = MusicSymbolAnnotation(
                id = "s1",
                kind = MusicSymbolKind.DOWN_BOW,
                centerX = 500f,
                centerY = 300f,
                width = 40f,
                height = 45f,
                colorArgb = InkToolState.COLOR_GRAPHITE,
            )

            // Save page 0, then overwrite page 0 cleanly, plus save page 3.
            storeA.savePage("doc1", 0, listOf(penStroke))
            storeA.savePage("doc1", 0, listOf(penStroke, hiStroke))
            storeA.savePage("doc1", 3, listOf(penStroke))
            storeA.savePageSymbols("doc1", 0, listOf(sym))

            assertEquals(listOf(penStroke, hiStroke), storeA.loadPage("doc1", 0))
            assertEquals(listOf(penStroke), storeA.loadPage("doc1", 3))

            // Bundle exported from device A must import cleanly onto device B (Android <-> Desktop).
            val bundle = storeA.encodeBundle(storeA.loadDocument("doc1"))
            val outcome = storeB.mergeDocument("doc1", storeB.decodeBundle(bundle)!!)
            assertEquals(MergeOutcome(localChanged = true, remoteBehind = false), outcome)
            assertEquals(listOf(penStroke, hiStroke), storeB.loadPage("doc1", 0))
            assertEquals(listOf(penStroke), storeB.loadPage("doc1", 3))
            assertEquals(listOf(sym), storeB.loadPageSymbols("doc1", 0))

            // Clearing strokes removes files cleanly.
            storeA.savePage("doc1", 0, emptyList())
            storeA.savePage("doc1", 3, emptyList())
            storeA.savePageSymbols("doc1", 0, emptyList())
            assertEquals(DocumentAnnotations(), storeA.loadDocument("doc1"))
        } finally {
            dirA.deleteRecursively()
            dirB.deleteRecursively()
        }
    }

    @Test
    fun legacyV1BundleIsRefusedOnDesktopAndUpgradedOnAndroid() = runTest {
        val desktopDir = Files.createTempDirectory("arco_desk_v1").toFile()
        val androidDir = Files.createTempDirectory("arco_and_v1").toFile()
        try {
            val v1PageBytes = buildLegacyV1PageBytes()
            val v1Bundle = buildBundleBytes(ArcoStrokeStore.BUNDLE_VERSION_V1, listOf(2 to v1PageBytes))

            // Desktop (no legacy v1 decoder) must refuse the bundle instead of reading it as empty.
            val desktopStore = ArcoStrokeStore(desktopDir, legacyV1Decoder = null)
            assertNull(desktopStore.decodeBundle(v1Bundle))

            // Android (with legacy v1 decoder) imports and immediately upgrades to portable v2 on disk!
            val androidStore = ArcoStrokeStore(androidDir) { family, color, size, eps, bytes ->
                assertEquals(4, bytes.size)
                ArcoStroke(
                    familyCode = family,
                    colorArgb = color,
                    size = size,
                    epsilon = eps,
                    points = listOf(ArcoStrokePoint(10f, 20f, 0.5f, 0L), ArcoStrokePoint(30f, 40f, 0.5f, 10L)),
                )
            }
            val upgradedBundle = androidStore.encodeBundle(androidStore.decodeBundle(v1Bundle)!!)

            // Now Desktop CAN import the upgraded v2 bundle cleanly!
            val imported = desktopStore.decodeBundle(upgradedBundle)!!.strokes.getValue(2)
            assertEquals(1, imported.size)
            assertEquals(InkToolState.COLOR_COBALT, imported[0].colorArgb)
        } finally {
            desktopDir.deleteRecursively()
            androidDir.deleteRecursively()
        }
    }

    @Test
    fun corruptOrInvalidBundlesAreRejectedAndBadFloatsDropped() = runTest {
        val dir = Files.createTempDirectory("arco_corrupt").toFile()
        try {
            val store = ArcoStrokeStore(dir)

            // Truncated bundle where page 0 is valid but page 1 claims 9_000_000 bytes -> must not be read as a shorter score.
            val validPage = store.encodePageV2(
                listOf(ArcoStroke(points = listOf(ArcoStrokePoint(1f, 2f)))),
            )
            val badBundle = ByteArrayOutputStream().apply {
                DataOutputStream(this).use { out ->
                    out.writeInt(ArcoStrokeStore.BUNDLE_MAGIC)
                    out.writeInt(ArcoStrokeStore.BUNDLE_VERSION_V2)
                    out.writeInt(2)
                    out.writeInt(0)
                    out.writeInt(validPage.size)
                    out.write(validPage)
                    out.writeInt(1)
                    out.writeInt(9_000_000) // bogus oversized length
                }
            }.toByteArray()
            assertNull(store.decodeBundle(badBundle))

            // Negative page index rejected.
            val negPageBundle = buildBundleBytes(ArcoStrokeStore.BUNDLE_VERSION_V2, listOf(-1 to validPage))
            assertNull(store.decodeBundle(negPageBundle))

            // A bundle from a future version must be left alone, not treated as damaged and replaced.
            assertThrows(NewerAnnotationFormatException::class.java) { store.decodeBundle(buildBundleBytes(99, emptyList())) }

            // Non-finite / non-positive v2 stroke values are filtered out safely.
            val badStroke = ArcoStroke(size = -2f, points = listOf(ArcoStrokePoint(Float.NaN, 10f)))
            val goodStroke = ArcoStroke(size = 3f, points = listOf(ArcoStrokePoint(10f, 20f, Float.NaN, -5L)))
            val decoded = store.decodePageBytes(store.encodePageV2(listOf(badStroke, goodStroke)))
            assertEquals(1, decoded.size)
            assertEquals(0.5f, decoded[0].points[0].pressure, 1e-4f)
            assertEquals(0L, decoded[0].points[0].elapsedTimeMillis)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unreadablePageIsKeptAsideInsteadOfOverwritten() = runTest {
        val dir = Files.createTempDirectory("arco_quarantine").toFile()
        try {
            val store = ArcoStrokeStore(dir)
            val stroke = ArcoStroke(points = listOf(ArcoStrokePoint(1f, 2f)))
            store.savePage("doc", 0, listOf(stroke))
            val page = dir.walk().single { it.isFile }
            page.writeText("damaged")

            store.applyEdit("doc", 0, addedStrokes = listOf(stroke))
            assertEquals(listOf(stroke), store.loadPage("doc", 0))
            assertEquals("damaged", dir.walk().single { it.isFile && it.name != page.name }.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun editsTouchOnlyTheirOwnStrokesAndMergesConvergeInAnyOrder() = runTest {
        val dir = Files.createTempDirectory("arco_merge").toFile()
        try {
            val store = ArcoStrokeStore(dir)
            fun stroke(x: Float) = ArcoStroke(points = listOf(ArcoStrokePoint(x, 1f), ArcoStrokePoint(x + 9f, 5f)))
            store.applyEdit("a", 0, addedStrokes = listOf(stroke(1f), stroke(2f)))
            store.mergeDocument("b", store.loadDocument("a"))
            // "a" erases and redraws, "b" only erases something else and adds.
            store.applyEdit("a", 0, removedStrokes = listOf(stroke(1f)))
            store.applyEdit("a", 0, addedStrokes = listOf(stroke(1f)))
            store.applyEdit("b", 0, removedStrokes = listOf(stroke(2f)), addedStrokes = listOf(stroke(3f)))

            val a = store.loadDocument("a")
            val b = store.loadDocument("b")
            val expected = setOf(stroke(1f), stroke(3f))
            assertEquals(expected, a.mergedWith(b).strokes.getValue(0).toSet())
            assertEquals(expected, b.mergedWith(a).strokes.getValue(0).toSet())
            assertEquals(a.mergedWith(b).versions(), b.mergedWith(a).versions())
            assertEquals(a.mergedWith(b), a.mergedWith(b).mergedWith(b))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun eraserSegmentIntersectionAndSimplifyPointsHandleEdgeCases() {
        val stroke = ArcoStroke(
            size = 4f,
            points = listOf(
                ArcoStrokePoint(100f, 100f),
                ArcoStrokePoint(200f, 100f),
            ),
        )
        // Crossing perpendicularly
        assertTrue(stroke.intersectsEraserSegment(150f, 80f, 150f, 120f, eraserRadius = 5f))
        // Collinear overlapping
        assertTrue(stroke.intersectsEraserSegment(120f, 100f, 180f, 100f, eraserRadius = 1f))
        // Zero-length eraser tap right on stroke
        assertTrue(stroke.intersectsEraserSegment(150f, 100f, 150f, 100f, eraserRadius = 2f))
        // Near miss outside radius + half stroke size
        assertFalse(stroke.intersectsEraserSegment(150f, 120f, 150f, 140f, eraserRadius = 5f))

        // Single-point dot stroke
        val dot = ArcoStroke(size = 4f, points = listOf(ArcoStrokePoint(50f, 50f)))
        assertTrue(dot.intersectsEraserSegment(45f, 52f, 55f, 52f, eraserRadius = 4f))
        assertFalse(dot.intersectsEraserSegment(80f, 80f, 90f, 90f, eraserRadius = 4f))

        // simplifyPoints keeps first/last and removes densely clustered intermediates
        val raw = listOf(
            ArcoStrokePoint(0f, 0f),
            ArcoStrokePoint(0.1f, 0.1f),
            ArcoStrokePoint(0.2f, 0.1f),
            ArcoStrokePoint(10f, 0f),
            ArcoStrokePoint(10.1f, 0.1f),
        )
        val simplified = ArcoStroke.simplifyPoints(raw, minDist = 1.0f)
        assertEquals(listOf(raw.first(), raw[3], raw.last()), simplified)
    }

    private fun buildLegacyV1PageBytes(): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).use { out ->
            out.writeInt(ArcoStrokeStore.MAGIC)
            out.writeInt(ArcoStrokeStore.FORMAT_VERSION_V1)
            out.writeInt(1)
            out.writeInt(InkToolState.FAMILY_PEN)
            out.writeInt(InkToolState.COLOR_COBALT)
            out.writeFloat(3.5f)
            out.writeFloat(0.25f)
            val payload = byteArrayOf(1, 2, 3, 4)
            out.writeInt(payload.size)
            out.write(payload)
        }
    }.toByteArray()

    private fun buildBundleBytes(version: Int, pages: List<Pair<Int, ByteArray>>): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).use { out ->
            out.writeInt(ArcoStrokeStore.BUNDLE_MAGIC)
            out.writeInt(version)
            out.writeInt(pages.size)
            for ((idx, bytes) in pages) {
                out.writeInt(idx)
                out.writeInt(bytes.size)
                out.write(bytes)
            }
            if (version >= ArcoStrokeStore.BUNDLE_VERSION_V2) {
                out.writeInt(0)
            }
        }
    }.toByteArray()
}
