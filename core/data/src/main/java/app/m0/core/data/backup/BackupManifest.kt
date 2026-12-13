package app.m0.core.data.backup

/**
 * What a backup says about itself, readable after decrypt without restoring anything.
 *
 * Counts are nullable because backups made before format v2 wrote only `schemaVersion` and
 * `createdAt`; the import preview says so instead of showing zeros.
 *
 * Counting rules (so the preview matches what the app shows): documents, memories and chats exclude
 * rows with `deleted_at` set; entities are the current ones (`is_current = 1`); thumbnails are the
 * files in the archive's `thumbs/` folder.
 */
data class BackupManifest(
    val formatVersion: Int,
    val schemaVersion: Int,
    val createdAtEpochMs: Long,
    val appVersion: String? = null,
    val documentCount: Int? = null,
    val memoryCount: Int? = null,
    val entityCount: Int? = null,
    val chatCount: Int? = null,
    val thumbnailCount: Int? = null
) {

    /** Flat JSON object. Null fields are left out so an unknown count is never written as 0. */
    fun toJson(): String {
        val fields = buildList {
            add("\"formatVersion\": $formatVersion")
            add("\"schemaVersion\": $schemaVersion")
            add("\"createdAt\": $createdAtEpochMs")
            appVersion?.let { add("\"appVersion\": ${jsonString(it)}") }
            documentCount?.let { add("\"documents\": $it") }
            memoryCount?.let { add("\"memories\": $it") }
            entityCount?.let { add("\"entities\": $it") }
            chatCount?.let { add("\"chats\": $it") }
            thumbnailCount?.let { add("\"thumbnails\": $it") }
        }
        return fields.joinToString(separator = ",\n  ", prefix = "{\n  ", postfix = "\n}")
    }

    companion object {
        /**
         * Parses the manifest written by [toJson] and by the v1 writer. [containerVersion] is the
         * version in the file header, used when the JSON predates the `formatVersion` field.
         * The JSON is a flat object of numbers and one string, so a regex is enough and avoids
         * `org.json`, which does not exist in JVM unit tests.
         */
        fun fromJson(json: String, containerVersion: Int): BackupManifest {
            fun number(key: String): Long? =
                Regex("\"$key\"\\s*:\\s*(-?\\d{1,18})").find(json)?.groupValues?.get(1)?.toLongOrNull()

            fun count(key: String): Int? = number(key)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()

            val schemaVersion = number("schemaVersion")?.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
                ?: throw BackupFormatException("This backup's manifest has no valid database version.")

            return BackupManifest(
                formatVersion = count("formatVersion") ?: containerVersion,
                schemaVersion = schemaVersion,
                createdAtEpochMs = number("createdAt")?.takeIf { it >= 0 } ?: 0L,
                appVersion = Regex("\"appVersion\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)
                    ?.groupValues?.get(1)?.let(::unescapeJsonString),
                documentCount = count("documents"),
                memoryCount = count("memories"),
                entityCount = count("entities"),
                chatCount = count("chats"),
                thumbnailCount = count("thumbnails")
            )
        }

        private fun jsonString(value: String): String = buildString {
            append('"')
            for (c in value) {
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c < ' ' -> append("\\u%04x".format(c.code))
                    else -> append(c)
                }
            }
            append('"')
        }

        private fun unescapeJsonString(raw: String): String = buildString {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c != '\\' || i + 1 >= raw.length) {
                    append(c)
                    i++
                    continue
                }
                when (val next = raw[i + 1]) {
                    'n' -> append('\n')
                    't' -> append('\t')
                    'r' -> append('\r')
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.takeIf { it.length == 4 }?.toIntOrNull(16)
                        if (code != null) {
                            append(code.toChar())
                            i += 4
                        } else {
                            append(next)
                        }
                    }
                    else -> append(next)
                }
                i += 2
            }
        }
    }
}
