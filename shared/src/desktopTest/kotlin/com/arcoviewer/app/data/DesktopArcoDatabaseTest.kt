package com.arcoviewer.app.data

import androidx.sqlite.SQLiteException
import androidx.sqlite.execSQL
import com.arcoviewer.app.drive.DriveSyncPlanner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager

class DesktopArcoDatabaseTest {

    @Test
    fun crudLiveFlowInvalidationAndDeletesWorkOnNativeSqliteJdbc() = runBlocking {
        val dir = Files.createTempDirectory("arco_db_test").toFile()
        val dbFile = File(dir, "arcoviewer.db")
        val db = DesktopArcoDatabase.open(dbFile)
        try {
            val dao = db.driveDao()

            // Live reactive Flow invalidation: wait until the collector receives initial empty list,
            // then mutate and confirm Room's InvalidationTracker emits the updated list.
            val firstEmitted = CompletableDeferred<Unit>()
            val emissions = async(Dispatchers.IO) {
                withTimeout(5_000) {
                    dao.observePinnedFolders()
                        .onEach { if (!firstEmitted.isCompleted) firstEmitted.complete(Unit) }
                        .take(2)
                        .toList()
                }
            }
            withTimeout(5_000) { firstEmitted.await() }
            dao.upsertPinnedFolder(
                PinnedFolderEntity(
                    folderId = "folder_1",
                    name = "Orquesta",
                    resourceKey = "rk123",
                    addedAtMs = 1000L,
                ),
            )
            val collected = emissions.await()
            assertEquals(0, collected[0].size)
            assertEquals(listOf("Orquesta"), collected[1].map { it.name })

            // Drive items: folders first, then PDFs sorted case-insensitively
            dao.upsertItems(
                listOf(
                    DriveItemEntity(
                        fileId = "pdf_b",
                        parentId = "folder_1",
                        rootFolderId = "folder_1",
                        name = "beethoven.pdf",
                        mimeType = DriveSyncPlanner.MIME_PDF,
                        canEdit = true,
                        md5Checksum = "md5_1",
                        headRevisionId = "rev_1",
                        modifiedTime = "2026-01-01T00:00:00Z",
                        sizeBytes = 2048L,
                    ),
                    DriveItemEntity(
                        fileId = "sub_1",
                        parentId = "folder_1",
                        rootFolderId = "folder_1",
                        name = "Violines",
                        mimeType = DriveSyncPlanner.MIME_FOLDER,
                        canEdit = false,
                        md5Checksum = null,
                        headRevisionId = null,
                        modifiedTime = null,
                        sizeBytes = 0L,
                    ),
                    DriveItemEntity(
                        fileId = "pdf_a",
                        parentId = "folder_1",
                        rootFolderId = "folder_1",
                        name = "Albeniz.pdf",
                        mimeType = DriveSyncPlanner.MIME_PDF,
                        canEdit = false,
                        md5Checksum = "md5_2",
                        headRevisionId = null,
                        modifiedTime = null,
                        sizeBytes = 1024L,
                    ),
                ),
            )

            val ordered = dao.observeItemsInFolder("folder_1").first()
            assertEquals(listOf("sub_1", "pdf_a", "pdf_b"), ordered.map { it.fileId })

            // Local cache update
            dao.updateLocalCache("pdf_a", "/tmp/pdf_a.pdf", "md5_2", 4000L)
            assertEquals("/tmp/pdf_a.pdf", dao.getItem("pdf_a")?.localPath)

            // Dynamic IN clause deleteRemovedItemsInFolder
            dao.deleteRemovedItemsInFolder("folder_1", listOf("sub_1", "pdf_b"))
            assertEquals(listOf("sub_1", "pdf_b"), dao.observeItemsInFolder("folder_1").first().map { it.fileId })

            // Pending sync & upload update
            dao.markPendingSync("pdf_b", pending = true, error = "Sin conexión")
            val pending = dao.getPendingSyncItems()
            assertEquals(listOf("pdf_b"), pending.map { it.fileId })
            assertEquals("Sin conexión", pending[0].lastSyncError)

            dao.updateAfterUpload(
                fileId = "pdf_b",
                md5Checksum = "md5_new",
                headRevisionId = "rev_2",
                modifiedTime = "2026-02-01T00:00:00Z",
                sizeBytes = 3000L,
                syncedAtMs = 5000L,
                hasPendingSync = false,
            )
            val updated = dao.getItem("pdf_b")
            assertNotNull(updated)
            assertEquals("md5_new", updated!!.localMd5)
            assertFalse(updated.hasPendingSync)
            assertNull(updated.lastSyncError)

            // Local folders, favorites & score order
            dao.upsertLocalFolder(LocalFolderEntity("C:/Scores", "Scores", 2000L))
            assertEquals(1, dao.observeLocalFolders().first().size)

            dao.upsertFavoriteFolder(
                FavoriteFolderEntity(
                    key = "drive:folder_1",
                    isDrive = true,
                    folderId = "folder_1",
                    rootId = "folder_1",
                    name = "Orquesta",
                    parentName = "Drive",
                    addedAtMs = 3000L,
                ),
            )
            assertEquals(1, dao.observeFavoriteFolders().first().size)
            dao.deleteDriveFavoritesByRoot("folder_1")
            assertTrue(dao.observeFavoriteFolders().first().isEmpty())

            dao.upsertFolderScoreOrder(FolderScoreOrderEntity("drive:folder_1", """["pdf_b","pdf_a"]"""))
            assertEquals("""["pdf_b","pdf_a"]""", dao.getFolderScoreOrder("drive:folder_1")?.orderedIdsJson)
        } finally {
            db.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun driverTracksNestedSavepointRollbacksAndTranslatesSqlExceptions() {
        val driver = JdbcSQLiteDriver()
        val conn = driver.open(":memory:")
        try {
            conn.execSQL("CREATE TABLE t (id INTEGER PRIMARY KEY)")
            assertFalse(conn.inTransaction())

            conn.execSQL("BEGIN IMMEDIATE TRANSACTION")
            assertTrue(conn.inTransaction())

            conn.execSQL("INSERT INTO t VALUES (1)")
            conn.execSQL("SAVEPOINT 'sp1'")
            assertTrue(conn.inTransaction())

            conn.execSQL("INSERT INTO t VALUES (2)")
            // Nested rollback to savepoint must keep outer transaction active!
            conn.execSQL("ROLLBACK TRANSACTION TO SAVEPOINT 'sp1'")
            assertTrue("Outer transaction must remain active after ROLLBACK TO SAVEPOINT", conn.inTransaction())

            conn.execSQL("RELEASE SAVEPOINT 'sp1'")
            assertTrue(conn.inTransaction())

            conn.execSQL("COMMIT")
            assertFalse(conn.inTransaction())

            // Verify only row 1 survived.
            conn.prepare("SELECT COUNT(*) FROM t").use { st ->
                assertTrue(st.step())
                assertEquals(1L, st.getLong(0))
            }

            // Bad SQL must throw androidx.sqlite.SQLiteException, not raw java.sql.SQLException.
            try {
                conn.execSQL("SELECT * FROM nonexistent_table")
                fail("Expected androidx.sqlite.SQLiteException")
            } catch (e: SQLiteException) {
                assertTrue(e.message.orEmpty().isNotBlank())
            }
        } finally {
            conn.close()
        }
    }

    @Test
    fun migratesLegacyV1SchemaToV4Cleanly() = runBlocking {
        val dir = Files.createTempDirectory("arco_mig_test").toFile()
        val dbFile = File(dir, "legacy_v1.db")

        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    "CREATE TABLE `pinned_folders` (" +
                        "`folderId` TEXT NOT NULL, `name` TEXT NOT NULL, `resourceKey` TEXT, " +
                        "`addedAtMs` INTEGER NOT NULL, `lastSyncedAtMs` INTEGER NOT NULL, PRIMARY KEY(`folderId`))",
                )
                st.execute(
                    "CREATE TABLE `drive_items` (" +
                        "`fileId` TEXT NOT NULL, `parentId` TEXT NOT NULL, `rootFolderId` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `canEdit` INTEGER NOT NULL, " +
                        "`md5Checksum` TEXT, `headRevisionId` TEXT, `modifiedTime` TEXT, `sizeBytes` INTEGER NOT NULL, " +
                        "`localPath` TEXT, `localMd5` TEXT, `lastSyncedAtMs` INTEGER NOT NULL, PRIMARY KEY(`fileId`))",
                )
                st.execute("CREATE INDEX `index_drive_items_parentId` ON `drive_items` (`parentId`)")
                st.execute("CREATE INDEX `index_drive_items_rootFolderId` ON `drive_items` (`rootFolderId`)")
                st.execute(
                    "INSERT INTO `drive_items` VALUES " +
                        "('f1','p1','r1','score.pdf','application/pdf',1,'abc','rev1',NULL,100,NULL,NULL,10)",
                )
                st.execute("PRAGMA user_version = 1")
            }
        }

