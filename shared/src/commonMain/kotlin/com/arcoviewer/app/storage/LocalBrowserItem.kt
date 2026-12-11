package com.arcoviewer.app.storage

/**
 * Platform-neutral local folder/PDF entry shared by Android SAF (`content://...`)
 * and Desktop filesystem (`C:\...` / `/...`).
 */
data class LocalBrowserItem(
    val documentId: String,
    val pathOrUri: String,
    val name: String,
    val isFolder: Boolean,
    val sizeBytes: Long,
)
