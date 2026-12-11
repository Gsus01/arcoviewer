package com.arcoviewer.app.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Resolves OS-conventional writable directories for ArcoViewer on Windows, macOS, and Linux.
 */
object DesktopAppDirs {
    fun dataDir(): File {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val home = System.getProperty("user.home").orEmpty()
        val base = when {
            os.contains("win") -> {
                val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                if (localAppData != null) File(localAppData, "ArcoViewer") else File(home, "AppData/Local/ArcoViewer")
            }
            os.contains("mac") -> File(home, "Library/Application Support/ArcoViewer")
            else -> {
                val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                if (xdg != null) File(xdg, "ArcoViewer") else File(home, ".local/share/ArcoViewer")
            }
        }
        return base.apply { mkdirs() }
    }

    fun cacheDir(): File = File(dataDir(), "cache").apply { mkdirs() }
}

/**
 * Native filesystem folder/PDF browser mirroring Android's `LocalFolderBrowser`.
 */
object DesktopLocalFolderBrowser {
    fun resolveFolderName(folder: File): String =
        folder.name.takeIf { it.isNotBlank() } ?: folder.absolutePath

    suspend fun listChildren(folder: File): List<LocalBrowserItem> = withContext(Dispatchers.IO) {
        if (!folder.exists() || !folder.isDirectory) return@withContext emptyList()
        val entries = folder.listFiles() ?: return@withContext emptyList()
        entries
            .filter { entry ->
                !entry.isHidden && (entry.isDirectory || (entry.isFile && entry.name.endsWith(".pdf", ignoreCase = true)))
            }
            .map { entry ->
                LocalBrowserItem(
                    documentId = entry.absolutePath,
                    pathOrUri = entry.absolutePath,
                    name = entry.name,
                    isFolder = entry.isDirectory,
                    sizeBytes = if (entry.isFile) entry.length() else 0L,
                )
            }
            .sortedWith(compareBy<LocalBrowserItem>({ !it.isFolder }, { it.name.lowercase() }))
    }
}
