package lan.ebook

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import coil3.compose.AsyncImage
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException

@HiltViewModel
class LibraryModel @Inject constructor(val repository: Repository) : ViewModel() {
    val books = repository.books.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val options = repository.options.stateIn(viewModelScope, SharingStarted.Eagerly, Options())
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)

    private fun task(block: suspend () -> Unit) {
        viewModelScope.launch {
            busy = true
            message = ""
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                message = e.explanation()
            } catch (_: Exception) {
                message = "连接或文件处理失败，可继续阅读已下载的图书"
            } finally {
                busy = false
            }
        }
    }

    fun refresh(id: String? = null) = task { repository.refresh(id) }

    fun download(book: Book) = task { repository.download(book) }

    fun clear() = task {
        repository.clear()
        message = "已清理下载文件，阅读进度已保留"
    }

    fun save(options: Options, refresh: Boolean = false) = task {
        repository.configure(options)
        if (refresh) {
            repository.schedule(0)
            repository.refresh()
        }
    }

    fun record(id: String, locator: String, fraction: Double) {
        viewModelScope.launch { repository.record(id, locator, fraction) }
    }
}

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    private val vm: LibraryModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme =
                    lightColorScheme(
                        primary = Jade,
                        onPrimary = Color.White,
                        background = Paper,
                        surface = Paper,
                        onSurface = Ink,
                        onBackground = Ink,
                        secondaryContainer = Color(0xffe2ebe4),
                        onSecondaryContainer = Jade,
                        surfaceContainer = Color(0xfff0eee7),
                    )
            ) {
                val nav = rememberNavController()
                val books by vm.books.collectAsStateWithLifecycle()
                val options by vm.options.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize()) {
                    NavHost(nav, startDestination = "shelf") {
                        composable("shelf") {
                            LaunchedEffect(options.address) { vm.refresh() }
                            ShelfScreen(vm, books, nav)
                        }
                        composable("settings") { Settings(vm, options) { nav.popBackStack() } }
                        composable("detail/{id}") { entry ->
                            val id = entry.arguments?.getString("id")!!
                            LaunchedEffect(id) { vm.refresh(id) }
                            Details(vm, books.find { it.id == id }, nav)
                        }
                        composable("read/{id}") { entry ->
                            books
                                .find { it.id == entry.arguments?.getString("id") }
                                ?.let { b ->
                                    Reader(this@MainActivity, vm, b, options) { nav.popBackStack() }
                                }
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        vm.repository.schedule(0)
        super.onStop()
    }
}

private val Paper = Color(0xfffaf9f4)
private val Jade = Color(0xff22564f)
private val Ink = Color(0xff203631)
private val Muted = Color(0xff64726d)
private val Clay = Color(0xffae5036)

@Composable
private fun titleFont(): FontFamily {
    val assets = LocalContext.current.assets
    return remember {
        FontFamily(android.graphics.Typeface.createFromAsset(assets, "fonts/Serif.otf"))
    }
}

@Composable
private fun Landscape(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(Color(0xff143932), Color(0xff397368))))
        drawCircle(Color(0xfff8d3a0), h * .116f, Offset(w * .8f, h * .27f))
        val shades = listOf(0xff699284, 0xff4a796c, 0xff2e6055, 0xff1a4941, 0xff113c36)
        shades.forEachIndexed { i, tint ->
            val ridge = Path()
            ridge.moveTo(0f, h)
            for (x in 0..160) {
                val u = x / 160.0
                val wave =
                    .115 * kotlin.math.sin(u * 8.6 + i * 2.7) +
                        .035 * kotlin.math.sin(u * 26 + i * 4.0) +
                        .012 * kotlin.math.sin(u * 95 + i * 2.0)
                ridge.lineTo((w * u).toFloat(), h * (.72 + .085 * i - .34 * u + wave).toFloat())
            }
            ridge.lineTo(w, h)
            ridge.close()
            drawPath(ridge, Color(tint))
        }
        drawRect(Brush.horizontalGradient(listOf(Color(0xff173e37), Color(0x00173e37))))
    }
}

