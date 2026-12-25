package com.arcoviewer.app.drive

import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.DesktopArcoDatabase
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolKind
import com.arcoviewer.app.pdf.DesktopPdfAnnotationBackend
import com.arcoviewer.app.pdf.PdfAnnotationBackend
import com.arcoviewer.app.pdf.withLegacyAnnotations
import com.arcoviewer.app.storage.AnnotationWriter
import com.arcoviewer.app.storage.ArcoStrokeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Interceptor
import okhttp3.MultipartReader
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/** Several devices, each with its own disk and database, sharing one in-memory Google Drive. */
class DriveSyncEngineTest {

    private val drive = FakeDrive()
    private val root = Files.createTempDirectory("arco_sync").toFile()
    private val devices = mutableListOf<Device>()

    @After
    fun tearDown() {
        devices.forEach { it.close() }
        root.deleteRecursively()
    }

    @Test
    fun twoDevicesKeepEachOthersInkAndAgreeOnWhatWasErased() = runBlocking {
        drive.put("score", pdf())
        val tablet = device("tablet").apply { open("score") }
        val pc = device("pc").apply { open("score") }

        tablet.draw("score", bow(100f))
        tablet.draw("score", bow(200f))
        pc.draw("score", bow(300f))
        tablet.write("score", addedSymbols = listOf(symbol("s1")))

        assertTrue(tablet.sync("score").uploaded)
        val merged = pc.sync("score")
        assertTrue(merged.uploaded && merged.annotationsChanged && merged.baseChanged)
        assertTrue(tablet.sync("score").annotationsChanged)
        assertEquals(setOf(100f, 200f, 300f), tablet.bows("score"))
        assertEquals(setOf(100f, 200f, 300f), pc.bows("score"))
        assertEquals(listOf("s1"), pc.store.loadPageSymbols("drive_score", 0).map { it.id })
        assertEquals("What other PDF readers show", 4, drive.inkCount("score"))

        // Erased on one device while the other keeps drawing: it must not come back.
        pc.write("score", removed = listOf(bow(200f)))
        tablet.draw("score", bow(400f))
        tablet.sync("score")
        pc.sync("score")
        tablet.sync("score")
        assertEquals(setOf(100f, 300f, 400f), tablet.bows("score"))
        assertEquals(setOf(100f, 300f, 400f), pc.bows("score"))

        // Undoing the erasure brings it back everywhere.
        pc.draw("score", bow(200f))
        pc.sync("score")
        tablet.sync("score")
        assertEquals(setOf(100f, 200f, 300f, 400f), tablet.bows("score"))

        // Once everybody agrees nobody uploads again.
        assertFalse(pc.sync("score").uploaded)
        assertFalse(tablet.sync("score").uploaded)
    }

    @Test
    fun strokesWhoseUploadWasForgottenByAnOlderVersionReachDrive() = runBlocking {
        drive.put("score", pdf())
        val tablet = device("tablet").apply { open("score") }
        // State left by the old bug: ink on disk, no pending flag. The migration blanks the known md5.
        tablet.store.savePage("drive_score", 0, listOf(bow(100f)))
        tablet.dao.updateLocalCache("score", tablet.engine.localCacheFile("score").path, md5 = "", syncedAtMs = 0L)

        assertTrue(tablet.sync("score").uploaded)
        assertEquals(1, drive.inkCount("score"))
    }

    @Test
    fun inkThatIsOnlyInAnnotationsIsRedrawnOnThePageOnce() = runBlocking {
        val tablet = device("tablet")
        tablet.store.savePage("drive_score", 0, listOf(bow(100f)))
        val state = tablet.store.encodeBundle(tablet.store.loadDocument("drive_score"))
        drive.put("score", withLegacyAnnotations(pdf(), listOf(bow(100f)), state = state))
        tablet.open("score")

        assertTrue(tablet.sync("score").uploaded)
        assertEquals(0, drive.annotationCount("score"))
        assertEquals(1, drive.inkCount("score"))
        assertEquals(setOf(100f), tablet.bows("score"))
        assertFalse(tablet.sync("score").uploaded)
        assertFalse(device("pc").apply { open("score") }.sync("score").uploaded)

        // A symbol nobody can redraw stays as it is, without uploading it over and over.
        drive.put("unknown", withLegacyAnnotations(pdf(), emptyList(), listOf(symbol("s1"))))
        tablet.open("unknown")
        assertFalse(tablet.sync("unknown").uploaded)
        tablet.draw("unknown", bow(100f))
        tablet.sync("unknown")
        assertEquals(1, drive.annotationCount("unknown"))
        assertFalse(device("other").apply { open("unknown") }.sync("unknown").uploaded)
    }

