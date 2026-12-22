package com.knap43.journal.data

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * An entry as a Markdown file in the journal folder: YAML front matter, the text, then its photos.
 * Files written by hand may leave out any of it.
 */
data class EntryFile(
    val date: LocalDate?,
    val title: String,
    val created: Instant?,
    /** Front matter the app has no use for (tags and the like), kept word for word. */
    val extra: String,
    val body: String,
    /** File names inside the photos directory. */
    val photos: List<String>,
) {
    val isBlank: Boolean get() = title.isBlank() && body.isBlank() && photos.isEmpty()

    fun format(): String = buildString {
        append("---\n")
        if (date != null) append("date: $date\n")
        if (title.isNotBlank()) append("title: ${quote(title)}\n")
        if (created != null) append("created: ${created.truncatedTo(ChronoUnit.MILLIS)}\n")
        if (extra.isNotEmpty()) append(extra).append('\n')
        append("---\n\n")
        val text = body.trimEnd()
        if (text.isNotEmpty()) append(text).append('\n')
        if (photos.isNotEmpty()) {
            if (text.isNotEmpty()) append('\n')
            photos.forEach { append("![]($PHOTOS_DIR/${encode(it)})\n") }
        }
    }

    companion object {
        const val PHOTOS_DIR = "photos"

        private val FIELD = Regex("""^(date|title|created):(?:\s+(.*))?$""")
        private val PHOTO = Regex("""^!\[[^\]]*]\($PHOTOS_DIR/([^)\s]+)\)$""")

        fun parse(raw: String): EntryFile {
            val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
            val lines = text.split('\n')
            val end = if (lines.first().trimEnd() == "---") {
                (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" }
            } else {
                null
            }

            val fields = mutableMapOf<String, String>()
            val extra = mutableListOf<String>()
            if (end != null) {
                for (line in lines.subList(1, end)) {
                    val match = FIELD.find(line)
                    if (match != null && match.groupValues[1] !in fields) {
                        fields[match.groupValues[1]] = unquote(match.groupValues[2].trim())
                    } else {
                        extra += line
                    }
                }
            }

            val content = (if (end == null) lines else lines.drop(end + 1)).toMutableList()
            if (end != null && content.firstOrNull()?.isBlank() == true) content.removeAt(0)
            val photos = ArrayDeque<String>()
            while (content.isNotEmpty()) {
                val last = content.last().trim()
                if (last.isNotEmpty()) {
                    val name = PHOTO.find(last)?.let { decode(it.groupValues[1]) } ?: break
                    photos.addFirst(name)
                }
                content.removeAt(content.lastIndex)
            }

            return EntryFile(
                date = fields["date"]?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() },
                title = fields["title"].orEmpty(),
                created = fields["created"]?.let { runCatching { Instant.parse(it) }.getOrNull() },
                extra = extra.joinToString("\n"),
                body = content.joinToString("\n").trimEnd(),
                photos = photos.distinct(),
            )
        }

        private fun quote(s: String) =
            "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

        private fun unquote(s: String): String = when {
            s.length >= 2 && s.startsWith('"') && s.endsWith('"') ->
                s.substring(1, s.length - 1).replace(Regex("""\\(.)""")) { it.groupValues[1] }
            s.length >= 2 && s.startsWith('\'') && s.endsWith('\'') ->
                s.substring(1, s.length - 1).replace("''", "'")
            else -> s
        }

        private fun encode(name: String) = URLEncoder.encode(name, "UTF-8").replace("+", "%20")

        /** Null for anything that isn't a plain file name, so a link can't point outside the directory. */
        private fun decode(link: String): String? =
            runCatching { URLDecoder.decode(link.replace("+", "%2B"), "UTF-8") }.getOrNull()
                ?.takeIf { isSafeFileName(it) }
    }
}

fun isSafeFileName(name: String): Boolean =
    name.isNotBlank() && !name.startsWith('.') && name.none { it == '/' || it == '\\' || it == '\u0000' }
