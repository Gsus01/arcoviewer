package com.arcoviewer.app.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalBrowserItem(
    val documentId: String,
    val uri: Uri,
    val name: String,
    val isFolder: Boolean,
    val sizeBytes: Long,
)

/**
 * Fast, dependency-free SAF folder browser using DocumentsContract directly.
 */
object LocalFolderBrowser {

    fun rootDocumentId(treeUri: Uri): String = DocumentsContract.getTreeDocumentId(treeUri)

    fun resolveFolderName(context: Context, treeUri: Uri): String {
        val docId = rootDocumentId(treeUri)
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val queried = runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Carpeta local" }
    }

    suspend fun listChildren(
        context: Context,
        treeUri: Uri,
        parentDocumentId: String,
    ): List<LocalBrowserItem> = withContext(Dispatchers.IO) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val results = mutableListOf<LocalBrowserItem>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            if (idIdx < 0 || nameIdx < 0) return@use
            while (cursor.moveToNext()) {
                val docId = cursor.getString(idIdx) ?: continue
                val name = cursor.getString(nameIdx) ?: continue
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
                val isFolder = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val isPdf = mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)
                if (!isFolder && !isPdf) continue

                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                results.add(
                    LocalBrowserItem(
                        documentId = docId,
                        uri = docUri,
                        name = name,
                        isFolder = isFolder,
                        sizeBytes = size,
                    ),
                )
            }
        }
        results.sortedWith(compareBy<LocalBrowserItem>({ !it.isFolder }, { it.name.lowercase() }))
    }
}
