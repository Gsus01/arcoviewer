package com.arcoviewer.app.storage

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopLocalFolderBrowserTest {

    @Test
    fun listsFoldersFirstThenPdfsCaseInsensitivelyAndIgnoresOtherFiles() = runBlocking {
        val root = Files.createTempDirectory("arco_local_test").toFile()
        try {
            File(root, "ZetaFolder").mkdir()
            File(root, "alphaFolder").mkdir()
            File(root, "beethoven.pdf").writeBytes(byteArrayOf(1, 2, 3))
            File(root, "Albeniz.PDF").writeBytes(byteArrayOf(1, 2))
            File(root, "notes.txt").writeText("ignore me")

            val items = DesktopLocalFolderBrowser.listChildren(root)
            assertEquals(
                listOf("alphaFolder", "ZetaFolder", "Albeniz.PDF", "beethoven.pdf"),
                items.map { it.name },
            )
            assertTrue(items[0].isFolder && items[1].isFolder)
            assertTrue(!items[2].isFolder && !items[3].isFolder)
            assertEquals(3L, items[3].sizeBytes)

            assertTrue(DesktopLocalFolderBrowser.listChildren(File(root, "missing")).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
