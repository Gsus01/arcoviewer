package com.arcoviewer.app.drive

import com.arcoviewer.app.data.DesktopArcoDatabase
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.pdf.DesktopPdfAnnotationBackend
import com.arcoviewer.app.storage.ArcoStrokeStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

class DesktopDriveAuthAndTokenTest {

    @Test
    fun dpapiTokenStoreEncryptsAndDecryptsOnWindows() {
        val dir = Files.createTempDirectory("arco_token_test").toFile()
        try {
            val tokenFile = File(dir, "drive_token.bin")
            val store = DesktopTokenStore(tokenFile)
            val secret = "1//0g_test_refresh_token_secret_value_12345"

            store.saveRefreshToken(secret)
            assertTrue(tokenFile.exists())

            // On Windows, DPAPI ciphertext must NOT contain the plaintext token.
            if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
                val rawText = String(tokenFile.readBytes(), Charsets.ISO_8859_1)
                assertFalse("Refresh token must be DPAPI-encrypted on Windows", rawText.contains(secret))
            }

            assertEquals(secret, store.loadRefreshToken())

            store.clear()
            assertNull(store.loadRefreshToken())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pkceS256MatchesRfc7636TestVector() {
        // RFC 7636 Appendix B official test vector
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, DesktopDriveAuthManager.computeS256Challenge(verifier))
    }

