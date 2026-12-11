package com.arcoviewer.app.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSyncPlannerTest {

    @Test
    fun detectsNotDownloadedUpToDateAndUpdateAvailable() {
        assertEquals(
            OfflineStatus.NOT_DOWNLOADED,
            DriveSyncPlanner.offlineStatus(localFileExists = false, localMd5 = "aaa", remoteMd5 = "aaa"),
        )
        assertEquals(
            OfflineStatus.UP_TO_DATE,
            DriveSyncPlanner.offlineStatus(localFileExists = true, localMd5 = "aaa", remoteMd5 = "aaa"),
        )
        assertEquals(
            OfflineStatus.UPDATE_AVAILABLE,
            DriveSyncPlanner.offlineStatus(localFileExists = true, localMd5 = "aaa", remoteMd5 = "bbb"),
        )
    }

    @Test
    fun downloadsOnlyNewOrUpdatedPdfsNeverFolders() {
        assertFalse(DriveSyncPlanner.needsDownload(DriveSyncPlanner.MIME_FOLDER, false, null, null))
        assertTrue(DriveSyncPlanner.needsDownload(DriveSyncPlanner.MIME_PDF, false, null, "aaa"))
        assertFalse(DriveSyncPlanner.needsDownload(DriveSyncPlanner.MIME_PDF, true, "aaa", "aaa"))
        assertTrue(DriveSyncPlanner.needsDownload(DriveSyncPlanner.MIME_PDF, true, "aaa", "bbb"))
    }
}
