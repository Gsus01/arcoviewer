package com.arcoviewer.app.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveUrlParserTest {

    @Test
    fun parsesStandardFolderUrlWithQueryParams() {
        val url = "https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrStUvWxYz?usp=sharing"
        val parsed = DriveUrlParser.parse(url)
        assertEquals(ParsedDriveLink("1AbCdEfGhIjKlMnOpQrStUvWxYz", null), parsed)
    }

    @Test
    fun parsesMultiAccountFolderUrlWithResourceKey() {
        val url = "https://drive.google.com/drive/u/0/folders/0B1234567890abcdef_XYZ?resourcekey=0-abcDEF123&usp=drive_link"
        val parsed = DriveUrlParser.parse(url)
        assertEquals(ParsedDriveLink("0B1234567890abcdef_XYZ", "0-abcDEF123"), parsed)
    }

    @Test
    fun parsesFileUrlAndOpenIdUrl() {
        val fileUrl = "https://drive.google.com/file/d/1XyZ9876543210abcdef/view?usp=drivesdk"
        assertEquals("1XyZ9876543210abcdef", DriveUrlParser.parse(fileUrl)?.id)

        val openUrl = "https://drive.google.com/open?id=1OpenIdFormat123456789"
        assertEquals("1OpenIdFormat123456789", DriveUrlParser.parse(openUrl)?.id)
    }

    @Test
    fun parsesRawFolderIdAndRejectsInvalidInput() {
        assertEquals("1RawFolderIdValue12345", DriveUrlParser.parse("  1RawFolderIdValue12345  ")?.id)
        assertNull(DriveUrlParser.parse(""))
        assertNull(DriveUrlParser.parse("https://example.com/not-drive"))
    }
}