    @Test
    fun failedAndOvertakenUploadsStayPendingUntilDriveHasEverything() = runBlocking {
        drive.put("score", pdf())
        val tablet = device("tablet").apply { open("score") }
        tablet.draw("score", bow(100f))

        drive.offline = true
        val failed = tablet.engine.syncItem("token", "score") as SyncItemResult.Failed
        assertTrue(failed.isTransientNetwork)
        assertTrue(tablet.isPending("score"))
        drive.offline = false

        // Drawn while the upload is on its way.
        drive.onUpload = { drive.onUpload = {}; runBlocking { tablet.draw("score", bow(200f)) } }
        assertTrue(tablet.sync("score").uploaded)
        assertTrue(tablet.isPending("score"))
        tablet.sync("score")
        assertFalse(tablet.isPending("score"))
        assertEquals(2, drive.inkCount("score"))

        // The upload fails after somebody else's ink has come down: an open viewer still hears about it.
        val pc = device("pc").apply { open("score") }
        pc.draw("score", bow(300f))
        pc.sync("score")
        tablet.draw("score", bow(400f))
        drive.failingUploads += "score"
        val heard = async(start = CoroutineStart.UNDISPATCHED) { tablet.engine.results.take(2).toList().map { it.second } }
        tablet.engine.syncItem("token", "score")
        val (pulled, failure) = withTimeout(5_000) { heard.await() }
        assertTrue((pulled as SyncItemResult.Synced).annotationsChanged)
        assertTrue(failure is SyncItemResult.Failed)
        assertTrue(tablet.isPending("score"))
    }

    @Test
    fun changeInDriveWhileTheUploadIsBeingPreparedIsMergedNotOverwritten() = runBlocking {
        drive.put("score", pdf())
        val tablet = device("tablet").apply { open("score") }
        val pc = device("pc").apply { open("score") }
        tablet.draw("score", bow(100f))
        pc.draw("score", bow(200f))

        var metadataReads = 0
        drive.onMetadata = {
            if (++metadataReads == 2) {
                drive.onMetadata = {}
                runBlocking { pc.sync("score") }
            }
        }
        tablet.sync("score")
        assertEquals(setOf(100f, 200f), tablet.bows("score"))
        assertEquals(2, drive.inkCount("score"))
    }

    @Test
    fun annotationsFromOlderVersionsAreRecognisedInsteadOfDuplicatedOrLost() = runBlocking {
        val clean = pdf()
        drive.put("score", clean)
        val tablet = device("tablet").apply { open("score") }
        tablet.draw("score", bow(100f))
        drive.put("score", withLegacyAnnotations(clean, listOf(bow(100f), bow(200f)), listOf(symbol("s1"))))

        // 100 is this device's own stroke; 200 and the symbol were only in Drive.
        tablet.sync("score")
        assertEquals(setOf(100f, 200f), tablet.bows("score"))
        assertEquals("Two strokes", 2, drive.inkCount("score"))
        assertEquals("A symbol nobody can redraw", 1, drive.annotationCount("score"))
        val pc = device("pc").apply { open("score") }
        assertEquals(setOf(100f, 200f), pc.bows("score"))
        assertFalse("Must not bounce between devices", pc.sync("score").uploaded)

        // A device still running the old version adds its own annotations and leaves the page as it is.
        drive.put("score", withLegacyAnnotations(drive.bytes("score"), listOf(bow(100f))))
        assertTrue(pc.sync("score").uploaded)
        assertEquals(2, drive.inkCount("score"))
        assertEquals(setOf(100f, 200f), pc.bows("score"))
        assertEquals(setOf(100f, 200f), device("new").apply { open("score") }.bows("score"))
    }

    @Test
    fun annotationsAnOlderVersionWroteTwiceAreLeftOnlyOnceAndCanBeErased() = runBlocking {
        drive.put("score", pdf())
        val tablet = device("tablet").apply { open("score") }
        tablet.write("score", added = listOf(bow(100f)), addedSymbols = listOf(symbol("s1")))
        val once = withLegacyAnnotations(pdf(), listOf(bow(100f)), listOf(symbol("s1")))
        drive.put("score", withLegacyAnnotations(once, listOf(bow(100f)), listOf(symbol("s1"))))
        assertEquals(4, drive.annotationCount("score"))

        tablet.sync("score")
        assertEquals(setOf(100f), tablet.bows("score"))
        assertEquals(listOf("s1"), tablet.store.loadPageSymbols("drive_score", 0).map { it.id })
        assertEquals(2, drive.inkCount("score"))

        tablet.writer.submit("drive_score", 0, emptyList(), emptyList(), listOf(symbol("s1")), emptyList(), {}, { throw it })
        tablet.writer.awaitIdle()
        tablet.sync("score")
        assertEquals("Only the stroke", 1, drive.inkCount("score"))
    }

