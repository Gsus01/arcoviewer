package com.arcoviewer.app.drive

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class DriveApiException(
    val httpCode: Int,
    override val message: String,
) : IOException(message)

@Serializable
data class DriveFileDto(
    val id: String,
    val name: String,
    val mimeType: String,
    val md5Checksum: String? = null,
    val headRevisionId: String? = null,
    val modifiedTime: String? = null,
    val size: String? = null,
    val capabilities: DriveCapabilitiesDto? = null,
    val shortcutDetails: DriveShortcutDetailsDto? = null,
) {
    val canEdit: Boolean get() = capabilities?.canEdit == true
    val sizeBytes: Long get() = size?.toLongOrNull() ?: 0L
}

@Serializable
data class DriveCapabilitiesDto(
    val canEdit: Boolean = false,
)

@Serializable
data class DriveShortcutDetailsDto(
    val targetId: String? = null,
    val targetMimeType: String? = null,
)

@Serializable
private data class DriveFileListResponse(
    val nextPageToken: String? = null,
    val files: List<DriveFileDto> = emptyList(),
)

/**
 * Lightweight Google Drive REST API v3 client using OkHttp + kotlinx.serialization.
 */
class DriveApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getFileMetadata(
        accessToken: String,
        fileId: String,
        resourceKey: String? = null,
    ): DriveFileDto = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()

        val req = buildRequest(url.toString(), accessToken, fileId, resourceKey)
        executeJson(req) { body -> json.decodeFromString<DriveFileDto>(body) }
    }

    suspend fun listFolderChildren(
        accessToken: String,
        folderId: String,
        resourceKey: String? = null,
    ): List<DriveFileDto> = withContext(Dispatchers.IO) {
        val rawItems = mutableListOf<DriveFileDto>()
        var pageToken: String? = null

        val query = "'$folderId' in parents and trashed = false and " +
            "(mimeType = '${DriveSyncPlanner.MIME_FOLDER}' or " +
            "mimeType = '${DriveSyncPlanner.MIME_PDF}' or " +
            "mimeType = '${DriveSyncPlanner.MIME_SHORTCUT}')"

        do {
            val urlBuilder = "$BASE_URL/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "nextPageToken,files($FILE_FIELDS)")
                .addQueryParameter("pageSize", "200")
                .addQueryParameter("supportsAllDrives", "true")
                .addQueryParameter("includeItemsFromAllDrives", "true")
            if (pageToken != null) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }

            val req = buildRequest(urlBuilder.build().toString(), accessToken, folderId, resourceKey)
            val page = executeJson(req) { body -> json.decodeFromString<DriveFileListResponse>(body) }
            rawItems.addAll(page.files)
            pageToken = page.nextPageToken
        } while (!pageToken.isNullOrBlank())

        // Resolve Drive shortcuts pointing to folders or PDFs so orchestra shared shortcuts work seamlessly.
        val resolved = ArrayList<DriveFileDto>(rawItems.size)
        for (item in rawItems) {
            if (item.mimeType != DriveSyncPlanner.MIME_SHORTCUT) {
                resolved.add(item)
                continue
            }
            val targetId = item.shortcutDetails?.targetId ?: continue
            val targetMime = item.shortcutDetails.targetMimeType
            if (targetMime != DriveSyncPlanner.MIME_FOLDER && targetMime != DriveSyncPlanner.MIME_PDF) continue
            runCatching { getFileMetadata(accessToken, targetId) }
                .onSuccess { targetMeta ->
                    resolved.add(targetMeta.copy(name = item.name))
                }
        }
        resolved
    }

    suspend fun downloadFile(
        accessToken: String,
        fileId: String,
        destination: File,
        resourceKey: String? = null,
    ) = withContext(Dispatchers.IO) {
        destination.parentFile?.mkdirs()
        val url = "$BASE_URL/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media")
            .addQueryParameter("supportsAllDrives", "true")
            .build()

        val req = buildRequest(url.toString(), accessToken, fileId, resourceKey)
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        try {
            httpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    throw DriveApiException(response.code, parseErrorMessage(response.code, response.body.string()))
                }
                response.body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                }
            }
            if (destination.exists()) destination.delete()
            if (!tmp.renameTo(destination)) {
                throw IOException("No se pudo guardar el archivo descargado en caché.")
            }
        } catch (t: Throwable) {
            if (tmp.exists()) tmp.delete()
            throw t
        }
    }

    private fun buildRequest(
        url: String,
        accessToken: String,
        fileId: String,
        resourceKey: String?,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
        if (!resourceKey.isNullOrBlank()) {
            builder.header("X-Goog-Drive-Resource-Keys", "$fileId/$resourceKey")
        }
        return builder.build()
    }

    private fun <T> executeJson(request: Request, parser: (String) -> T): T {
        httpClient.newCall(request).execute().use { response ->
            val bodyText = response.body.string()
            if (!response.isSuccessful) {
                throw DriveApiException(response.code, parseErrorMessage(response.code, bodyText))
            }
            return parser(bodyText)
        }
    }

    private fun parseErrorMessage(code: Int, body: String?): String {
        Log.e("ArcoDrive", "Drive HTTP $code body: ${body?.take(600)}")
        return when (code) {
            401 -> "Sesión de Google Drive caducada. Pulsa Drive para renovarla."
            403 -> when {
                body?.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true) == true ||
                    body?.contains("insufficientPermissions", ignoreCase = true) == true ->
                    "Falta permiso de Google Drive (casilla sin marcar en el login). Pulsa Drive para reconectar y marca todas las casillas."
                body?.contains("accessNotConfigured", ignoreCase = true) == true ||
                    body?.contains("SERVICE_DISABLED", ignoreCase = true) == true ->
                    "Google Drive API no está habilitada en tu proyecto de Google Cloud."
                else -> "Error 403 de Google Drive: ${extractGoogleReason(body) ?: "sin permisos para esta carpeta/archivo."}"
            }
            404 -> "No se encontró la carpeta o archivo (verifica que la cuenta conectada tenga acceso)."
            else -> "Error de Google Drive (HTTP $code)${if (!body.isNullOrBlank()) ": ${body.take(160)}" else ""}"
        }
    }

    private fun extractGoogleReason(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val match = Regex(""""message"\s*:\s*"([^"]+)"""").find(body)
        return match?.groupValues?.getOrNull(1)
    }

    companion object {
        private const val BASE_URL = "https://www.googleapis.com/drive/v3"
        private const val FILE_FIELDS =
            "id,name,mimeType,md5Checksum,headRevisionId,modifiedTime,size,capabilities(canEdit),shortcutDetails(targetId,targetMimeType)"
    }
}
