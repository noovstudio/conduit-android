package app.conduit.android.ui

import app.conduit.android.data.Attachment
import app.conduit.android.data.AttachmentKind
import app.conduit.android.data.ChatIds
import app.conduit.android.net.RpcSocketClosedException
import app.conduit.android.proto.ChatMessage
import app.conduit.android.proto.Role
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A failed message with files is retried with them, or stays with the reason. */
@OptIn(ExperimentalCoroutinesApi::class)
class RetryWithFilesTest {

    private val dispatcher = StandardTestDispatcher()
    private val live = "live-1"
    private val ids = ChatIds(live, "stored-1")

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        HeldSends.clear()
    }
    @After fun tearDown() { Dispatchers.resetMain() }

    /** Hermes with these files, by path, and the message saved as row 7. */
    private class Host(val fake: FakeConnection, val files: Map<String, String> = emptyMap()) : ConduitConnection by fake {
        val resent = mutableListOf<Triple<String, String, Long>>()
        var error: Throwable? = null
        override suspend fun downloadGatewayFile(path: String, destination: File, profile: String?): Boolean {
            destination.writeText(files[path] ?: return false)
            return true
        }
        override suspend fun newestPromptRow(id: String, text: String): Long? = 7L.takeIf { text == "look" }
        override suspend fun resend(id: String, text: String, images: List<String>, row: Long) {
            error?.let { throw it }
            resent += Triple(id, text, row)
        }
    }

    private fun withFile(uri: String) = listOf(
        ChatMessage("u1", Role.User, "look", attachments = listOf(Attachment("f", "notes.txt", uri, "text/plain", AttachmentKind.Document))),
        ChatMessage("a1", Role.Assistant, "half"),
    )

    private fun sentFile(conn: FakeConnection) = String(Base64.getDecoder().decode(conn.attachFileCalls.single().dataUrl.substringAfter(',')))

    @Test
    fun `Retry sends a file of this phone again and leaves the draft alone`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val file = File.createTempFile("notes", ".txt").apply { writeText("from the phone"); deleteOnExit() }
        val host = Host(conn)
        val vm = ChatViewModel(host, ids, withFile(file.toURI().toString()), ioDispatcher = dispatcher)
        advanceUntilIdle()
        vm.onComposerChange("next question")
        vm.retry("a1")
        vm.retry("a1")
        advanceUntilIdle()
        assertEquals("from the phone", sentFile(conn))
        assertEquals(listOf(Triple(live, "@file:/staged/file.txt\n\nlook", 7L)), host.resent)
        assertTrue(conn.retryCalls.isEmpty() && conn.sendCalls.isEmpty())
        assertEquals("next question", vm.composer.value)
        assertEquals(listOf("notes.txt"), vm.state.value.messages.single().attachments.map { it.name })
    }

    @Test
    fun `Retry fetches a file only Hermes has`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val host = Host(conn, mapOf("/no/such/home/attachments/notes.txt" to "from Hermes"))
        val vm = ChatViewModel(host, ids, withFile("/no/such/home/attachments/notes.txt"), ioDispatcher = dispatcher)
        advanceUntilIdle()
        vm.retry("a1")
        advanceUntilIdle()
        assertEquals("from Hermes", sentFile(conn))
        assertEquals(listOf(Triple(live, "@file:/staged/file.txt\n\nlook", 7L)), host.resent)
    }

    @Test
    fun `Retry names a file that is gone and keeps the message`() = runTest(dispatcher) {
        for (uri in listOf("/no/such/notes.txt", "file:///no/such/notes.txt", "")) {
            val conn = FakeConnection()
            val vm = ChatViewModel(Host(conn), ids, withFile(uri), ioDispatcher = dispatcher)
            advanceUntilIdle()
            vm.retry("a1")
            advanceUntilIdle()
            val error = vm.state.value.error.orEmpty()
            assertTrue(error, "notes.txt wasn't found on this phone or in Hermes" in error)
            assertTrue(conn.retryCalls.isEmpty())
            assertEquals(2, vm.state.value.messages.size)
        }
    }

    @Test
    fun `a Retry with files that fails leaves the message where it was, to be retried`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val host = Host(conn, mapOf("/no/such/notes.txt" to "from Hermes"))
        val vm = ChatViewModel(host, ids, withFile("/no/such/notes.txt"), ioDispatcher = dispatcher)
        advanceUntilIdle()
        host.error = RpcSocketClosedException("socket closed: reset")
        vm.retry("a1")
        advanceUntilIdle()
        assertEquals(listOf("u1", "a1"), vm.state.value.messages.map { it.id })
        assertTrue(vm.state.value.error.orEmpty().isNotBlank())
        assertEquals("", vm.composer.value)
        host.error = null
        vm.retry("a1")
        advanceUntilIdle()
        assertEquals(1, host.resent.size)
    }
}