    @Test
    fun readOnlyAndProtectedScoresAreBackedUpPrivatelyAndMergedOnOtherDevices() = runBlocking {
        drive.put("readonly", pdf(), canEdit = false)
        drive.put("protected", pdf(protect = true))
        val tablet = device("tablet")
        val pc = device("pc")
        for (id in listOf("readonly", "protected")) {
            val original = drive.bytes(id)
            tablet.open(id)
            tablet.draw(id, bow(100f))
            val result = tablet.sync(id)
            assertTrue("$id $result", result.isPrivateBackup && result.uploaded)
            assertFalse(tablet.isPending(id))

            pc.open(id)
            pc.draw(id, bow(200f))
            pc.sync(id)
            assertEquals(setOf(100f, 200f), pc.bows(id))
            assertTrue("The PDF itself stays untouched", original.contentEquals(drive.bytes(id)))
        }
    }

    @Test
    fun folderSyncNeverForgetsPendingInkAndReportsFailures() = runBlocking {
        drive.put("a", pdf())
        drive.put("b", pdf())
        val tablet = device("tablet")
        suspend fun syncFolder() = tablet.repository.syncFolderTreeOffline("token", "folder", "folder") {}

        assertEquals(2, syncFolder().downloaded)
        tablet.draw("a", bow(100f))
        tablet.draw("b", bow(100f))
        tablet.repository.refreshFolder("token", "folder", "folder")
        assertTrue(tablet.isPending("a"))

        // "a" leaves the folder and "b" cannot be written: one arrives anyway, the other is reported.
        drive.moveOut("a")
        drive.failingUploads += "b"
        val summary = syncFolder()
        assertEquals(1, summary.uploaded)
        assertEquals(listOf("b.pdf"), summary.failedNames)
        assertEquals(1, drive.inkCount("a"))
        assertTrue(tablet.isPending("b"))
        assertEquals(listOf("b"), tablet.dao.getItemsInFolder("folder").map { it.fileId })
    }

    private fun device(name: String) = Device(File(root, name).apply { mkdirs() }, drive).also(devices::add)

    private fun bow(x: Float) = ArcoStroke(
        colorArgb = 0xFFD32F2F.toInt(),
        points = (0..20).map { ArcoStrokePoint(x + it * 0.7f, 150f + it * 1.3f, 0.6f, it * 8L) },
    )

    private fun symbol(id: String) =
        MusicSymbolAnnotation(id, MusicSymbolKind.DOWN_BOW, 600f, 300f, 40f, 44f, 0xFF1A1A1A.toInt())

