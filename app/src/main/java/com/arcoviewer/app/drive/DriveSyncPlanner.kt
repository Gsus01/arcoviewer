package com.arcoviewer.app.drive

enum class OfflineStatus {
    NOT_DOWNLOADED,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
}

/**
 * Pure sync decision helpers split out for JVM unit testing.
 */
object DriveSyncPlanner {
    const val MIME_FOLDER = "application/vnd.google-apps.folder"
    const val MIME_PDF = "application/pdf"
    const val MIME_SHORTCUT = "application/vnd.google-apps.shortcut"

    fun offlineStatus(
        localFileExists: Boolean,
        localMd5: String?,
        remoteMd5: String?,
    ): OfflineStatus {
        if (!localFileExists) return OfflineStatus.NOT_DOWNLOADED
        if (remoteMd5 != null && localMd5 != null && localMd5 != remoteMd5) {
            return OfflineStatus.UPDATE_AVAILABLE
        }
        return OfflineStatus.UP_TO_DATE
    }

    fun needsDownload(
        mimeType: String,
        localFileExists: Boolean,
        localMd5: String?,
        remoteMd5: String?,
    ): Boolean {
        if (mimeType != MIME_PDF) return false
        return offlineStatus(localFileExists, localMd5, remoteMd5) != OfflineStatus.UP_TO_DATE
    }
}