@Composable
private fun ShelfScreen(vm: LibraryModel, books: List<Book>, nav: NavHostController) {
    val latest = books.filter { it.downloaded && it.locator != null }.maxByOrNull { it.modified }
    var query by remember { mutableStateOf("") }
    val shown =
        books.filter { it.title.contains(query, true) || it.author.orEmpty().contains(query, true) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "我的书房",
                fontFamily = titleFont(),
                fontSize = 28.sp,
                letterSpacing = 1.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton({ vm.refresh() }, enabled = !vm.busy) { Text("刷新") }
            TextButton({ nav.navigate("settings") }) { Text("设置") }
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (vm.message.isNotBlank())
            Text(
                vm.message,
                Modifier.padding(vertical = 8.dp),
                color = Clay,
                style = MaterialTheme.typography.bodySmall,
            )
        if (books.size >= 6 || query.isNotEmpty()) {
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                placeholder = { Text("搜索书名或作者") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
            )
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            if (latest != null && query.isEmpty()) {
                item("resume") {
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable {
                            nav.navigate("read/" + latest.id)
                        }
                    ) {
                        Landscape(Modifier.matchParentSize())
                        Column(Modifier.padding(21.dp)) {
                            Text(
                                "最近阅读",
                                color = Color(0xffd5e6db),
                                fontSize = 12.sp,
                                letterSpacing = 2.sp,
                            )
                            Text(
                                latest.title,
                                Modifier.fillMaxWidth(.77f).padding(top = 9.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = Color.White,
                                fontFamily = titleFont(),
                                fontSize = 24.sp,
                            )
                            val chapter =
                                remember(latest.locator) {
                                    runCatching {
                                            org.json.JSONObject(latest.locator!!).optString("title")
                                        }
                                        .getOrNull()
                                }
                            Row(
                                Modifier.padding(top = 16.dp).fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    listOfNotNull(
                                            chapter?.takeIf { it.isNotBlank() },
                                            percent(latest.fraction),
                                        )
                                        .joinToString("  ·  "),
                                    Modifier.weight(1f),
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "继续阅读  ›",
                                    color = Color(0xffffdfb6),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
            item("section") {
                Row(
                    Modifier.padding(top = 22.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (query.isEmpty()) "全部图书" else "搜索结果",
                        Modifier.weight(1f),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text("${shown.size} 本", color = Muted, fontSize = 13.sp)
                }
                if (shown.isEmpty() && !vm.busy) {
                    Text(
                        if (query.isNotEmpty()) "没有匹配的图书"
                        else if (vm.options.value.address.isBlank()) "在设置中连接你的书房"
                        else "管理端上传的图书会显示在这里",
                        Modifier.padding(vertical = 36.dp),
                        color = Muted,
                    )
                    if (vm.options.value.address.isBlank())
                        Button({ nav.navigate("settings") }) { Text("连接书房") }
                }
            }
            items(shown, key = { it.id }) { b ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { nav.navigate("detail/" + b.id) }
                        .padding(vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(vm, b, 72)
                    Column(
                        Modifier.weight(1f).padding(start = 17.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            b.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontFamily = titleFont(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            (b.author?.takeIf { it.isNotBlank() } ?: "佚名") +
                                "   ·   " +
                                b.format.uppercase(),
                            fontSize = 13.sp,
                            color = Muted,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (b.downloaded) "已下载" else "未下载",
                                color = if (b.downloaded) Jade else Muted,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (b.locator == null) "未读" else percent(b.fraction),
                                color = Jade,
                                fontSize = 12.sp,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { b.fraction.toFloat() },
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                            trackColor = Color(0xffe8e8e1),
                        )
                    }
                }
                HorizontalDivider(color = Color(0xffe8e6de))
            }
        }
    }
}

@Composable
private fun Cover(vm: LibraryModel, b: Book, width: Int) {
    val shape = RoundedCornerShape(3.dp, 7.dp, 7.dp, 3.dp)
    Box(
        Modifier.width(width.dp).aspectRatio(.70f).shadow(4.dp, shape).clip(shape).background(Jade),
        contentAlignment = Alignment.Center,
    ) {
        Landscape(Modifier.matchParentSize())
        Text(
            b.title.take(10),
            Modifier.padding(9.dp),
            fontSize = (width * .17).sp,
            color = Color.White,
            fontFamily = titleFont(),
        )
        if (b.cover)
            AsyncImage(
                vm.repository.cover(b),
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        Box(
            Modifier.matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0x45000000), Color.Transparent),
                        endX = 12f,
                    )
                )
        )
    }
}

@Composable
private fun Details(vm: LibraryModel, b: Book?, nav: NavHostController) {
    Column(
        Modifier.fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton({ nav.popBackStack() }, Modifier.align(Alignment.Start)) { Text("返回书架") }
        if (b == null) return@Column
        Cover(vm, b, 142)
        Text(
            b.title,
            style = MaterialTheme.typography.headlineMedium,
            fontFamily = titleFont(),
            textAlign = TextAlign.Center,
        )
        Text(
            "${b.author?.takeIf{it.isNotBlank()}?:"佚名"}  ·  ${b.format.uppercase()}  ·  ${String.format(Locale.ROOT,"%.1f",b.bytes/1048576.0)} MB",
            color = Muted,
        )
        Button(
            onClick = { if (b.downloaded) nav.navigate("read/" + b.id) else vm.download(b) },
            enabled = b.downloaded || !vm.busy,
            modifier = Modifier.fillMaxWidth().height(54.dp),
        ) {
            Text(
                if (!b.downloaded) "下载图书" else if (b.locator == null) "开始阅读" else "继续阅读",
                fontSize = 17.sp,
            )
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (vm.message.isNotBlank()) Text(vm.message, color = Clay)
        if (b.locator != null) Text("已读 " + percent(b.fraction), color = Jade)
        Text(
            "轻点屏幕中央打开目录和阅读工具\n轻点两侧或左右滑动翻页",
            style = MaterialTheme.typography.bodyMedium,
            color = Muted,
            textAlign = TextAlign.Center,
        )
        b.description?.takeIf { it.isNotBlank() }?.let { Text(it, lineHeight = 27.sp) }
    }
}

@Composable
private fun Settings(vm: LibraryModel, current: Options, back: () -> Unit) {
    var value by remember(current) { mutableStateOf(current) }
    var confirm by remember { mutableStateOf(false) }
    Column(
        Modifier.safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(back) { Text("返回书架") }
        Text("连接书房", style = MaterialTheme.typography.headlineSmall, fontFamily = titleFont())
        OutlinedTextField(
            value.address,
            { value = value.copy(address = it) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("服务地址") },
            placeholder = { Text("https://books.home") },
        )
        OutlinedTextField(
            value.token,
            { value = value.copy(token = it) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("阅读令牌") },
            visualTransformation = PasswordVisualTransformation(),
        )
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("阅读偏好", style = MaterialTheme.typography.titleLarge, fontFamily = titleFont())
        Preferences(value) { value = it }
        Button(
            {
                vm.save(value, true)
                back()
            },
            Modifier.fillMaxWidth(),
            enabled = value.address.toHttpUrlOrNull() != null && value.token.isNotBlank(),
        ) {
            Text("保存设置")
        }
        TextButton({ confirm = true }) { Text("清理下载缓存", color = Clay) }
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("清理所有下载？") },
            text = { Text("阅读进度会保留，离线阅读前需重新下载。") },
            confirmButton = {
                TextButton({
                    vm.clear()
                    confirm = false
                }) {
                    Text("清理")
                }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        )
}

@Composable
fun Preferences(value: Options, change: (Options) -> Unit) {
    val family = titleFont()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("字号", Modifier.weight(1f))
        TextButton(
            { change(value.copy(size = (value.size - 10).coerceAtLeast(70))) },
            enabled = value.size > 70,
        ) {
            Text("A−", fontSize = 16.sp)
        }
        Text("${value.size}%", Modifier.width(58.dp), textAlign = TextAlign.Center)
        TextButton(
            { change(value.copy(size = (value.size + 10).coerceAtMost(200))) },
            enabled = value.size < 200,
        ) {
            Text("A+", fontSize = 20.sp)
        }
    }
    listOf(listOf("系统", "衬线", "无衬线"), listOf("紧凑", "标准", "宽松"), listOf("白色", "护眼", "夜间"))
        .forEachIndexed { row, labels ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(listOf("字体", "行距", "背景")[row], Modifier.width(42.dp))
                labels.forEachIndexed { i, label ->
                    val leading = listOf(110, 130, 155)
                    val selected =
                        when (row) {
                            0 -> value.font == i
                            1 -> value.leading == leading[i]
                            else -> value.palette == i
                        }
                    val sample = value.copy(palette = i)
                    val colors = MaterialTheme.colorScheme
                    val bg =
                        if (row == 2) sample.paper
                        else if (selected) colors.secondaryContainer else colors.surface
                    val ink =
                        if (row == 2) sample.ink
                        else if (selected) colors.onSecondaryContainer else colors.onSurface
                    Surface(
                        selected = selected,
                        onClick = {
                            change(
                                when (row) {
                                    0 -> value.copy(font = i)
                                    1 -> value.copy(leading = leading[i])
                                    else -> sample
                                }
                            )
                        },
                        modifier = Modifier.weight(1f).padding(vertical = 5.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = bg,
                        contentColor = ink,
                        border =
                            BorderStroke(
                                if (selected) 2.dp else 1.dp,
                                if (selected) colors.primary else colors.outline.copy(alpha = .35f),
                            ),
                    ) {
                        Text(
                            label,
                            Modifier.padding(vertical = 12.dp),
                            textAlign = TextAlign.Center,
                            fontFamily = if (row == 0 && i == 1) family else FontFamily.Default,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }
}