    private fun pdf(protect: Boolean = false): ByteArray = PDDocument().use { doc ->
        doc.addPage(PDPage())
        if (protect) doc.protect(StandardProtectionPolicy("owner", "", AccessPermission().apply { setCanModify(false) }))
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

}

private class Device(dir: File, drive: FakeDrive) {
    private val db = DesktopArcoDatabase.open(File(dir, "test.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val dao = db.driveDao()
    val store = ArcoStrokeStore(dir)
    private val api = DriveApiClient(OkHttpClient.Builder().addInterceptor(drive).build())
    val engine = DriveSyncEngine(dir, File(dir, "cache"), dao, store, DesktopPdfAnnotationBackend(), api)
    val repository = DriveRepository(dao, engine, api)
    val writer = AnnotationWriter(store, dao, scope)

    suspend fun open(id: String) {
        val item = DriveItemEntity(id, "folder", "folder", "$id.pdf", DriveSyncPlanner.MIME_PDF, true, null, null, null, 0L)
        dao.mergeRemoteItems(listOf(item))
        repository.ensureFileDownloaded("token", dao.getItem(id)!!)
    }

    suspend fun draw(id: String, stroke: ArcoStroke) = write(id, added = listOf(stroke))

    suspend fun write(
        id: String,
        removed: List<ArcoStroke> = emptyList(),
        added: List<ArcoStroke> = emptyList(),
        addedSymbols: List<MusicSymbolAnnotation> = emptyList(),
    ) {
        writer.submit("drive_$id", 0, removed, added, emptyList(), addedSymbols, onSaved = {}, onFailed = { throw it })
        writer.awaitIdle()
    }

    suspend fun sync(id: String): SyncItemResult.Synced = when (val result = engine.syncItem("token", id)) {
        is SyncItemResult.Synced -> result
        else -> throw AssertionError("Not synced: $result")
    }

    suspend fun isPending(id: String): Boolean = dao.getItem(id)!!.hasPendingSync

    /** Where each stroke starts, which is what tells them apart in these tests. */
    suspend fun bows(id: String): Set<Float> {
        val starts = store.loadPage("drive_$id", 0).map { Math.round(it.points.first().x).toFloat() }
        assertEquals("Duplicated strokes: $starts", starts.size, starts.toSet().size)
        return starts.toSet()
    }

    fun close() {
        scope.cancel()
        db.close()
    }
}

private class FakeDrive : Interceptor {
    private class Entry(val name: String, var bytes: ByteArray, val canEdit: Boolean = true, var inFolder: Boolean = true)

    private val files = LinkedHashMap<String, Entry>()
    private val appData = LinkedHashMap<String, Entry>()
    val failingUploads = mutableSetOf<String>()
    var offline = false
    var onUpload: () -> Unit = {}
    var onMetadata: () -> Unit = {}

    fun put(id: String, bytes: ByteArray, canEdit: Boolean = true) {
        files[id] = Entry("$id.pdf", bytes, canEdit)
    }

    fun bytes(id: String): ByteArray = files.getValue(id).bytes

    fun moveOut(id: String) {
        files.getValue(id).inFolder = false
    }

    fun annotationCount(id: String): Int = Loader.loadPDF(bytes(id)).use { doc ->
        doc.getPage(0).annotations.count { it.annotationName.orEmpty().startsWith("arcoviewer_") }
    }

    /** Strokes and symbols drawn on the page, which is what any PDF reader shows. */
    fun inkCount(id: String): Int = Loader.loadPDF(bytes(id)).use { doc ->
        val resources = doc.getPage(0).resources
        resources.xObjectNames.map { resources.getXObject(it).cosObject }
            .filter { it.getBoolean(COSName.getPDFName(PdfAnnotationBackend.PAGE_INK_KEY), false) }
            .sumOf { form -> form.createInputStream().bufferedReader().readLines().count { it == "Q" } }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        if (offline) throw IOException("offline")
        val request = chain.request()
        val url = request.url
        val id = url.pathSegments.last().takeIf { it != "files" }
        val isUpload = "upload" in url.pathSegments

        fun answer(code: Int, body: ByteArray) = Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody()).build()

        fun json(value: JsonObject) = answer(200, value.toString().toByteArray())

        fun metadata(fileId: String, entry: Entry) = buildJsonObject {
            put("id", fileId)
            put("name", entry.name)
            put("mimeType", DriveSyncPlanner.MIME_PDF)
            put("md5Checksum", MessageDigest.getInstance("MD5").digest(entry.bytes).joinToString("") { "%02x".format(it) })
            putJsonObject("capabilities") { put("canEdit", entry.canEdit) }
        }

        return when {
            isUpload && id != null -> {
                if (id in failingUploads) return answer(403, """{"error":{"message":"No"}}""".toByteArray())
                val entry = files[id] ?: appData.getValue(id)
                entry.bytes = Buffer().also { request.body!!.writeTo(it) }.readByteArray()
                onUpload()
                json(metadata(id, entry))
            }
            isUpload -> {
                val body = request.body!!
                MultipartReader(Buffer().also(body::writeTo), body.contentType()!!.parameter("boundary")!!).use { parts ->
                    val meta = parts.nextPart()!!.body.readUtf8()
                    val name = Regex("\"name\":\"([^\"]+)\"").find(meta)!!.groupValues[1]
                    val newId = "app_${appData.size}"
                    appData[newId] = Entry(name, parts.nextPart()!!.body.readByteArray())
                    json(buildJsonObject { put("id", newId) })
                }
            }
            id != null && url.queryParameter("alt") == "media" ->
                answer(200, (files[id] ?: appData.getValue(id)).bytes)
            id != null -> {
                onMetadata()
                json(metadata(id, files.getValue(id)))
            }
            url.queryParameter("spaces") == "appDataFolder" -> {
                val matches = appData.filterValues { url.queryParameter("q")!!.contains("'${it.name}'") }.keys
                json(buildJsonObject { putJsonArray("files") { matches.forEach { add(buildJsonObject { put("id", JsonPrimitive(it)) }) } } })
            }
            else -> json(
                buildJsonObject {
                    putJsonArray("files") { files.filterValues { it.inFolder }.forEach { (key, entry) -> add(metadata(key, entry)) } }
                },
            )
        }
    }
}
