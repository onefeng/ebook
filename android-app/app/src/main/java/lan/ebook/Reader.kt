@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package lan.ebook

import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.json.JSONObject
import org.readium.adapter.pdfium.document.PdfiumDocumentFactory
import org.readium.adapter.pdfium.navigator.PdfiumEngineProvider
import org.readium.r2.navigator.OverflowableNavigator
import org.readium.r2.navigator.epub.*
import org.readium.r2.navigator.pdf.*
import org.readium.r2.navigator.preferences.*
import org.readium.r2.shared.publication.*
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser

private val fonts = listOf(null, FontFamily("SerifSC"), FontFamily("SansSC"))

private fun Options.epub() =
    EpubPreferences(
        fontSize = size / 100.0,
        fontFamily = fonts[font],
        backgroundColor = Color(paper.toArgb()),
        textColor = Color(ink.toArgb()),
        publisherStyles = false,
        paragraphIndent = 2.0,
        paragraphSpacing = 0.55,
        lineHeight = leading / 100.0 + 0.35,
        scroll = false,
    )

private suspend fun open(activity: FragmentActivity, file: File): Publication {
    val http = DefaultHttpClient()
    val retriever = AssetRetriever(activity.contentResolver, http)
    val opener =
        PublicationOpener(
            DefaultPublicationParser(activity, http, retriever, PdfiumDocumentFactory(activity))
        )
    val asset = requireNotNull(retriever.retrieve(file).getOrNull())
    return requireNotNull(opener.open(asset, allowUserInteraction = false).getOrNull())
}

private fun Link.flattened(): List<Link> = listOf(this) + children.flatMap { it.flattened() }

@Composable
private fun PublicationView(
    activity: FragmentActivity,
    vm: LibraryModel,
    book: Book,
    options: Options,
    controls: ReaderControls,
) {
    val manager = activity.supportFragmentManager
    val currentOptions by rememberUpdatedState(options)
    val pdf = book.format == "pdf"
    var navigator by remember { mutableStateOf<OverflowableNavigator?>(null) }
    var error by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                object : FrameLayout(context) {
                        val taps =
                            GestureDetector(
                                context,
                                object : GestureDetector.SimpleOnGestureListener() {
                                    override fun onDown(e: MotionEvent) = true

                                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                                        controls.tap(e.x / width)
                                        return true
                                    }
                                },
                            )

                        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                            taps.onTouchEvent(ev)
                            return super.dispatchTouchEvent(ev)
                        }
                    }
                    .apply {
                        id = R.id.navigator
                        // The Compose host handles safe areas. Redispatch can loop inside ViewPager
                        // on API 24.
                        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { _, _ ->
                            WindowInsetsCompat.CONSUMED
                        }
                    }
            },
            modifier = Modifier.fillMaxSize().displayCutoutPadding(),
        )
        if (error) Text("无法打开图书，请重新下载", color = options.ink)
        else if (navigator == null) CircularProgressIndicator()
    }
    LaunchedEffect(book.id) {
        withContext(Dispatchers.Main.immediate) {
            var publication: Publication? = null
            try {
                val pub = withContext(Dispatchers.IO) { open(activity, vm.repository.file(book)) }
                publication = pub
                val start =
                    book.locator?.let {
                        runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull()
                    }
                val factory =
                    if (pdf) {
                        PdfNavigatorFactory(pub, PdfiumEngineProvider())
                            .createFragmentFactory(start)
                    } else {
                        val config =
                            EpubNavigatorFragment.Configuration(
                                    servedAssets = listOf("fonts/.*"),
                                    shouldApplyInsetsPadding = false,
                                )
                                .apply {
                                    for (name in listOf("Serif", "Sans")) {
                                        addFontFamilyDeclaration(FontFamily(name + "SC")) {
                                            addFontFace { addSource("fonts/$name.otf") }
                                        }
                                    }
                                }
                        EpubNavigatorFactory(pub)
                            .createFragmentFactory(
                                start,
                                initialPreferences = currentOptions.epub(),
                                configuration = config,
                            )
                    }
                val klass =
                    if (pdf) PdfNavigatorFragment::class.java else EpubNavigatorFragment::class.java
                val fragment = factory.instantiate(activity.classLoader, klass.name)
                manager.beginTransaction().replace(R.id.navigator, fragment, "reader").commitNow()
                val nav = fragment as OverflowableNavigator
                navigator = nav
                val links =
                    pub.tableOfContents.ifEmpty { pub.readingOrder }.flatMap { it.flattened() }
                controls.names =
                    links.mapIndexed { i, link ->
                        link.title?.takeIf { it.isNotBlank() } ?: "第 ${i+1} 节"
                    }
                controls.jump = { nav.go(links[it]) }
                controls.turn = { if (it) nav.goForward() else nav.goBackward() }
                val positions = withContext(Dispatchers.IO) { pub.positions() }
                controls.seek = { f ->
                    positions.getOrNull((f * positions.lastIndex).roundToInt())?.let { nav.go(it) }
                }
                val order = pub.readingOrder.map { it.href.toString().substringBefore('#') }
                nav.currentLocator.collect { locator ->
                    val href = locator.href.toString().substringBefore('#')
                    val chapter =
                        links.indexOfFirst { it.href.toString().substringBefore('#') == href }
                    if (chapter >= 0) controls.current = chapter
                    val loc = locator.locations
                    val section = order.indexOf(href)
                    val value =
                        if (!pdf && section >= 0 && loc.progression != null)
                            (section + requireNotNull(loc.progression)) / order.size
                        else loc.totalProgression ?: loc.progression ?: 0.0
                    controls.progress = value.coerceIn(0.0, 1.0)
                    val json = locator.toJSON()
                    json.optJSONObject("locations")?.put("totalProgression", controls.progress)
                    vm.record(book.id, json.toString(), controls.progress)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("Reader", "打开失败", e)
                error = true
            } finally {
                if (!manager.isDestroyed)
                    manager.findFragmentByTag("reader")?.let {
                        manager.beginTransaction().remove(it).commitNowAllowingStateLoss()
                    }
                publication?.close()
            }
        }
    }
    LaunchedEffect(options, navigator) {
        (navigator as? EpubNavigatorFragment)?.submitPreferences(options.epub())
    }
}

