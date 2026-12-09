package com.arcoviewer.app.drive

data class ParsedDriveLink(
    val id: String,
    val resourceKey: String? = null,
)

/**
 * Extracts Google Drive folder/file IDs and optional resource keys from any common Drive URL
 * or raw ID pasted by the user.
 */
object DriveUrlParser {
    private val FOLDER_REGEX = Regex("""/folders/([a-zA-Z0-9_-]{10,})""")
    private val FILE_REGEX = Regex("""/file/d/([a-zA-Z0-9_-]{10,})""")
    private val QUERY_ID_REGEX = Regex("""[?&]id=([a-zA-Z0-9_-]{10,})""")
    private val RESOURCE_KEY_REGEX = Regex("""[?&]resourcekey=([a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val RAW_ID_REGEX = Regex("""^[a-zA-Z0-9_-]{15,}$""")

    fun parse(rawInput: String): ParsedDriveLink? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val resourceKey = RESOURCE_KEY_REGEX.find(trimmed)?.groupValues?.getOrNull(1)

        val id = FOLDER_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            ?: FILE_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            ?: QUERY_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
            ?: if (RAW_ID_REGEX.matches(trimmed)) trimmed else null

        return id?.let { ParsedDriveLink(id = it, resourceKey = resourceKey) }
    }
}
