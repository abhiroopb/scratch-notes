package app.scratchnotes.data.drive

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric supplies the real org.json implementation used by DriveClient.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: DriveClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        client = DriveClient(apiBase = "$base/drive/v3", uploadBase = "$base/upload/drive/v3")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `list builds an escaped query follows pagination and parses appProperties`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"nextPageToken":"page2","files":[{"id":"f1","name":"a.txt","appProperties":{"scratchSyncId":"s1"}}]}"""
            )
        )
        server.enqueue(MockResponse().setBody("""{"files":[{"id":"f2","name":"b.txt"}]}"""))

        val files = client.list("tok", "parent'1", mimeType = "text/plain", name = "it's")

        assertEquals(listOf("f1", "f2"), files.map { it.id })
        assertEquals(mapOf("scratchSyncId" to "s1"), files[0].appProperties)
        assertTrue(files[1].appProperties.isEmpty())

        val first = server.takeRequest()
        assertEquals("Bearer tok", first.getHeader("Authorization"))
        val q = first.requestUrl!!.queryParameter("q")!!
        assertTrue(q.contains("""'parent\'1' in parents"""))
        assertTrue(q.contains("""name = 'it\'s'"""))
        assertTrue(q.contains("mimeType = 'text/plain'"))
        assertTrue(q.contains("trashed = false"))
        val second = server.takeRequest()
        assertEquals("page2", second.requestUrl!!.queryParameter("pageToken"))
    }

    @Test
    fun `createFile sends multipart metadata plus content`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"new1","name":"n.txt"}"""))

        val f = client.createFile(
            "tok", "n.txt", "text/plain", "hello".toByteArray(), "parent1",
            appProperties = mapOf("scratchSyncId" to "s9"),
        )

        assertEquals("new1", f.id)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertTrue(req.path!!.startsWith("/upload/drive/v3/files"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("multipart/related"))
        val body = req.body.readUtf8()
        assertTrue(body.contains(""""name":"n.txt""""))
        assertTrue(body.contains(""""parents":["parent1"]"""))
        assertTrue(body.contains(""""scratchSyncId":"s9""""))
        assertTrue(body.contains("hello"))
    }

    @Test
    fun `createFile with contentMimeType asks Drive to convert markdown to a Doc`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"doc1","name":"My note"}"""))

        client.createFile(
            "tok", "My note", DriveApi.DOC_MIME, "# Hello".toByteArray(), "parent1",
            contentMimeType = DriveApi.MARKDOWN_MIME,
        )

        val body = server.takeRequest().body.readUtf8()
        // Metadata targets a Google Doc while the uploaded part is markdown.
        // (org.json escapes "/" as "\/" when serializing.)
        assertTrue(body.contains(""""mimeType":"${DriveApi.DOC_MIME.replace("/", "\\/")}""""))
        assertTrue(body.contains("Content-Type: ${DriveApi.MARKDOWN_MIME}"))
        assertTrue(body.contains("# Hello"))
    }

    @Test
    fun `updateFile PATCHes via method override and omits name when null`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":"f1","name":"same.txt"}"""))

        client.updateFile("tok", "f1", name = null, mimeType = "text/plain", content = "v2".toByteArray())

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("PATCH", req.getHeader("X-HTTP-Method-Override"))
        assertTrue(req.path!!.startsWith("/upload/drive/v3/files/f1"))
        val body = req.body.readUtf8()
        assertFalse(body.contains(""""name""""))
        assertTrue(body.contains("v2"))
    }

    @Test
    fun `download returns raw bytes`() = runTest {
        server.enqueue(MockResponse().setBody("raw-content"))
        val bytes = client.download("tok", "f1")
        assertEquals("raw-content", bytes.toString(Charsets.UTF_8))
        val req = server.takeRequest()
        assertEquals("alt=media", req.requestUrl!!.query)
    }

    @Test
    fun `delete tolerates 404 but surfaces other failures`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        client.delete("tok", "gone") // should not throw

        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"rate limited"}}"""))
        try {
            client.delete("tok", "f2")
            fail("Expected DriveException")
        } catch (e: DriveException) {
            assertEquals(403, e.code)
            assertEquals("rate limited", e.message)
        }
    }

    @Test
    fun `error responses surface the Drive error message`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody("""{"error":{"message":"Invalid Credentials"}}""")
        )
        try {
            client.list("tok", null)
            fail("Expected DriveException")
        } catch (e: DriveException) {
            assertEquals(401, e.code)
            assertEquals("Invalid Credentials", e.message)
        }
    }
}
