package com.arcoviewer.app.drive

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

sealed interface DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome
    data class NeedsConsent(val intentSender: IntentSender) : DriveAuthOutcome
    data class Failed(val message: String) : DriveAuthOutcome
}

/**
 * Handles Google Drive OAuth 2.0 via Google Identity Services (AuthorizationClient).
 * No client secret is embedded in the APK; Google verifies package name + signing SHA-1.
 */
class DriveAuthManager(private val context: Context) {

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var tokenAcquiredAtMs: Long = 0L

    fun hasValidCachedToken(): Boolean {
        val token = cachedToken ?: return false
        return token.isNotEmpty() && (System.currentTimeMillis() - tokenAcquiredAtMs) < TOKEN_TTL_MS
    }

    fun clearCachedToken() {
        // Play Services keeps its own copy and would hand out the rejected token again.
        cachedToken?.let { rejected ->
            Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(rejected).build())
        }
        cachedToken = null
        tokenAcquiredAtMs = 0L
    }

    suspend fun authorize(forceRefresh: Boolean = false): DriveAuthOutcome {
        if (!forceRefresh && hasValidCachedToken()) {
            cachedToken?.let { return DriveAuthOutcome.Authorized(it) }
        }

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(REQUIRED_SCOPES)
            .build()

        return suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context)
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val pendingIntent = result.pendingIntent
                    if (result.hasResolution() && pendingIntent != null) {
                        cont.resume(DriveAuthOutcome.NeedsConsent(pendingIntent.intentSender))
                    } else {
                        val granted = result.grantedScopes
                        Log.d("ArcoDrive", "Granted scopes (silent): $granted")
                        val token = result.accessToken
                        if (!granted.contains(SCOPE_DRIVE)) {
                            clearCachedToken()
                            cont.resume(
                                DriveAuthOutcome.Failed(
                                    "Falta marcar la casilla de acceso a Google Drive en la pantalla de permisos de Google.",
                                ),
                            )
                        } else if (!token.isNullOrBlank()) {
                            cacheToken(token)
                            cont.resume(DriveAuthOutcome.Authorized(token))
                        } else {
                            cont.resume(DriveAuthOutcome.Failed("Google no devolvió un token de acceso válido."))
                        }
                    }
                }
                .addOnFailureListener { err ->
                    if (!cont.isActive) return@addOnFailureListener
                    cont.resume(DriveAuthOutcome.Failed(formatAuthError(err)))
                }
        }
    }

    fun parseConsentResult(data: Intent?): Result<String> {
        return runCatching {
            val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            val granted = result.grantedScopes
            Log.d("ArcoDrive", "Granted scopes (consent): $granted")
            if (!granted.contains(SCOPE_DRIVE)) {
                error("No se concedió el permiso de Google Drive. Vuelve a pulsar Conectar y marca la casilla de Google Drive.")
            }
            val token = result.accessToken
            if (token.isNullOrBlank()) {
                error("No se obtuvo token tras el consentimiento.")
            }
            cacheToken(token)
            token
        }.recoverCatching { err ->
            throw IllegalStateException(formatAuthError(err), err)
        }
    }

    private fun cacheToken(token: String) {
        cachedToken = token
        tokenAcquiredAtMs = System.currentTimeMillis()
    }

    private fun formatAuthError(err: Throwable): String {
        val api = err as? ApiException
        return when (api?.statusCode) {
            10 -> "Error de configuración OAuth (código 10): falta registrar com.arcoviewer.app y el SHA-1 en Google Cloud Console."
            16 -> "Autorización cancelada."
            7 -> "Sin conexión a internet para conectar con Google Drive."
            else -> err.message ?: "Error al autorizar Google Drive."
        }
    }

    companion object {
        private const val TOKEN_TTL_MS = 45L * 60L * 1000L // Refresh proactively before 60-min expiry.
        private const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive"
        private const val SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
        private val REQUIRED_SCOPES = listOf(
            Scope(SCOPE_DRIVE),
            Scope(SCOPE_APPDATA),
        )
    }
}
