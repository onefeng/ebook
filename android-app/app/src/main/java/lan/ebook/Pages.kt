package lan.ebook

import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

private data class Page(
    val layout: StaticLayout,
    val top: Int,
    val bottom: Int,
    val start: Int,
    val end: Int,
    val base: Int,
)

// Mirrors the heading grammar used while importing TXT books.
private val displayHeading = Regex("""^(第[零〇一二两三四五六七八九十百千万廿0-9０-９]{1,12}[章节回卷部集篇])(?:[\s　：:]+(.*\S))?$""")

private fun layoutPages(
    chunk: Chunk,
    width: Int,
    height: Int,
    paint: TextPaint,
    spacing: Float,
): List<Page> {
    val text = SpannableString(chunk.text.trimEnd('\n'))
    val headingEnd =
        if (text.startsWith("　　")) {
            0
        } else {
            val lineEnd = text.indexOf('\n').let { if (it < 0) text.length else it }
            val match = displayHeading.matchEntire(text.substring(0, lineEnd).trim())
            if (match == null) {
                text.setSpan(RelativeSizeSpan(1.22f), 0, lineEnd, 0)
                text.setSpan(StyleSpan(Typeface.BOLD), 0, lineEnd, 0)
                lineEnd
            } else {
                val labelEnd = match.groupValues[1].length
                val titleRange = match.groups[2]?.range
                val titleStart = titleRange?.first ?: 0
                val titleEnd = (titleRange?.last ?: -1) + 1
                if (titleStart < titleEnd) {
                    // A quiet chapter label makes the actual chapter name stand out.
                    text.setSpan(RelativeSizeSpan(0.80f), 0, labelEnd, 0)
                    text.setSpan(RelativeSizeSpan(1.22f), titleStart, titleEnd, 0)
                    text.setSpan(StyleSpan(Typeface.BOLD), titleStart, titleEnd, 0)
                } else {
                    val secondStart =
                        if (lineEnd < text.length) lineEnd + 1 else lineEnd
                    val secondEnd =
                        text.indexOf('\n', secondStart).let { if (it < 0) text.length else it }
                    if (secondStart < secondEnd) {
                        text.setSpan(RelativeSizeSpan(0.80f), 0, labelEnd, 0)
                        text.setSpan(RelativeSizeSpan(1.22f), secondStart, secondEnd, 0)
                        text.setSpan(StyleSpan(Typeface.BOLD), secondStart, secondEnd, 0)
                    } else {
                        text.setSpan(RelativeSizeSpan(1.22f), 0, lineEnd, 0)
                        text.setSpan(StyleSpan(Typeface.BOLD), 0, lineEnd, 0)
                    }
                }
                minOf(lineEnd + 1, text.length)
            }
        }
    // A clear gap after the chapter heading and smaller breathing room between paragraphs.
    val paragraphGap = LineHeightSpan { chars, _, end, _, _, metrics ->
        if (end > 0 && chars[end - 1] == '\n') {
            val scale = if (end <= headingEnd) 0.95f else 0.28f
            val extra = (paint.textSize * scale).toInt()
            metrics.descent += extra
            metrics.bottom += extra
        }
    }
    text.setSpan(paragraphGap, 0, text.length, 0)
    val layout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setLineSpacing(0f, spacing)
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .build()
    val pages = mutableListOf<Page>()
    var line = 0
    while (line < layout.lineCount) {
        val top = layout.getLineTop(line)
        val start = layout.getLineStart(line)
        line++
        while (line < layout.lineCount && layout.getLineBottom(line) - top <= height) line++
        pages +=
            Page(
                layout,
                top,
                layout.getLineTop(line),
                chunk.offset + start,
                chunk.offset + layout.getLineStart(line),
                chunk.offset,
            )
    }
    return pages
}

