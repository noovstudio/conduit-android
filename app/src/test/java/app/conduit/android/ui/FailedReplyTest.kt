package app.conduit.android.ui

import app.conduit.android.data.ChatIds
import app.conduit.android.data.ChatReducer
import app.conduit.android.data.ChatState
import app.conduit.android.data.ConnectionStatus
import app.conduit.android.data.Resumed
import app.conduit.android.net.RpcSocketClosedException
import app.conduit.android.net.SocketState
import app.conduit.android.proto.ChatMessage
import app.conduit.android.proto.Parse
import app.conduit.android.proto.Role
import app.conduit.android.proto.StreamEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A failed reply says why, keeps what was written, shows nothing raw and is retried once.
 * The frames are what Hermes sent for a 503 and for an answer that was cut off. Rows are read through
 * toString, so this file also compiles on the code before the fix.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FailedReplyTest {

    private val dispatcher = StandardTestDispatcher()
    private val live = "live-1"
    private val ids = ChatIds(live, "stored-1")
    private val raw = "HTTP 503: http://10.9.8.7:1234 key sk-abc123"
    private val asked = ChatState(listOf(ChatMessage("u", Role.User, "count")), busy = true)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        HeldSends.clear()
    }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun event(type: String, payload: String): StreamEvent =
        Parse.event(Json.parseToJsonElement("""{"type":"$type","session_id":"$live","payload":$payload}""").jsonObject)!!

    private fun failed(text: String, code: String, more: String = "") = event(
        "message.complete",
        """{"text":"$text","status":"error","error":"$raw"$more,"error_surface":{"layer":"provider","code":"$code","retryable":true}}""",
    )

    private fun ChatState.then(vararg events: StreamEvent) = events.fold(this) { s, e -> ChatReducer.reduce(s, ids, e) }

    private fun assertNothingRaw(s: ChatState) =
        listOf("10.9.8.7", "sk-abc", "503").forEach { assertFalse("$it is shown: $s", it in s.toString()) }

    @Test
    fun `a server failure shows its reason and not the raw error`() {
        val s = asked.then(StreamEvent.MessageStart(live), failed("custom was overloaded. Provider said: $raw", "overloaded"))
        assertNothingRaw(s)
        assertEquals("", s.messages.last().text)
        assertTrue(s.toString(), "kind=Outage" in s.messages.last().toString())
        assertFalse(s.busy)
    }

    @Test
    fun `a reply that fails halfway keeps its words`() {
        val begun = asked.then(StreamEvent.MessageStart(live), StreamEvent.MessageDelta(live, "w01 w02 "), StreamEvent.MessageDelta(live, "w01 w02 "))
        val kept = begun.then(failed("w01 w02", "truncated", ""","partial":true"""))
        assertEquals("w01 w02", kept.messages.last().text)
        assertTrue(kept.toString(), "kind=Outage" in kept.messages.last().toString())

        val rawText = asked.then(StreamEvent.MessageStart(live), StreamEvent.MessageDelta(live, "w01 w02"), failed("Provider said: $raw", "timeout"))
        assertEquals("w01 w02", rawText.messages.last().text)
        assertNothingRaw(rawText)
    }

    @Test
    fun `a turn that fails after a reply keeps that reply and says why below it`() {
        val s = asked.then(
            StreamEvent.MessageStart(live, "t"), StreamEvent.MessageDelta(live, "Looking.", "t"), StreamEvent.MessageInterim(live, "Looking.", "t"),
            StreamEvent.ToolStart(live, "terminal", "ls", "tool-1"), StreamEvent.ToolComplete(live, "terminal", "ok", "tool-1"),
            StreamEvent.MessageDelta(live, "\n\nw01 w02", "t"), failed("Looking.\\n\\nw01 w02", "truncated", ""","partial":true"""),
        )
        assertEquals(listOf("count", "Looking.", "w01 w02"), s.messages.map { it.text })
        assertEquals(listOf(false, false, true), s.messages.map { "kind=Outage" in it.toString() })
    }

    @Test
    fun `a reply cut off and asked for again is shown once`() {
        val s = asked.then(
            StreamEvent.MessageStart(live, "t"), StreamEvent.ReasoningDelta(live, "Counting."), StreamEvent.MessageDelta(live, "w01 w02 ", "t"),
            StreamEvent.ReasoningDelta(live, " Again."), StreamEvent.MessageDelta(live, "w01 w02 ", "t"),
            failed("w01 w02", "truncated", ""","partial":true"""),
        )
        assertEquals(listOf("count", "w01 w02"), s.messages.map { it.text })
        assertEquals("Counting. Again.", s.messages.last().reasoning)
    }

    @Test
    fun `an error event shows nothing raw`() {
        val s = asked.then(event("error", """{"message":"$raw"}"""))
        assertNothingRaw(s)
        assertFalse(s.error.isNullOrBlank())
    }

    private fun transcript() = listOf(
        ChatMessage("u1", Role.User, "first"),
        ChatMessage("a1", Role.Assistant, "one"),
        ChatMessage("u2", Role.User, "second"),
        ChatMessage("a2", Role.Assistant, "two"),
    )

    @Test
    fun `two quick taps on Retry send the message once`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()
        vm.retry("a2")
        vm.retry("a2")
        advanceUntilIdle()
        assertEquals(listOf(live), conn.retryCalls)
        assertEquals(listOf(live to "second"), conn.sendCalls)
    }

    @Test
    fun `a Retry whose answer is lost says so, sends nothing and is not undone twice`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()
        conn.retryError = RpcSocketClosedException("socket closed: reset")
        conn.state.value = SocketState.Closed
        vm.retry("a2")
        advanceUntilIdle()
        assertFalse(vm.state.value.error.isNullOrBlank())
        assertEquals("second", vm.composer.value)
        vm.retry("a2")
        advanceUntilIdle()
        assertEquals(1, conn.retryCalls.size)
        assertTrue(conn.sendCalls.isEmpty())
    }

    @Test
    fun `a Retry that never left the phone can be tapped again`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()
        conn.retryError = RpcSocketClosedException("socket is not open")
        vm.retry("a2")
        advanceUntilIdle()
        assertFalse(vm.state.value.error.isNullOrBlank())
        assertEquals(4, vm.state.value.messages.size)
        conn.retryError = null
        vm.retry("a2")
        advanceUntilIdle()
        assertEquals(listOf(live to "second"), conn.sendCalls)
    }

    @Test
    fun `a second tap while the new reply runs is ignored without an error`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()
        vm.retry("a2")
        advanceUntilIdle()
        assertTrue(vm.state.value.busy)
        vm.retry("a2")
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertEquals(1, conn.sendCalls.size)
    }

    @Test
    fun `asking to wait for the reply goes away when the reply is done`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val waiting = transcript() + ChatMessage("u3", Role.User, "third", pending = true)
        val vm = ChatViewModel(conn, ids, waiting)
        advanceUntilIdle()
        vm.retry("a2")
        advanceUntilIdle()
        assertEquals("Wait for the reply to finish", vm.state.value.error)
        conn.events.emit(StreamEvent.MessageStart(live))
        conn.events.emit(event("message.complete", """{"text":"three","status":"complete"}"""))
        advanceUntilIdle()
        assertNull(vm.state.value.error)
    }

    @Test
    fun `a Retry tapped while the chat is read again goes out once it is read`() = runTest(dispatcher) {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()
        val answer = CompletableDeferred<Unit>()
        conn.resumeHandler = { _, _ ->
            answer.await()
            Resumed(ids, transcript().map { it.copy(id = "host-" + it.id) }, false)
        }
        vm.refresh()
        runCurrent()
        vm.retry("a2")
        vm.retry("a2")
        runCurrent()
        assertTrue(conn.retryCalls.isEmpty())
        answer.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, conn.retryCalls.size)
        assertEquals(listOf(live to "second"), conn.sendCalls)
    }

    @Test
    fun `a Retry tapped while reconnecting goes out once the chat is read`() = runTest(dispatcher) {
        for (newer in listOf(emptyList(), listOf(ChatMessage("u3", Role.User, "third")))) {
            val conn = FakeConnection()
            val vm = ChatViewModel(conn, ids, transcript())
            advanceUntilIdle()
            conn.resumeHandler = { _, _ -> Resumed(ids, (transcript() + newer).map { it.copy(id = "host-" + it.id) }, false) }
            conn.state.value = SocketState.Connecting
            conn.status.value = ConnectionStatus(recovering = true)
            conn.retryError = RpcSocketClosedException("socket is not open")
            vm.retry("a2")
            vm.retry("a2")
            advanceUntilIdle()
            assertTrue(conn.sendCalls.isEmpty())
            conn.retryError = null
            conn.state.value = SocketState.Open
            conn.status.value = ConnectionStatus(connected = true)
            conn.reconnected.emit(Unit)
            advanceUntilIdle()
            conn.reconnected.emit(Unit)
            advanceUntilIdle()
            // Once, and not at all when a newer message came in from elsewhere.
            assertEquals(if (newer.isEmpty()) listOf(live to "second") else emptyList(), conn.sendCalls)
            assertNull(vm.state.value.error)
        }
    }
}
