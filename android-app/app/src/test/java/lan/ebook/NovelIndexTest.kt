package lan.ebook

import org.junit.Assert.*
import org.junit.Test

class NovelIndexTest {
    @Test
    fun headingsAndParagraphs() {
        val b = NovelBuilder()
        b.resource("index_split_000.html")
        b.paragraph("第一卷  秋")
        b.paragraph("第一章　初见")
        b.paragraph("  这是第一段。")
        b.paragraph(" ")
        b.resource("index_split_001.html")
        b.paragraph("读到第一章，他又回到了第一页。")
        b.paragraph("第２卷 冬")
        b.paragraph("第一章　初见")
        val text = checkNotNull(b.build())
        assertEquals(4, text.chapters.size)
        assertTrue(text.chapters[2].volume)
        assertEquals(3, text.chapterAt(text.chapters.last().offset))
        assertTrue(text.chunks[1].text.contains("　　这是第一段。\n　　读到第一章"))
    }

    @Test
    fun mergedHeadingKeepsEveryCharacter() {
        val b = NovelBuilder()
        b.resource("index.html")
        val body = "风穿过了河岸。".repeat(12)
        b.paragraph("第503章" + body)
        val book = checkNotNull(b.build())
        assertEquals("第503章", book.chapters.single().label)
        assertTrue(book.chunks.first().text.contains(body))
    }

    @Test
    fun smallFractionsHaveVisibleProgress() {
        assertEquals("0%", percent(0.0))
        assertEquals("<0.01%", percent(0.000001))
        assertEquals("0.12%", percent(.0012))
        assertEquals("100%", percent(1.0))
    }
}