val Options.paper
    get() = UiColor(listOf(0xffffffff, 0xfff3eed9, 0xff121212)[palette])
val Options.ink
    get() = UiColor(listOf(0xff202124, 0xff3d392e, 0xffd8d8d8)[palette])

fun percent(fraction: Double): String =
    when {
        fraction <= 0 -> "0%"
        fraction >= 1 -> "100%"
        fraction < 0.0001 -> "<0.01%"
        fraction > 0.9999 -> ">99.99%"
        else -> String.format(Locale.ROOT, "%.2f", fraction * 100).trimEnd('0').trimEnd('.') + "%"
    }

enum class Panel {
    Hidden,
    Tools,
    Chapters,
    Type,
}

class ReaderControls {
    var panel by mutableStateOf(Panel.Hidden)
    var names by mutableStateOf(emptyList<String>())
    var current by mutableIntStateOf(0)
    var progress by mutableDoubleStateOf(0.0)
    var jump: (Int) -> Unit = {}
    var seek: (Float) -> Unit = {}
    var turn: (Boolean) -> Unit = {}

    fun tap(x: Float) {
        when {
            panel != Panel.Hidden -> panel = Panel.Hidden
            x < 0.3f -> turn(false)
            x > 0.7f -> turn(true)
            else -> panel = Panel.Tools
        }
    }
}

