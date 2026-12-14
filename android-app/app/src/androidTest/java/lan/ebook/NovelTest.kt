package lan.ebook

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.json.JSONObject

class NovelTest {
 @get:Rule val ui=createAndroidComposeRule<MainActivity>()
 @Test fun books(){
    val args=InstrumentationRegistry.getArguments()
    val server=args.getString("novelServer")
    Assume.assumeTrue(server!=null)
    val repo=(ui.activity.application as LibraryApp).repository
    val rows=runBlocking{
        repo.configure(Options(server!!,args.getString("token")!!))
        repo.refresh()
        repo.books.first().also{list-> list.forEach{if(!it.downloaded)repo.download(it)}}
    }
    Assert.assertEquals(2,rows.size)
    for(b in rows){
        val novel=checkNotNull(readNovel(repo.file(b)))
        val count=novel.chapters.count{it.label.startsWith("第") && !it.volume}
        Assert.assertTrue(count>100)
        for(p in novel.chapters) Assert.assertEquals(p.offset,novel.restore(novel.locator(p.offset,.5),.5))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(b.title))
        ui.onAllNodesWithText(b.title).onLast().performClick()
        ui.waitUntil(5000){ui.onAllNodesWithText("阅读",substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(hasText("阅读",substring=true) and hasClickAction()).performClick()
        ui.waitUntil(20000){ui.onAllNodesWithTag("novel").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("目录").assertDoesNotExist()
        ui.onNodeWithTag("novel").performTouchInput{click()}
        ui.onNodeWithText("目录").performClick()
        val p=novel.chapters[novel.chapters.size/2]
        ui.onNodeWithText("搜索章节").performTextInput(p.label)
        ui.onAllNodesWithText(p.label).onLast().performClick()
        ui.waitForIdle();Thread.sleep(400)
        ui.onNodeWithTag("novel").performTouchInput{swipeLeft(startX=width*0.8f,endX=width*0.15f)}
        ui.waitForIdle()
        Thread.sleep(500)
        val current=runBlocking {repo.books.first().single{it.id==b.id}}
        Assert.assertTrue(current.fraction in .15.. .85)
        val offset=JSONObject(current.locator!!).getJSONObject("locations").getInt("textOffset")
        Assert.assertTrue("offset=$offset vs chapter start ${p.offset}",offset>p.offset)
        ui.onNodeWithTag("novel").performTouchInput{click()}
        ui.onNodeWithText("排版").performClick()
        ui.onNodeWithText("衬线").performScrollTo().performClick()
        ui.onNodeWithText("护眼").performScrollTo().performClick()
        ui.onNodeWithText("A+").performScrollTo().performClick()
        ui.waitUntil(4000){ui.onAllNodesWithText("110%").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodesWithText("120%").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("完成").performScrollTo().performClick()
        ui.onNodeWithTag("novel").performTouchInput{click()}
        ui.onNodeWithText("返回").performClick()
        ui.onNodeWithText("返回书架").performClick()
        runBlocking {repo.flush()}
        val saved=runBlocking{repo.books.first().single{it.id==b.id}}
        Assert.assertEquals(current.fraction,saved.fraction,0.001)
        ui.onAllNodesWithText(b.title).onLast().performClick()
        ui.onNodeWithText("继续阅读").performClick()
        ui.waitUntil(15000){ui.onAllNodesWithTag("novel").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("novel").performTouchInput{click()}
        ui.onNodeWithText(percent(saved.fraction)).assertExists()
        ui.onNodeWithText("返回").performClick()
        ui.onNodeWithText("返回书架").performClick()
    }
 }
}
