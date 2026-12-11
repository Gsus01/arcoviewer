package com.arcoviewer.app.drive

import com.arcoviewer.app.storage.AtomicFileIO
import com.arcoviewer.app.util.ArcoLog
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.awt.Desktop
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Serializable
data class DesktopOAuthClientConfig(
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String = "",
)

@Serializable
private data class GoogleInstalledWrapper(
    val installed: DesktopOAuthClientConfig? = null,
    @SerialName("client_id") val clientId: String? = null,
    @SerialName("client_secret") val clientSecret: String? = null,
)

@Serializable
private data class OAuthTokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long = 3600L,
    val scope: String? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)

sealed interface DesktopAuthOutcome {
    data class Authorized(val accessToken: String) : DesktopAuthOutcome
    data class NeedsClientConfig(val configPath: File) : DesktopAuthOutcome
    data class Failed(val message: String) : DesktopAuthOutcome
}

/**
 * Handles Google Drive OAuth 2.0 on Desktop (RFC 8252 loopback `127.0.0.1` + PKCE S256 + CSRF state)
 * with DPAPI-encrypted refresh token persistence.
 */
class DesktopDriveAuthManager(
    private val configDir: File,
    private val tokenStore: DesktopTokenStore = DesktopTokenStore(File(configDir, "drive_token.bin")),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val authEndpoint: String = GOOGLE_AUTH_ENDPOINT,
    private val tokenEndpoint: String = GOOGLE_TOKEN_ENDPOINT,
    private val browserOpener: (URI) -> Unit = ::openSystemBrowser,
    private val bundledClientConfig: DesktopOAuthClientConfig? = loadBundledClientConfig(),
    private val envProvider: (String) -> String? = System::getenv,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshMutex = Mutex()

    @Volatile
    private var cachedAccessToken: String? = null

    @Volatile
    private var accessTokenExpiresAtMs: Long = 0L

    val clientConfigFile: File = File(configDir, "oauth_client.json")

    fun hasValidCachedToken(): Boolean {
        val tok = cachedAccessToken ?: return false
        return tok.isNotBlank() && System.currentTimeMillis() < (accessTokenExpiresAtMs - EXPIRY_SKEW_MS)
    }

    fun hasStoredSession(): Boolean = !tokenStore.loadRefreshToken().isNullOrBlank()

    fun loadClientConfig(): DesktopOAuthClientConfig? {
        val envId = envProvider("ARCO_GOOGLE_CLIENT_ID")?.trim()
        if (!envId.isNullOrBlank()) {
            val envSecret = envProvider("ARCO_GOOGLE_CLIENT_SECRET")?.trim().orEmpty()
            return DesktopOAuthClientConfig(envId, envSecret)
        }
        if (clientConfigFile.exists() && clientConfigFile.length() > 0L) {
            parseClientConfigJson(clientConfigFile.readText(Charsets.UTF_8))?.let { return it }
        }
        return bundledClientConfig?.takeIf { it.clientId.isNotBlank() }
    }

    fun saveClientConfigFromJson(rawJson: String): DesktopOAuthClientConfig {
        val parsed = parseClientConfigJson(rawJson)
            ?: throw IllegalArgumentException(
                "JSON OAuth no válido. Usa el archivo `client_secret_*.json` (tipo Desktop app) descargado de Google Cloud Console.",
            )
        AtomicFileIO.writeBytesAtomic(
            clientConfigFile,
            json.encodeToString(parsed).toByteArray(Charsets.UTF_8),
        )
        return parsed
    }

    fun parseClientConfigJson(rawJson: String): DesktopOAuthClientConfig? = runCatching {
        val wrapper = json.decodeFromString<GoogleInstalledWrapper>(rawJson)
        val cfg = wrapper.installed ?: wrapper.clientId?.let {
            DesktopOAuthClientConfig(it, wrapper.clientSecret.orEmpty())
        }
        cfg?.takeIf { it.clientId.isNotBlank() }
    }.getOrNull()

    fun clearCachedToken() {
        cachedAccessToken = null
        accessTokenExpiresAtMs = 0L
    }

    fun signOut() {
        clearCachedToken()
        tokenStore.clear()
    }

    /**
     * Attempts silent authorization using cached access token or stored encrypted refresh token.
     * Does NOT open a browser window; returns [DesktopAuthOutcome.Failed] if interactive login is needed.
     */
    suspend fun authorizeSilently(forceRefresh: Boolean = false): DesktopAuthOutcome {
        if (!forceRefresh && hasValidCachedToken()) {
            cachedAccessToken?.let { return DesktopAuthOutcome.Authorized(it) }
        }
        return refreshMutex.withLock {
            if (!forceRefresh && hasValidCachedToken()) {
                cachedAccessToken?.let { return@withLock DesktopAuthOutcome.Authorized(it) }
            }
            val config = loadClientConfig() ?: return@withLock DesktopAuthOutcome.NeedsClientConfig(clientConfigFile)
            val refreshToken = tokenStore.loadRefreshToken()
                ?: return@withLock DesktopAuthOutcome.Failed("No hay sesión iniciada en Google Drive.")
            exchangeRefreshToken(config, refreshToken)
        }
    }

    /**
     * Full authorization: tries silent token refresh first, and falls back to interactive
     * browser OAuth 2.0 loopback flow (`http://127.0.0.1:<ephemeralPort>/callback`) with PKCE S256.
     */
    suspend fun authorizeInteractive(
        forceConsent: Boolean = false,
        timeoutMs: Long = 180_000L,
        onAuthUrlReady: ((String) -> Unit)? = null,
    ): DesktopAuthOutcome {
        if (!forceConsent) {
            val silent = authorizeSilently()
            if (silent is DesktopAuthOutcome.Authorized || silent is DesktopAuthOutcome.NeedsClientConfig) {
                return silent
            }
        }
        val config = loadClientConfig() ?: return DesktopAuthOutcome.NeedsClientConfig(clientConfigFile)
        return runLoopbackOAuth(config, timeoutMs, onAuthUrlReady)
    }

    internal suspend fun runLoopbackOAuth(
        config: DesktopOAuthClientConfig,
        timeoutMs: Long = 180_000L,
        onAuthUrlReady: ((String) -> Unit)? = null,
    ): DesktopAuthOutcome = withContext(Dispatchers.IO) {
        val codeVerifier = generateCodeVerifier()
        val codeChallenge = computeS256Challenge(codeVerifier)
        val expectedState = generateRandomUrlSafe(24)

        val callbackResult = CompletableDeferred<Result<String>>()
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "ArcoOAuthLoopback").apply { isDaemon = true }
        }
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor

        try {
            val port = server.address.port
            val redirectUri = "http://127.0.0.1:$port/callback"

            server.createContext("/callback") { exchange ->
                val params = parseQueryParams(exchange.requestURI.rawQuery.orEmpty())
                val error = params["error"]
                val state = params["state"]
                val code = params["code"]

                val (status, html) = when {
                    !error.isNullOrBlank() -> {
                        callbackResult.complete(Result.failure(IllegalStateException("Autorización cancelada o rechazada ($error).")))
                        400 to buildHtmlPage("Autorización cancelada", "Puedes cerrar esta pestaña y volver a ArcoViewer.")
                    }
                    !stateMatches(state, expectedState) -> {
                        callbackResult.complete(Result.failure(SecurityException("Parámetro state OAuth no coincide.")))
                        400 to buildHtmlPage("Error de seguridad", "La respuesta OAuth no es válida. Vuelve a intentarlo desde ArcoViewer.")
                    }
                    code.isNullOrBlank() -> {
                        callbackResult.complete(Result.failure(IllegalStateException("Google no devolvió código de autorización.")))
                        400 to buildHtmlPage("Error de autorización", "No se recibió el código de autorización.")
                    }
                    else -> {
                        callbackResult.complete(Result.success(code))
                        200 to buildHtmlPage("Conectado a Google Drive", "Listo. Ya puedes cerrar esta pestaña y volver a ArcoViewer.")
                    }
                }

                val bytes = html.toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }

            server.start()

            val authUrl = authEndpoint.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", config.clientId)
                .addQueryParameter("redirect_uri", redirectUri)
                .addQueryParameter("response_type", "code")
                .addQueryParameter("scope", "$SCOPE_DRIVE $SCOPE_APPDATA")
                .addQueryParameter("code_challenge", codeChallenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("state", expectedState)
                .addQueryParameter("access_type", "offline")
                .addQueryParameter("prompt", "consent")
                .build()
                .toString()

            onAuthUrlReady?.invoke(authUrl)
            runCatching { browserOpener(URI(authUrl)) }.onFailure { err ->
                ArcoLog.w("ArcoAuth", "Could not auto-open browser: ${err.message}")
            }

            val codeResult = withTimeout(timeoutMs) { callbackResult.await() }
            val code = codeResult.getOrElse { err ->
                return@withContext DesktopAuthOutcome.Failed(err.message ?: "Autorización OAuth cancelada.")
            }

            exchangeAuthorizationCode(config, code, redirectUri, codeVerifier)
        } catch (_: TimeoutCancellationException) {
            DesktopAuthOutcome.Failed("Tiempo de espera agotado al conectar con Google Drive.")
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            DesktopAuthOutcome.Failed(err.message ?: "Error al conectar con Google Drive.")
        } finally {
            server.stop(1)
            executor.shutdownNow()
        }
    }

    private suspend fun exchangeAuthorizationCode(
        config: DesktopOAuthClientConfig,
        code: String,
        redirectUri: String,
        codeVerifier: String,
    ): DesktopAuthOutcome = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", config.clientId)
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", codeVerifier)
            .apply {
                if (config.clientSecret.isNotBlank()) add("client_secret", config.clientSecret)
            }
            .build()

        val result = executeTokenRequest(form, requireDriveScope = true)
        result.outcome
    }

    private suspend fun exchangeRefreshToken(
        config: DesktopOAuthClientConfig,
        refreshToken: String,
    ): DesktopAuthOutcome = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", config.clientId)
            .add("refresh_token", refreshToken)
            .apply {
                if (config.clientSecret.isNotBlank()) add("client_secret", config.clientSecret)
            }
            .build()

        val result = executeTokenRequest(form, requireDriveScope = false)
        if (result.errorCode.equals("invalid_grant", ignoreCase = true)) {
            signOut()
        }
        result.outcome
    }

    private data class TokenExchangeResult(
        val outcome: DesktopAuthOutcome,
        val errorCode: String? = null,
    )

    private fun executeTokenRequest(form: FormBody, requireDriveScope: Boolean): TokenExchangeResult {
        val req = Request.Builder()
            .url(tokenEndpoint)
            .post(form)
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body.string()
                val parsed = runCatching { json.decodeFromString<OAuthTokenResponse>(body) }.getOrNull()
                if (!resp.isSuccessful || !parsed?.error.isNullOrBlank()) {
                    val detail = parsed?.errorDescription ?: parsed?.error ?: "HTTP ${resp.code}"
                    return@use TokenExchangeResult(
                        outcome = DesktopAuthOutcome.Failed("Error OAuth de Google Drive: $detail"),
                        errorCode = parsed?.error,
                    )
                }
                val token = parsed?.accessToken
                if (token.isNullOrBlank()) {
                    return@use TokenExchangeResult(
                        DesktopAuthOutcome.Failed("Google no devolvió un token de acceso válido."),
                    )
                }
                if (requireDriveScope && parsed.scope != null) {
                    val grantedScopes = parsed.scope.split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
                    if (SCOPE_DRIVE !in grantedScopes || SCOPE_APPDATA !in grantedScopes) {
                        return@use TokenExchangeResult(
                            DesktopAuthOutcome.Failed(
                                "Falta marcar todos los permisos de Google Drive en la pantalla de consentimiento.",
                            ),
                        )
                    }
                }
                cachedAccessToken = token
                accessTokenExpiresAtMs = System.currentTimeMillis() + (parsed.expiresIn.coerceAtLeast(60L) * 1000L)
                parsed.refreshToken?.takeIf { it.isNotBlank() }?.let { rt ->
                    tokenStore.saveRefreshToken(rt)
                }
                TokenExchangeResult(DesktopAuthOutcome.Authorized(token))
            }
        }.getOrElse { err ->
            TokenExchangeResult(DesktopAuthOutcome.Failed(err.message ?: "Error de red al autenticar con Google Drive."))
        }
    }

    companion object {
        private const val GOOGLE_AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive"
        private const val SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
        private const val EXPIRY_SKEW_MS = 5L * 60L * 1000L
        private const val BUNDLED_OAUTH_RESOURCE = "arco_desktop_oauth.properties"

        private val secureRandom = SecureRandom()

        internal fun parseBundledProperties(props: Properties): DesktopOAuthClientConfig? {
            val clientId = props.getProperty("client_id")?.trim().orEmpty()
            if (clientId.isBlank()) return null
            val clientSecret = props.getProperty("client_secret")?.trim().orEmpty()
            return DesktopOAuthClientConfig(clientId, clientSecret)
        }

        internal fun loadBundledClientConfig(): DesktopOAuthClientConfig? = runCatching {
            val stream = DesktopDriveAuthManager::class.java.classLoader
                ?.getResourceAsStream(BUNDLED_OAUTH_RESOURCE)
                ?: return null
            stream.use { input ->
                Properties().apply { load(input.reader(Charsets.UTF_8)) }
            }.let(::parseBundledProperties)
        }.getOrNull()

        fun generateCodeVerifier(): String = generateRandomUrlSafe(64)

        fun computeS256Challenge(codeVerifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        internal fun generateRandomUrlSafe(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            secureRandom.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        internal fun stateMatches(received: String?, expected: String): Boolean {
            if (received == null) return false
            return MessageDigest.isEqual(
                received.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8),
            )
        }

        internal fun parseQueryParams(rawQuery: String): Map<String, String> {
            if (rawQuery.isBlank()) return emptyMap()
            val out = mutableMapOf<String, String>()
            for (pair in rawQuery.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val key = runCatching { URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8) }.getOrNull() ?: continue
                val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8) }.getOrNull() ?: continue
                out[key] = value
            }
            return out
        }

        private fun openSystemBrowser(uri: URI) {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(uri)
            }
        }

        private fun buildHtmlPage(title: String, body: String): String =
            """<!DOCTYPE html><html><head><meta charset="utf-8"><title>$title</title>
            |<style>body{font-family:system-ui,sans-serif;background:#121316;color:#f1f3f5;display:flex;align-items:center;justify-content:center;height:100vh;margin:0}
            |.card{background:#1c1e24;padding:32px;border-radius:14px;max-width:420px;text-align:center;box-shadow:0 8px 30px rgba(0,0,0,.4)}
            |h2{margin:0 0 12px;color:#e8c574}p{margin:0;color:#c2c7d0;line-height:1.5}</style></head>
            |<body><div class="card"><h2>$title</h2><p>$body</p></div></body></html>""".trimMargin()
    }
}
