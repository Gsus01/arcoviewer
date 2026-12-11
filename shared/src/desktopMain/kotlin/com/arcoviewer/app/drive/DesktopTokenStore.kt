package com.arcoviewer.app.drive

import com.arcoviewer.app.storage.AtomicFileIO
import com.arcoviewer.app.util.ArcoLog
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Stores the Desktop OAuth refresh token encrypted at rest:
 * - On Windows (both x64 and ARM64): encrypted per-user with Windows DPAPI via `jna-platform`.
 * - On macOS / Linux: owner-only (`0600`) file permissions in the user's app data directory.
 */
class DesktopTokenStore(
    private val tokenFile: File,
    private val isWindows: Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win"),
) {
    fun saveRefreshToken(refreshToken: String) {
        val plainBytes = refreshToken.toByteArray(Charsets.UTF_8)
        val payload = if (isWindows) {
            ByteArray(1) { PREFIX_DPAPI } + Crypt32Util.cryptProtectData(plainBytes)
        } else {
            ByteArray(1) { PREFIX_POSIX } + plainBytes
        }
        AtomicFileIO.writeBytesAtomic(tokenFile, payload)
        if (!isWindows) {
            try {
                Files.setPosixFilePermissions(tokenFile.toPath(), PosixFilePermissions.fromString("rw-------"))
            } catch (_: Throwable) {
            }
        }
    }

    fun loadRefreshToken(): String? {
        if (!tokenFile.exists() || tokenFile.length() <= 1L) return null
        return runCatching {
            val raw = tokenFile.readBytes()
            if (raw.size <= 1) return@runCatching null
            val prefix = raw[0]
            val body = raw.copyOfRange(1, raw.size)
            val plain = when (prefix) {
                PREFIX_DPAPI -> {
                    if (!isWindows) return@runCatching null
                    Crypt32Util.cryptUnprotectData(body)
                }
                PREFIX_POSIX -> {
                    if (isWindows) return@runCatching null
                    body
                }
                else -> return@runCatching null
            }
            String(plain, Charsets.UTF_8).takeIf { it.isNotBlank() }
        }.onFailure { err ->
            ArcoLog.w("ArcoAuth", "Could not decrypt stored Drive token: ${err.message}")
        }.getOrNull()
    }

    fun clear() {
        if (tokenFile.exists()) {
            tokenFile.delete()
        }
    }

    companion object {
        private const val PREFIX_DPAPI: Byte = 0x01
        private const val PREFIX_POSIX: Byte = 0x02
    }
}