@Composable
fun NovelPages(
    novel: Novel,
    book: Book,
    vm: LibraryModel,
    prefs: Options,
    controls: ReaderControls,
) {
    val assets = LocalContext.current.assets
    val face =
        remember(prefs.font) {
            when (prefs.font) {
                1 -> Typeface.createFromAsset(assets, "fonts/Serif.otf")
                2 -> Typeface.createFromAsset(assets, "fonts/Sans.otf")
                else -> Typeface.DEFAULT
            }
        }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // The notch can report different left/right values; mirror the larger side so the
    // text block stays visually centered without covering the camera cutout.
    val cutout = WindowInsets.displayCutout
    val cutoutSide =
        with(density) {
            maxOf(
                    cutout.getLeft(density, layoutDirection),
                    cutout.getRight(density, layoutDirection),
                )
                .toDp()
        }
    val px = with(density) { (19 * prefs.size / 100f).sp.toPx() }
    val ink = prefs.ink.toArgb()
    var anchor by remember(novel) { mutableIntStateOf(novel.restore(book.locator, book.fraction)) }
    val block = novel.chunkAt(anchor)
    val part = novel.chapterAt(anchor)
    val labels = remember(novel) { novel.chapters.map { it.label } }
    BoxWithConstraints(
        Modifier.fillMaxSize().padding(
            start = cutoutSide + 18.dp,
            end = cutoutSide + 18.dp,
            top = with(density) { cutout.getTop(density).toDp() } + 12.dp,
            bottom = with(density) { cutout.getBottom(density).toDp() } + 16.dp,
        )
    ) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (width <= 0 || height <= 0) return@BoxWithConstraints
        val pages =
            remember(block, width, height, face, px, ink, prefs.leading) {
                val paint =
                    TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                        typeface = face
                        textSize = px
                        color = ink
                    }
                layoutPages(novel.chunks[block], width, height, paint, prefs.leading / 100f)
            }
        val index = floorIndex(pages.binarySearchBy(anchor) { it.start })
        val page = pages[index]
        val last = index == pages.lastIndex && block == novel.chunks.lastIndex
        val fraction = if (last && page.start > 0) 1.0 else page.start.toDouble() / novel.length
        fun turn(forward: Boolean) {
            anchor =
                if (forward) {
                    pages.getOrNull(index + 1)?.start
                        ?: novel.chunks.getOrNull(block + 1)?.offset
                        ?: anchor
                } else {
                    pages.getOrNull(index - 1)?.start ?: (page.start - 1).coerceAtLeast(0)
                }
        }
        SideEffect {
            controls.names = labels
            controls.current = part
            controls.progress = fraction
            controls.jump = { anchor = novel.chapters[it].offset }
            controls.seek = { anchor = (it * (novel.length - 1)).toInt() }
            controls.turn = ::turn
        }
        LaunchedEffect(page.start, fraction) {
            vm.record(book.id, novel.locator(page.start, fraction), fraction)
        }
        AnimatedContent(
            page,
            transitionSpec = {
                val sign = targetState.start.compareTo(initialState.start)
                (slideInHorizontally(tween(160)) { sign * it / 6 } +
                    fadeIn(tween(150))) togetherWith
                    (slideOutHorizontally(tween(130)) { -sign * it / 6 } + fadeOut(tween(110)))
            },
            label = "翻页",
        ) { sheet ->
            Canvas(
                Modifier.fillMaxSize().semantics {
                    contentDescription =
                        sheet.layout.text
                            .subSequence(sheet.start - sheet.base, sheet.end - sheet.base)
                            .toString()
                }
            ) {
                val canvas = drawContext.canvas.nativeCanvas
                canvas.save()
                canvas.clipRect(0, 0, width, sheet.bottom - sheet.top)
                canvas.translate(0f, -sheet.top.toFloat())
                sheet.layout.draw(canvas)
                canvas.restore()
            }
        }
    }
}

fun Modifier.pageGestures(controls: ReaderControls) =
    this.pointerInput(controls) { detectTapGestures { controls.tap(it.x / size.width) } }
        .pointerInput(controls) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onDragEnd = { if (abs(distance) > 32.dp.toPx()) controls.turn(distance < 0) },
            ) { change, dx ->
                change.consume()
                distance += dx
            }
        }
