package lan.ebook

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*

class LibraryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun settings() {
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("护眼").performScrollTo().performClick()
        ui.onNodeWithText("护眼").assertIsSelected()
        ui.onNodeWithText("返回书架").performScrollTo().performClick()
        ui.onNodeWithText("我的书房").assertIsDisplayed()
    }

    @Test
    fun preservesPendingChanges() = runBlocking {
        val db =
            Room.inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    Library::class.java,
                )
                .build()
        try {
            val dao = db.shelf()
            val book = Book("one", "一本书", null, null, "epub", 256, "hash", false, server = "lan")
            dao.upsert(book)
            dao.moved("one", "old", .2, 1)
            dao.moved("one", "new", .4, 2)
            dao.synced("one", 1, "old", .2, 3)
            Assert.assertEquals("new", dao.pending("lan").single().locator)
            Assert.assertTrue(dao.observe("lan").first().single().dirty)
            dao.synced("one", 2, "new", .4, 4)
            Assert.assertTrue(dao.pending("lan").isEmpty())
        } finally {
            db.close()
        }
    }
}
