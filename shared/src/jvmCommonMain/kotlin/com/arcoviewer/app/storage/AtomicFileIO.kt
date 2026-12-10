package com.arcoviewer.app.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Crash-safe atomic file replacement helper that never deletes [target] before the new content
 * is completely written, and uses a unique temp file per write to prevent concurrent collisions.
 */
object AtomicFileIO {

    fun createSiblingTempFile(target: File): File {
        val parent = target.parentFile ?: File(".")
        if (!parent.exists()) parent.mkdirs()
        val prefix = target.name.take(32).padEnd(3, '_')
        return File.createTempFile("$prefix.", ".tmp", parent)
    }

    fun replaceTarget(tempFile: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            try {
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (t: Throwable) {
            tempFile.delete()
            if (t is IOException) throw t
            throw IOException("Failed to replace ${target.name}", t)
        }
    }

    fun writeBytesAtomic(target: File, bytes: ByteArray) {
        val tmp = createSiblingTempFile(target)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            replaceTarget(tmp, target)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }
}