    @Test
    fun loopbackOAuthExchangesCodeSilentlyRefreshesAndRejectsCsrfState() = runBlocking {
        val dir = Files.createTempDirectory("arco_oauth_test").toFile()
        val mockTokenServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        try {
            var tokenRequests = 0
            mockTokenServer.createContext("/token") { ex ->
                tokenRequests++
                val reqBody = ex.requestBody.bufferedReader(Charsets.UTF_8).readText()
                val respJson = if (reqBody.contains("grant_type=authorization_code")) {
                    """{"access_token":"acc_1","refresh_token":"ref_1","expires_in":3600,"scope":"https://www.googleapis.com/auth/drive https://www.googleapis.com/auth/drive.appdata"}"""
                } else {
                    """{"access_token":"acc_2","expires_in":3600}"""
                }
                val bytes = respJson.toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            mockTokenServer.start()
            val tokenUrl = "http://127.0.0.1:${mockTokenServer.address.port}/token"
            val http = OkHttpClient()

            // Parse standard Google Cloud Console Desktop JSON format
            val auth = DesktopDriveAuthManager(
                configDir = dir,
                tokenEndpoint = tokenUrl,
                browserOpener = { uri -> simulateBrowserCallback(http, uri, tamperState = false) },
            )
            val savedCfg = auth.saveClientConfigFromJson(
                """{"installed":{"client_id":"test-client.apps.googleusercontent.com","client_secret":"test-sec"}}""",
            )
            assertEquals("test-client.apps.googleusercontent.com", savedCfg.clientId)

            // 1. Happy path interactive OAuth -> gets acc_1 & persists encrypted ref_1
            val outcome = auth.authorizeInteractive(timeoutMs = 10_000L)
            assertTrue("Expected Authorized, got $outcome", outcome is DesktopAuthOutcome.Authorized)
            assertEquals("acc_1", (outcome as DesktopAuthOutcome.Authorized).accessToken)
            assertTrue(auth.hasStoredSession())

            // 2. Force silent refresh -> exchanges ref_1 for acc_2 without opening browser
            val refreshed = auth.authorizeSilently(forceRefresh = true)
            assertTrue("Expected refreshed Authorized, got $refreshed", refreshed is DesktopAuthOutcome.Authorized)
            assertEquals("acc_2", (refreshed as DesktopAuthOutcome.Authorized).accessToken)
            assertEquals(2, tokenRequests)

            // 3. CSRF security check: tampered `state` MUST be rejected
            val csrfAuth = DesktopDriveAuthManager(
                configDir = dir,
                tokenEndpoint = tokenUrl,
                browserOpener = { uri -> simulateBrowserCallback(http, uri, tamperState = true) },
            )
            csrfAuth.signOut()
            val rejected = csrfAuth.authorizeInteractive(forceConsent = true, timeoutMs = 10_000L)
            assertTrue("Expected Failed on CSRF state mismatch, got $rejected", rejected is DesktopAuthOutcome.Failed)
        } finally {
            mockTokenServer.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun bundledConfigPrecedenceAndZeroJsonInteractiveAuth() = runBlocking {
        val dir = Files.createTempDirectory("arco_oauth_bundled").toFile()
        val mockServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        try {
            var lastTokenBody = ""
            mockServer.createContext("/token") { ex ->
                lastTokenBody = ex.requestBody.bufferedReader(Charsets.UTF_8).readText()
                val resp = """{"access_token":"acc_bundled","refresh_token":"ref_bundled","expires_in":3600,"scope":"https://www.googleapis.com/auth/drive https://www.googleapis.com/auth/drive.appdata"}"""
                val bytes = resp.toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            mockServer.start()
            val tokenUrl = "http://127.0.0.1:${mockServer.address.port}/token"
            val http = OkHttpClient()

            // 1. Parse bundled properties format
            val parsedProps = DesktopDriveAuthManager.parseBundledProperties(
                Properties().apply {
                    setProperty("client_id", "bundled-cid")
                    setProperty("client_secret", "bundled-sec")
                },
            )
            assertEquals(DesktopOAuthClientConfig("bundled-cid", "bundled-sec"), parsedProps)
            assertNull(DesktopDriveAuthManager.parseBundledProperties(Properties()))

            // 2. Without env, file, or bundled config -> NeedsClientConfig
            val unconfigured = DesktopDriveAuthManager(
                configDir = dir,
                bundledClientConfig = null,
                envProvider = { null },
            )
            assertNull(unconfigured.loadClientConfig())
            assertTrue(unconfigured.authorizeInteractive() is DesktopAuthOutcome.NeedsClientConfig)

            // 3. With bundled config only (no oauth_client.json) -> opens browser OAuth directly
            val bundledAuth = DesktopDriveAuthManager(
                configDir = dir,
                tokenEndpoint = tokenUrl,
                browserOpener = { uri -> simulateBrowserCallback(http, uri, tamperState = false) },
                bundledClientConfig = parsedProps,
                envProvider = { null },
            )
            assertEquals(parsedProps, bundledAuth.loadClientConfig())
            val outcome = bundledAuth.authorizeInteractive(timeoutMs = 10_000L)
            assertTrue("Expected Authorized with bundled config, got $outcome", outcome is DesktopAuthOutcome.Authorized)
            assertTrue(lastTokenBody.contains("client_id=bundled-cid"))
            assertTrue(lastTokenBody.contains("client_secret=bundled-sec"))

            // 4. Local oauth_client.json overrides bundled defaults
            bundledAuth.saveClientConfigFromJson("""{"client_id":"file-cid","client_secret":"file-sec"}""")
            assertEquals(DesktopOAuthClientConfig("file-cid", "file-sec"), bundledAuth.loadClientConfig())

            // 5. Environment variables override local file and bundled defaults
            val envAuth = DesktopDriveAuthManager(
                configDir = dir,
                bundledClientConfig = parsedProps,
                envProvider = { key ->
                    when (key) {
                        "ARCO_GOOGLE_CLIENT_ID" -> "env-cid"
                        "ARCO_GOOGLE_CLIENT_SECRET" -> "env-sec"
                        else -> null
                    }
                },
            )
            assertEquals(DesktopOAuthClientConfig("env-cid", "env-sec"), envAuth.loadClientConfig())
        } finally {
            mockServer.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsAppdataOnlyScopeAndSignsOutOnInvalidGrantWithDescription() = runBlocking {
        val dir = Files.createTempDirectory("arco_oauth_edge").toFile()
        val mockServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        try {
            mockServer.createContext("/token_partial_scope") { ex ->
                // Grants ONLY drive.appdata (which has SCOPE_DRIVE as a prefix!) — must be rejected.
                val resp = """{"access_token":"acc_partial","refresh_token":"ref_p","expires_in":3600,"scope":"https://www.googleapis.com/auth/drive.appdata"}"""
                val bytes = resp.toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            mockServer.createContext("/token_invalid_grant") { ex ->
                val resp = """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}"""
                val bytes = resp.toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(400, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            mockServer.start()
            val port = mockServer.address.port
            val http = OkHttpClient()

            val partialAuth = DesktopDriveAuthManager(
                configDir = dir,
                tokenEndpoint = "http://127.0.0.1:$port/token_partial_scope",
                browserOpener = { uri -> simulateBrowserCallback(http, uri, tamperState = false) },
            )
            partialAuth.saveClientConfigFromJson("""{"client_id":"cid"}""")
            val partialOutcome = partialAuth.authorizeInteractive(forceConsent = true, timeoutMs = 10_000L)
            assertTrue("Expected partial scope rejection, got $partialOutcome", partialOutcome is DesktopAuthOutcome.Failed)
            assertFalse(partialAuth.hasStoredSession())

            // Pre-store a refresh token and verify `invalid_grant` with `error_description` triggers signOut().
            val tokenStore = DesktopTokenStore(File(dir, "drive_token.bin"))
            tokenStore.saveRefreshToken("stale_refresh_token")
            val revokedAuth = DesktopDriveAuthManager(
                configDir = dir,
                tokenStore = tokenStore,
                tokenEndpoint = "http://127.0.0.1:$port/token_invalid_grant",
            )
            assertTrue(revokedAuth.hasStoredSession())
            val revokedOutcome = revokedAuth.authorizeSilently(forceRefresh = true)
            assertTrue(revokedOutcome is DesktopAuthOutcome.Failed)
            assertFalse("invalid_grant must clear stored refresh token", revokedAuth.hasStoredSession())
        } finally {
            mockServer.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun syncSchedulerRetriesMultipleTransientFailuresAndStopsOnPermanentError() = runBlocking {
        val dir = Files.createTempDirectory("arco_sched_test").toFile()
        val db = DesktopArcoDatabase.open(File(dir, "sched.db"))
        val tokenServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val refreshCalls = AtomicInteger(0)
            val thirdAttemptDone = CompletableDeferred<Unit>()
            tokenServer.createContext("/token") { ex ->
                val n = refreshCalls.incrementAndGet()
                // First 2 attempts fail with transient 503 (keeps stored session), 3rd returns 400 invalid_grant (signs out & stops loop).
                val (code, body) = if (n < 3) {
                    503 to """{"error":"temporarily_unavailable"}"""
                } else {
                    thirdAttemptDone.complete(Unit)
                    400 to """{"error":"invalid_grant","error_description":"revoked"}"""
                }
                val bytes = body.toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(code, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            tokenServer.start()

            val tokenStore = DesktopTokenStore(File(dir, "drive_token.bin"))
            tokenStore.saveRefreshToken("rt_retry")
            val auth = DesktopDriveAuthManager(
                configDir = dir,
                tokenStore = tokenStore,
                tokenEndpoint = "http://127.0.0.1:${tokenServer.address.port}/token",
            )
            auth.saveClientConfigFromJson("""{"client_id":"cid"}""")

            val dao = db.driveDao()
            dao.mergeRemoteItems(
                listOf(
                    DriveItemEntity(
                        fileId = "f1",
                        parentId = "p1",
                        rootFolderId = "r1",
                        name = "a.pdf",
                        mimeType = DriveSyncPlanner.MIME_PDF,
                        canEdit = false,
                        md5Checksum = "m1",
                        headRevisionId = null,
                        modifiedTime = null,
                        sizeBytes = 10L,
                        hasPendingSync = true,
                    ),
                ),
            )
            val engine = DriveSyncEngine(
                filesDir = dir,
                cacheRootDir = dir,
                dao = dao,
                strokeStore = ArcoStrokeStore(dir),
                pdfBackend = DesktopPdfAnnotationBackend(),
            )
            val scheduler = DesktopDriveSyncScheduler(
                scope = scope,
                dao = dao,
                auth = auth,
                syncEngine = engine,
                retryDelayMs = 40L,
            )

            scheduler.scheduleUpload(delayMs = 10L)
            // Must survive past 1st retry and execute at least 3 attempts, then stop once session is cleared!
            withTimeout(5_000L) { thirdAttemptDone.await() }
            delay(150L)
            assertEquals(3, refreshCalls.get())
            scheduler.stop()
        } finally {
            scope.cancel()
            tokenServer.stop(0)
            db.close()
            dir.deleteRecursively()
        }
    }

    private fun simulateBrowserCallback(http: OkHttpClient, authUri: URI, tamperState: Boolean) {
        val params = DesktopDriveAuthManager.parseQueryParams(authUri.rawQuery.orEmpty())
        val redirect = params["redirect_uri"] ?: error("Missing redirect_uri")
        val state = if (tamperState) "wrong_csrf_state" else params["state"].orEmpty()
        Thread {
            val req = Request.Builder().url("$redirect?code=fake_auth_code&state=$state").build()
            http.newCall(req).execute().close()
        }.start()
    }
}
