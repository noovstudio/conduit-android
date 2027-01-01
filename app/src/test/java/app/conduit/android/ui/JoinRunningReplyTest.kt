package app.conduit.android.ui

import app.conduit.android.data.ChatIds
import app.conduit.android.data.Resumed
import app.conduit.android.proto.ChatMessage
import app.conduit.android.proto.Parse
import app.conduit.android.proto.Role
import app.conduit.android.proto.StreamEvent
import app.conduit.android.proto.ToolStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A reply joined at any point shows from its start, goes on growing and ends as Hermes saved it. */
@OptIn(ExperimentalCoroutinesApi::class)
class JoinRunningReplyTest {

    private val live = "live-1"
    private val ids = ChatIds(live, "stored-1")
    private val step = "I'll read the lease first."
    private val answer = "It runs until May. Rent is due on the first."

    /** One turn as Hermes sends it: a worded step, its tool, then the answer after a paragraph break. */
    private val turn: List<StreamEvent> = buildList {
        add(StreamEvent.MessageStart(live, "t"))
        step.chunked(9).forEachIndexed { i, words -> add(StreamEvent.MessageDelta(live, words, "t", turnOffset = i * 9)) }
        add(StreamEvent.MessageInterim(live, step, "t"))
        add(StreamEvent.ToolStart(live, "read_file", "lease", "tool-1"))
        add(StreamEvent.ToolComplete(live, "read_file", "ok", "tool-1"))
        ("\n\n" + answer).chunked(9).forEach { add(StreamEvent.MessageDelta(live, it, "t")) }
        add(StreamEvent.MessageComplete(live, null, answer))
    }

    private fun streamed(count: Int) =
        turn.take(count).filterIsInstance<StreamEvent.MessageDelta>().joinToString("") { it.text }

    /** What `session.resume` answers once [count] events of the turn went out. */
    private fun answerAfter(count: Int): Resumed {
        val sent = turn.take(count)
        val done = count == turn.size
        val tool = ToolStep("tool-1", "read_file", "lease", "ok", done = true)
        val reply = ChatMessage(
            id = "a",
            role = Role.Assistant,
            text = if (done) "$step\n\n$answer" else step,
            tools = if (sent.any { it is StreamEvent.ToolComplete }) listOf(tool) else emptyList(),
        )
        val earlier = listOf(
            ChatMessage("u0", Role.User, "hi"),
            ChatMessage("a0", Role.Assistant, "Hello."),
            ChatMessage("u", Role.User, "read it"),
        )
        return Resumed(
            ids,
            if (sent.any { it is StreamEvent.MessageInterim }) earlier + reply else earlier,
            running = !done,
            inflight = if (done) null else streamed(count),
        )
    }

    private fun words(text: String) = text.filterNot { it.isWhitespace() }

    /**
     * Hermes answers the resume after [asked] events. By the time the phone has the answer it
     * also got the events from [early] up to [arrived], so some of them twice.
     */
    private suspend fun TestScope.verify(
        label: String, early: Int, asked: Int, arrived: Int, conn: FakeConnection, join: () -> ChatViewModel,
    ) {
        conn.resumeHandler = { _, _ ->
            yield()
            turn.subList(early, arrived).forEach { conn.events.emit(it) }
            yield()
            answerAfter(asked)
        }
        val vm = join()
        advanceUntilIdle()
        fun reply(): ChatMessage? {
            val replies = vm.state.value.messages.drop(3)
            assertTrue("$label: $replies", replies.size <= 1)
            return replies.firstOrNull()
        }
        assertEquals("$label, halfway", words(streamed(arrived)), words(reply()?.text.orEmpty()))
        turn.drop(arrived).forEach { conn.events.emit(it) }
        advanceUntilIdle()
        assertEquals("$label, finished", "$step\n\n$answer", reply()?.text)
        assertEquals(label, listOf("tool-1"), reply()?.tools?.map { it.id })
        assertFalse(label, vm.state.value.busy || vm.state.value.streaming)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        HeldSends.clear()
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a chat opened at any point of a reply`() = runTest {
        for (asked in 0..turn.size) for (arrived in asked..turn.size) for (early in setOf(asked, maxOf(0, asked - 3), 0)) {
            val conn = FakeConnection()
            verify("opened $early/$asked/$arrived", early, asked, arrived, conn) { ChatViewModel.forStored(conn, ids.stored) }
        }
    }

    @Test
    fun `a chat that reconnects or refreshes at any point of a reply`() = runTest {
        for (seen in 0..turn.size step 3) for (asked in seen..turn.size) for (arrived in asked..turn.size step 2) {
            for (refresh in listOf(false, true)) {
                val conn = FakeConnection()
                conn.resumeHandler = { _, _ -> answerAfter(0) }
                val vm = ChatViewModel.forStored(conn, ids.stored)
                advanceUntilIdle()
                turn.take(seen).forEach { conn.events.emit(it) }
                advanceUntilIdle()
                verify("seen $seen, back $asked/$arrived, refresh $refresh", maxOf(seen, asked - 2), asked, arrived, conn) {
                    if (refresh) vm.refresh() else conn.emitReconnected()
                    vm
                }
            }
        }
    }

    @Test
    fun `the wire's place of a delta is known for the turn's first step only`() {
        fun event(type: String, payload: String) =
            Parse.event(Json.parseToJsonElement("""{"type":"$type","session_id":"s","payload":$payload}""").jsonObject)
        val first = event("message.delta", """{"text":"a","turn_id":"t","segment":0,"offset":7}""")
        assertEquals(StreamEvent.MessageDelta("s", "a", "t", turnOffset = 7), first)
        val later = event("message.delta", """{"text":"a","segment":1,"offset":7}""") as StreamEvent.MessageDelta
        assertNull(later.turnOffset)
        val interim = event("message.interim", """{"text":"a","turn_id":"t"}""")
        assertEquals(StreamEvent.MessageInterim("s", "a", "t"), interim)
    }
}
