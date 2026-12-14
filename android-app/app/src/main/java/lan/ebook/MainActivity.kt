package lan.ebook

import android.os.Bundle
import androidx.activity.compose.setContent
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.*
import coil3.compose.AsyncImage
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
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
                message = if (e.code() == 401) "请检查阅读令牌" else "请求失败（${e.code()}）"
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
        setContent {
            MaterialTheme(
                colorScheme =
                    lightColorScheme(
                        primary = Color(0xff196052),
                        background = Color(0xfff8f7f1),
                        surface = Color(0xfff8f7f1),
                        secondaryContainer = Color(0xffd9ebe4),
                    )
            ) {
                val nav = rememberNavController()
                val books by vm.books.collectAsStateWithLifecycle()
                val options by vm.options.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding()) {
                        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (vm.message.isNotBlank()) Text(vm.message, Modifier.padding(12.dp))
                        NavHost(nav, startDestination = "shelf") {
                            composable("shelf") {
                                LaunchedEffect(options.address) { vm.refresh() }
                                Column(Modifier.padding(horizontal = 20.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "我的书房",
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.headlineSmall,
                                        )
                                        TextButton({ vm.refresh() }) { Text("刷新") }
                                        TextButton({ nav.navigate("settings") }) { Text("设置") }
                                    }
                                    Text(
                                        "共 ${books.size} 本    ·    已下载 ${books.count { it.downloaded }} 本",
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    if (books.isEmpty() && !vm.busy) {
                                        Spacer(Modifier.height(64.dp))
                                        Text(
                                            if (options.address.isEmpty()) "在设置中连接你的书房"
                                            else "暂无可阅读图书"
                                        )
                                    }
                                    LazyColumn {
                                        items(books, key = { it.id }) { b ->
                                            Row(
                                                Modifier.fillMaxWidth()
                                                    .clickable { nav.navigate("detail/" + b.id) }
                                                    .padding(vertical = 16.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Cover(vm, b)
                                                Column(
                                                    Modifier.padding(start = 16.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        b.title,
                                                        style = MaterialTheme.typography.titleLarge,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        b.author ?: "佚名",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                    )
                                                    Text(
                                                        (if (b.downloaded) "已下载" else "未下载") +
                                                            "  ·  ${(b.fraction*100).toInt()}%",
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                    LinearProgressIndicator(
                                                        progress = { b.fraction.toFloat() }
                                                    )
                                                }
                                            }
                                            HorizontalDivider()
                                        }
                                    }
                                }
                            }
                            composable("settings") { Settings(vm, options) { nav.popBackStack() } }
                            composable("detail/{id}") { entry ->
                                val id = entry.arguments?.getString("id")!!
                                val b = books.find { it.id == id }
                                LaunchedEffect(id) { vm.refresh(id) }
                                Column(
                                    Modifier.verticalScroll(rememberScrollState())
                                        .fillMaxWidth()
                                        .padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                ) {
                                    TextButton(
                                        { nav.popBackStack() },
                                        Modifier.align(Alignment.Start),
                                    ) {
                                        Text("返回书架")
                                    }
                                    if (b != null) {
                                        Cover(vm, b, 160)
                                        Text(
                                            b.title,
                                            style = MaterialTheme.typography.headlineMedium,
                                        )
                                        Text(b.author ?: "佚名")
                                        Text(
                                            "${b.format.uppercase()}  ·  ${b.bytes/1024} KB  ·  已读 ${(b.fraction*100).toInt()}%"
                                        )
                                        Button(
                                            onClick = {
                                                if (b.downloaded) nav.navigate("read/" + b.id)
                                                else vm.download(b)
                                            },
                                            enabled = b.downloaded || !vm.busy,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                if (!b.downloaded) "下载图书"
                                                else if (b.locator == null) "开始阅读" else "继续阅读"
                                            )
                                        }
                                        b.description?.let { Text(it) }
                                    }
                                }
                            }
                            composable("read/{id}") { entry ->
                                val b = books.find { it.id == entry.arguments?.getString("id") }
                                if (b != null)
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

@Composable
private fun Cover(vm: LibraryModel, b: Book, width: Int = 76) {
    Box(
        Modifier.width(width.dp)
            .aspectRatio(.70f)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xff28554c)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            b.title.take(10),
            Modifier.padding(8.dp),
            color = Color.White,
            fontFamily = FontFamily.Serif,
        )
        if (b.cover && !vm.busy)
            AsyncImage(
                vm.repository.cover(b),
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
    }
}

@Composable
private fun Settings(vm: LibraryModel, current: Options, back: () -> Unit) {
    var value by remember(current) { mutableStateOf(current) }
    var confirm by remember { mutableStateOf(false) }
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(back) { Text("返回书架") }
        Text("连接书房", style = MaterialTheme.typography.headlineSmall)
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
        TextButton({ confirm = true }) { Text("清理下载缓存") }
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
    Text("字号  ${value.size}%")
    Slider(
        value.size.toFloat(),
        { change(value.copy(size = it.toInt())) },
        valueRange = 70f..200f,
        steps = 12,
    )
    listOf(listOf("系统", "衬线", "无衬线"), listOf("白色", "护眼", "夜间")).forEachIndexed { row, labels ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            labels.forEachIndexed { index, label ->
                FilterChip(
                    selected = index == if (row == 0) value.font else value.palette,
                    onClick = {
                        change(
                            if (row == 0) value.copy(font = index) else value.copy(palette = index)
                        )
                    },
                    label = { Text(label) },
                )
            }
        }
    }
}
