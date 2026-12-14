@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package lan.ebook

import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import java.io.File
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
        backgroundColor = Color(listOf(0xffffffff, 0xfff3eed9, 0xff121212)[palette].toInt()),
        textColor = Color(listOf(0xff202124, 0xff3d392e, 0xffd8d8d8)[palette].toInt()),
        publisherStyles = false,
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

@Composable
fun Reader(
    activity: FragmentActivity,
    vm: LibraryModel,
    book: Book,
    options: Options,
    back: () -> Unit,
) {
    var navigator by remember { mutableStateOf<OverflowableNavigator?>(null) }
    var positions by remember { mutableStateOf(emptyList<Locator>()) }
    var chapters by remember { mutableStateOf(emptyList<Link>()) }
    var error by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf("") }
    var percent by remember { mutableFloatStateOf(book.fraction.toFloat()) }
    val manager = activity.supportFragmentManager
    val currentOptions by rememberUpdatedState(options)
    val pdf = book.format == "pdf"

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(back) { Text("返回") }
            TextButton({ menu = "章节" }) { Text("目录") }
            if (!pdf) TextButton({ menu = "排版" }) { Text("排版") }
            Text("${(percent*100).toInt()}%", Modifier.padding(end = 12.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { FrameLayout(it).apply { id = R.id.navigator } },
                modifier = Modifier.fillMaxSize(),
            )
            if (error) Text("无法打开图书，请重新下载") else if (navigator == null) CircularProgressIndicator()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ navigator?.goBackward() }) { Text("上页") }
            Slider(
                value = percent,
                onValueChange = { percent = it },
                modifier = Modifier.weight(1f),
                onValueChangeFinished = {
                    positions.getOrNull((percent * positions.lastIndex).toInt())?.let {
                        navigator?.go(it)
                    }
                },
                enabled = positions.isNotEmpty(),
            )
            TextButton({ navigator?.goForward() }) { Text("下页") }
        }
    }

    LaunchedEffect(book.id) {
        withContext(Dispatchers.Main.immediate) {
            var publication: Publication? = null
            try {
                val pub = withContext(Dispatchers.IO) { open(activity, vm.repository.file(book)) }
                publication = pub
                val start = book.locator?.let { Locator.fromJSON(JSONObject(it)) }
                val factory =
                    if (pdf) {
                        PdfNavigatorFactory(pub, PdfiumEngineProvider())
                            .createFragmentFactory(start)
                    } else {
                        val config =
                            EpubNavigatorFragment.Configuration(servedAssets = listOf("fonts/.*"))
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
                chapters = pub.tableOfContents.ifEmpty { pub.readingOrder }
                positions = withContext(Dispatchers.IO) { pub.positions() }
                nav.currentLocator.collect { locator ->
                    percent =
                        (locator.locations.totalProgression ?: locator.locations.progression ?: 0.0)
                            .toFloat()
                    vm.record(book.id, locator.toJSON().toString(), percent.toDouble())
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
                vm.repository.schedule(0)
            }
        }
    }
    LaunchedEffect(options, navigator) {
        (navigator as? EpubNavigatorFragment)?.submitPreferences(options.epub())
    }
    if (menu == "章节")
        AlertDialog(
            onDismissRequest = { menu = "" },
            title = { Text("目录") },
            text = {
                LazyColumn {
                    itemsIndexed(chapters) { i, link ->
                        TextButton({
                            navigator?.go(link)
                            menu = ""
                        }) {
                            Text(link.title ?: "第 ${i+1} 节")
                        }
                    }
                }
            },
            confirmButton = { TextButton({ menu = "" }) { Text("关闭") } },
        )
    if (menu == "排版")
        AlertDialog(
            onDismissRequest = { menu = "" },
            title = { Text("阅读排版") },
            text = { Column { Preferences(options) { vm.save(it) } } },
            confirmButton = { TextButton({ menu = "" }) { Text("完成") } },
        )
}