        val db = DesktopArcoDatabase.open(dbFile)
        try {
            val dao = db.driveDao()
            val item = dao.getItem("f1")
            assertNotNull(item)
            assertEquals("score.pdf", item!!.name)
            assertFalse(item.hasPendingSync)

            // Verify MIGRATION_1_2 (local_folders)
            dao.upsertLocalFolder(LocalFolderEntity("C:/Music", "Music", 1L))
            assertEquals(1, dao.observeLocalFolders().first().size)

            // Verify MIGRATION_2_3 (favorite_folders & folder_score_order)
            dao.upsertFavoriteFolder(
                FavoriteFolderEntity("local:C:/Music", false, "C:/Music", "C:/Music", "Music", "Local", null, 2L),
            )
            assertEquals(1, dao.observeFavoriteFolders().first().size)
            dao.upsertFolderScoreOrder(FolderScoreOrderEntity("local:C:/Music", """["f1"]"""))
            assertEquals("""["f1"]""", dao.getFolderScoreOrder("local:C:/Music")?.orderedIdsJson)

            // Verify MIGRATION_3_4 (hasPendingSync & lastSyncError)
            dao.markPendingSync("f1", true, "timeout")
            val pending = dao.getPendingSyncItems()
            assertEquals(1, pending.size)
            assertEquals("timeout", pending[0].lastSyncError)
        } finally {
            db.close()
            dir.deleteRecursively()
        }
    }
}