@Composable
fun Reader(
    activity: FragmentActivity,
    vm: LibraryModel,
    book: Book,
    options: Options,
    back: () -> Unit,
) {
    val controls = remember(book.id) { ReaderControls() }
    var novel by remember(book.id) { mutableStateOf<Novel?>(null) }
    var loaded by remember(book.id) { mutableStateOf(false) }
    val window = activity.window
    DisposableEffect(book.id) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val old = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = old
            vm.repository.schedule(0)
        }
    }
    LaunchedEffect(book.id) {
        if (book.format == "epub")
            novel =
                withContext(Dispatchers.IO) {
                    runCatching { readNovel(vm.repository.file(book)) }.getOrNull()
                }
        loaded = true
    }
    BackHandler(controls.panel != Panel.Hidden) { controls.panel = Panel.Hidden }
    Box(
        Modifier.fillMaxSize().background(options.paper).testTag("reader"),
        contentAlignment = Alignment.Center,
    ) {
        val text = novel
        when {
            !loaded -> CircularProgressIndicator()
            text != null ->
                Box(Modifier.fillMaxSize().pageGestures(controls).testTag("novel")) {
                    NovelPages(text, book, vm, options, controls)
                }
            else -> PublicationView(activity, vm, book, options, controls)
        }
        if (controls.panel != Panel.Hidden) {
            val night = options.palette == 2
            val colors =
                if (night)
                    darkColorScheme(
                        primary = UiColor(0xffa4d5ba),
                        surface = UiColor(0xff232724),
                        onSurface = UiColor(0xffe6ece9),
                        secondaryContainer = UiColor(0xff2a4d42),
                        onSecondaryContainer = UiColor(0xffc7edd9),
                    )
                else MaterialTheme.colorScheme
            MaterialTheme(colorScheme = colors) {
                val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            UiColor.Black.copy(
                                alpha = if (controls.panel == Panel.Type) 0.05f else .26f
                            )
                        )
                        .clickable(interactionSource = null, indication = null) {
                            controls.panel = Panel.Hidden
                        }
                )
                if (controls.panel == Panel.Tools) {
                    Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                        Row(
                            Modifier.displayCutoutPadding().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(back) { Text("返回") }
                            Text(
                                book.title,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton({ controls.panel = Panel.Hidden }) { Text("收起") }
                        }
                    }
                }
                Surface(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding(),
                    shape = shape,
                ) {
                    when (controls.panel) {
                        Panel.Chapters -> ChapterList(controls, text)
                        Panel.Type ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .heightIn(max = 360.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(20.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "阅读排版",
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleLarge,
                                    )
                                    TextButton({ controls.panel = Panel.Hidden }) { Text("完成") }
                                }
                                Preferences(options) { vm.save(it) }
                            }
                        else -> ReaderTools(controls, book.format == "pdf")
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderTools(c: ReaderControls, pdf: Boolean) {
    var drag by remember { mutableStateOf<Float?>(null) }
    Column(Modifier.padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                c.names.getOrNull(c.current).orEmpty(),
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(percent(drag?.toDouble() ?: c.progress), color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = drag ?: c.progress.toFloat(),
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let(c.seek)
                drag = null
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ c.turn(false) }) { Text("上页") }
            FilledTonalButton({ c.panel = Panel.Chapters }, enabled = c.names.isNotEmpty()) {
                Text("目录")
            }
            if (!pdf) FilledTonalButton({ c.panel = Panel.Type }) { Text("排版") }
            TextButton({ c.turn(true) }) { Text("下页") }
        }
    }
}

@Composable
private fun ChapterList(c: ReaderControls, novel: Novel?) {
    var search by remember { mutableStateOf("") }
    val results =
        remember(search, c.names) {
            c.names.indices.filter { c.names[it].contains(search.trim(), ignoreCase = true) }
        }
    val state = rememberLazyListState(c.current)
    LaunchedEffect(search) { state.scrollToItem(if (search.isEmpty()) c.current else 0) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).padding(horizontal = 20.dp)) {
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("目录", style = MaterialTheme.typography.headlineSmall)
            Text(
                "  ${results.size} 项",
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.primary,
            )
            TextButton({ c.panel = Panel.Hidden }) { Text("关闭") }
        }
        OutlinedTextField(
            search,
            { search = it },
            Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text("搜索章节") },
        )
        if (results.isEmpty()) Text("没有匹配的章节", Modifier.padding(20.dp))
        LazyColumn(state = state, contentPadding = PaddingValues(vertical = 12.dp)) {
            items(results, key = { it }) { i ->
                val active = i == c.current
                val volume = novel?.chapters?.getOrNull(i)?.volume == true
                val accent = MaterialTheme.colorScheme.primary
                Row(
                    Modifier.fillMaxWidth()
                        .background(
                            if (active) accent.copy(alpha = .12f) else UiColor.Transparent,
                            RoundedCornerShape(10.dp),
                        )
                        .clickable {
                            c.jump(i)
                            c.panel = Panel.Hidden
                        }
                        .padding(horizontal = 10.dp, vertical = 15.dp)
                ) {
                    Text(
                        c.names[i],
                        Modifier.weight(1f),
                        style =
                            if (volume || active) MaterialTheme.typography.titleMedium
                            else MaterialTheme.typography.bodyLarge,
                        color = if (active || volume) accent else LocalContentColor.current,
                    )
                    if (active)
                        Text("在读", color = accent, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
