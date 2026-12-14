package lan.ebook

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException

class ApiTest {
    @Test
    fun connection() = runTest {
        MockWebServer().use { server ->
            server.start()
            val api = connect(server.url("/").toString(), "demo")
            server.enqueue(MockResponse().setBody("[]"))
            assertTrue(api.list(0).isEmpty())
            val request = server.takeRequest()
            assertEquals("Bearer demo", request.getHeader("Authorization"))
            assertEquals("/api/v1/books?offset=0&limit=100", request.path)
            server.enqueue(MockResponse().setBody("null"))
            assertNull(api.progress("first"))
            server.enqueue(MockResponse().setResponseCode(401))
            val error = runCatching { api.detail("a") }.exceptionOrNull()
            assertEquals(401, (error as HttpException).code())
            server.enqueue(MockResponse().setBody("tail").setResponseCode(206))
            assertEquals("tail", api.download("a", "bytes=4-", "etag").body()!!.string())
            server.takeRequest()
            server.takeRequest()
            assertEquals("bytes=4-", server.takeRequest().getHeader("Range"))
        }
    }

    @Test
    fun offlineConflict() {
        val position =
            Position(buildJsonObject { put("href", "chapter") }, .5, "2026-01-01T00:00:00Z")
        val item =
            Volume(
                "1d9a0942-d137-42d7-a39d-8a3fbab97625",
                "title",
                null,
                null,
                "epub",
                2048,
                "a".repeat(64),
                null,
                position,
            )
        val old = merge(item, null, "server")
        val local = old.copy(fraction = .1, dirty = true, modified = old.modified + 1)
        assertEquals(local, merge(item, local, "server"))
        assertEquals(old, merge(item, local.copy(modified = old.modified), "server"))
    }

    @Test
    fun serverChangeAndTimeout() = runTest {
        MockWebServer().use { server ->
            server.start()
            val client =
                okhttp3.OkHttpClient.Builder()
                    .readTimeout(250, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build()
            val api = connect(server.url("/second/").toString(), "new", client)
            server.enqueue(
                MockResponse()
                    .setResponseCode(404)
                    .setBody("""{"code":"NOT_FOUND","detail":"无图书","request_id":"r"}""")
            )
            val failure = runCatching { api.detail("missing") }.exceptionOrNull() as HttpException
            assertEquals("无图书", failure.explanation())
            assertEquals("/second/api/v1/books/missing", server.takeRequest().path)
            server.enqueue(
                MockResponse().setBody("[]").setBodyDelay(1, java.util.concurrent.TimeUnit.SECONDS)
            )
            assertTrue(runCatching { api.list(0) }.exceptionOrNull() is java.io.IOException)
        }
    }
}
