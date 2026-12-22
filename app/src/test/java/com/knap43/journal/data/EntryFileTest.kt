package com.knap43.journal.data

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryFileTest {
    private val full = EntryFile(
        date = LocalDate.of(2026, 12, 22),
        title = """A "quoted" \ title: with colon""",
        created = Instant.parse("2026-12-22T19:51:02.123Z"),
        extra = "tags:\n  - one\n  - two",
        body = "# Heading\n\nText — ünïcode\n---\nafter a rule",
        photos = listOf("a b+(1).jpg", "ü.png"),
    )

    @Test fun roundTrip() = assertEquals(full, EntryFile.parse(full.format()))

    @Test fun roundTripMinimal() {
        for (body in listOf("x", "", "\nstarts blank", "---\nlooks like front matter\n---", "title: not a field")) {
            val file = full.copy(title = "", extra = "", body = body, photos = emptyList())
            assertEquals(file, EntryFile.parse(file.format()))
        }
    }

    @Test fun plainTextWithoutFrontMatter() {
        val file = EntryFile.parse("Just text\r\nsecond line\r\n")
        assertEquals("Just text\nsecond line", file.body)
        assertEquals(null, file.date)
    }

    @Test fun unclosedFrontMatterIsText() =
        assertEquals("---\ndate: 2026-01-01\ntext", EntryFile.parse("---\ndate: 2026-01-01\ntext").body)

    @Test fun handWrittenFields() {
        val file = EntryFile.parse("---\ntitle: It's plain\ndate: 2026-01-02T10:00\nmood: fine\n---\nBody")
        assertEquals("It's plain", file.title)
        assertEquals(LocalDate.of(2026, 1, 2), file.date)
        assertEquals("mood: fine", file.extra)
        assertEquals("Body", file.body)
    }

    @Test fun imagesInTheTextStay() {
        val file = EntryFile.parse("![](photos/a.jpg)\n\ntext\n\n![](photos/b.jpg)\n")
        assertEquals("![](photos/a.jpg)\n\ntext", file.body)
        assertEquals(listOf("b.jpg"), file.photos)
    }

    @Test fun photosCannotEscapeTheirDirectory() {
        val file = EntryFile.parse("text\n![](photos/..%2F..%2Fsecret)")
        assertTrue(file.photos.isEmpty())
        assertTrue(file.body.contains("secret"))
    }

    @Test fun blank() = assertTrue(EntryFile.parse("---\ndate: 2026-01-01\n---\n\n").isBlank)
}
