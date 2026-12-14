package lan.ebook

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.*
import org.readium.r2.navigator.VisualNavigator

/** Requires an isolated server seeded with all six formats. */
class LiveTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun showTools() {
        ui.onNodeWithTag("reader").performTouchInput { click() }
        ui.waitUntil(4000) { ui.onAllNodesWithText("下页").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun offline() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("offline") == "true")
        val repo = (ui.activity.application as LibraryApp).repository
        val rows = runBlocking { repo.books.first() }
        Assert.assertEquals(6, rows.size)
        for (b in rows.filter { it.format == "pdf" || it.title.endsWith("epub") }) {
            Assert.assertTrue(b.downloaded)
            Assert.assertNotNull(b.locator)
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(b.title))
            ui.onAllNodesWithText(b.title).onLast().performClick()
            ui.onNodeWithText("继续阅读").performClick()
            ui.waitUntil(10000) {
                ui.activity.supportFragmentManager.findFragmentByTag("reader") is VisualNavigator
            }
            Thread.sleep(1300)
            showTools()
            ui.onNodeWithText("下页").performClick()
            Thread.sleep(1000)
            ui.onNodeWithText("返回").performClick()
            ui.onNodeWithText("返回书架").performClick()
            Assert.assertTrue(runBlocking { repo.books.first().single { it.id == b.id }.dirty })
        }
    }

    @Test
    fun allFormats() {
        val args = InstrumentationRegistry.getArguments()
        val address = args.getString("address")
        val token = args.getString("token")
        Assume.assumeTrue(address != null && token != null)
        val repo = (ui.activity.application as LibraryApp).repository
        val volumes = runBlocking {
            repo.configure(Options(address!!, token!!))
            repo.refresh()
            repo.books.first().also { items ->
                Assert.assertEquals(6, items.size)
                val previous = items.associate { it.id to it.locator }
                repo.clear()
                Assert.assertTrue(
                    repo.books.first().all { !it.downloaded && previous[it.id] == it.locator }
                )
                for (b in items) {
                    val f = repo.file(b)
                    f.parentFile!!.mkdirs()
                    val bytes =
                        connect(address, token)
                            .download(b.id, "bytes=0-2047", null)
                            .body()!!
                            .bytes()
                    java.io.File(f.path + ".part").writeBytes(bytes)
                    Assert.assertFalse(f.exists())
                    repo.download(b)
                    Assert.assertEquals(b.sha, sha256(f))
                }
            }
        }
        for (book in volumes) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(book.title))
            ui.onAllNodesWithText(book.title).onLast().performClick()
            ui.waitUntil(5000) {
                ui.onAllNodesWithText("阅读", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(if (book.locator == null) "开始阅读" else "继续阅读").performClick()
            if (!book.title.endsWith("txt"))
                ui.waitUntil(15000) {
                    ui.activity.supportFragmentManager.findFragmentByTag("reader") is
                        VisualNavigator
                }
            Thread.sleep(1800)
            showTools()
            if (book.format == "pdf") ui.onNodeWithText("排版").assertDoesNotExist()
            else {
                ui.onNodeWithText("排版").performClick()
                ui.onNodeWithText("护眼").performClick()
                ui.onNodeWithText("衬线").performClick()
                ui.onNodeWithText("完成").performClick()
                showTools()
            }
            ui.onNodeWithText("下页").performClick()
            Thread.sleep(900)
            ui.onNodeWithText("返回").performClick()
            ui.onNodeWithText("返回书架").performClick()
            runBlocking {
                repo.flush()
                val saved = connect(address!!, token!!).progress(book.id)
                Assert.assertNotNull(book.title, saved)
                Assert.assertTrue(saved!!.locator.containsKey("href"))
            }
        }
    }
}
