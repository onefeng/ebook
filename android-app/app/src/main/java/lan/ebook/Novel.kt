package lan.ebook

import android.util.Xml
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

// A Calibre text import can have one NCX entry and dozens of arbitrary HTML splits.
// Keep the original href and resource progression for other Readium clients.
data class Part(val label: String, val offset: Int, val volume: Boolean = false)

data class Chunk(val offset: Int, val text: String)

data class ResourceStart(val href: String, val offset: Int)

class Novel(
    val chunks: List<Chunk>,
    val chapters: List<Part>,
    val resources: List<ResourceStart>,
    val length: Int,
) {
    fun chunkAt(char: Int) = floorIndex(chunks.binarySearchBy(char) { it.offset })

    fun chapterAt(char: Int) = floorIndex(chapters.binarySearchBy(char) { it.offset })

    fun locator(char: Int, fraction: Double): String {
        val i = floorIndex(resources.binarySearchBy(char) { it.offset })
        val resource = resources[i]
        val size = (resources.getOrNull(i + 1)?.offset ?: length) - resource.offset
        val locations =
            JSONObject()
                .put("progression", (char - resource.offset).toDouble() / size.coerceAtLeast(1))
                .put("totalProgression", fraction)
                .put("textOffset", char)
        return JSONObject()
            .put("href", resource.href)
            .put("type", "application/xhtml+xml")
            .put("title", chapters[chapterAt(char)].label)
            .put("locations", locations)
            .toString()
    }

    fun restore(locator: String?, fraction: Double): Int {
        // Keep a title-only opening leaf in the directory, but open at the first chapter.
        if (
            locator == null &&
                fraction == 0.0 &&
                chunks.size > 1 &&
                chunks.first().text.trim().matches(Regex("《[^》]+》"))
        )
            return chunks[1].offset
        val saved = locator?.let { runCatching { JSONObject(it) }.getOrNull() }
        val loc = saved?.optJSONObject("locations")
        val exact = loc?.optInt("textOffset", -1) ?: -1
        if (exact in 0 until length) return exact
        val i = resources.indexOfFirst { it.href == saved?.optString("href")?.substringBefore('#') }
        if (i >= 0 && loc != null && loc.has("progression")) {
            val start = resources[i].offset
            val end = resources.getOrNull(i + 1)?.offset ?: length
            return (start + (end - start) * loc.optDouble("progression", 0.0))
                .toInt()
                .coerceIn(0, length - 1)
        }
        return (fraction * length).toInt().coerceIn(0, length - 1)
    }
}

fun floorIndex(index: Int) = if (index >= 0) index else (-index - 2).coerceAtLeast(0)

private val heading = Regex("""^第[零〇一二两三四五六七八九十百千万廿0-9０-９]{1,12}[章节回卷部集篇]""")
private val special = Regex("""^(序章?|楔子|引子|终章|尾声|后记|大结局|番外)(?:[\s　：:].{0,30})?$""")
private val english = Regex("""(?i)^chapter\s+(?:\d+|[ivxlcdm]+)\b.{0,60}$""")

class NovelBuilder {
    private val chapters = mutableListOf<Part>()
    private val chunks = mutableListOf<Chunk>()
    private val resources = mutableListOf<ResourceStart>()
    private val buffer = StringBuilder()
    private var start = 0
    private val length
        get() = start + buffer.length

    fun resource(href: String) {
        resources.add(ResourceStart(href, length))
    }

    private fun cut() {
        if (buffer.isEmpty()) return
        chunks += Chunk(start, buffer.toString())
        start += buffer.length
        buffer.clear()
    }

    fun paragraph(raw: String) {
        val line = raw.trim()
        if (line.isEmpty()) return
        val prefix = heading.find(line)?.value
        val joined = prefix != null && line.length > 42
        val title =
            when {
                joined -> prefix
                prefix != null || special.matches(line) || english.matches(line) -> line
                else -> null
            }
        if (title != null) {
            cut()
            chapters += Part(title, start, prefix?.endsWith("卷") == true)
            buffer.append(title).append('\n')
            if (!joined) return
        }
        if (buffer.length > 14000) cut()
        val body = if (joined) line.drop(requireNotNull(prefix).length).trimStart() else line
        buffer.append("　　").append(body).append('\n')
    }

    fun build(): Novel? {
        cut()
        if (start == 0 || resources.isEmpty()) return null
        if (chapters.firstOrNull()?.offset != 0)
            chapters.add(0, Part(if (chapters.isEmpty()) "正文" else "卷首", 0))
        return Novel(chunks, chapters, resources, start)
    }
}

private val splitName = Regex("""index(?:_split_\d+)?\.html""")

// Restrict this path to the plain XHTML emitted by the TXT converter. Books with
// illustrations, tables, links or rich structure keep their original Readium layout.
fun readNovel(file: File): Novel? {
    ZipFile(file).use { zip ->
        if (zip.getEntry("content.opf") == null) return null
        val entries =
            zip.entries()
                .asSequence()
                .filter { it.name.endsWith(".html") || it.name.endsWith(".xhtml") }
                .toList()
        if (entries.any { it.name != "titlepage.xhtml" && !splitName.matches(it.name) }) return null
        val texts =
            entries
                .filter { splitName.matches(it.name) }
                .sortedBy {
                    it.name.substringAfter("_split_", "0").substringBefore(".").toIntOrNull() ?: 0
                }
        if (texts.isEmpty() || texts.sumOf { it.size } > 24L * 1024 * 1024) return null
        val builder = NovelBuilder()
        val line = StringBuilder()
        for (entry in texts) {
            builder.resource(entry.name)
            zip.getInputStream(entry).buffered().use { input ->
                val xml = Xml.newPullParser()
                xml.setInput(input, "UTF-8")
                var inside = false
                while (true) {
                    when (xml.next()) {
                        XmlPullParser.END_DOCUMENT -> break
                        XmlPullParser.START_TAG ->
                            when (xml.name) {
                                "title" -> if (xml.nextText().trim() != "text") return null
                                "p" -> {
                                    inside = true
                                    line.clear()
                                }
                                "br" -> {
                                    builder.paragraph(line.toString())
                                    line.clear()
                                }
                                "html",
                                "head",
                                "meta",
                                "link",
                                "body",
                                "i",
                                "em",
                                "span",
                                "b",
                                "strong" -> Unit
                                else -> return null
                            }
                        XmlPullParser.TEXT -> if (inside) line.append(xml.text)
                        XmlPullParser.END_TAG ->
                            if (xml.name == "p") {
                                builder.paragraph(line.toString())
                                inside = false
                            }
                    }
                }
            }
        }
        return builder.build()
    }
}
