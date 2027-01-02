package app.conduit.android.ui

import app.conduit.android.data.ChatIds
import app.conduit.android.data.PinnedRepliesLogic
import app.conduit.android.proto.ChatMessage
import app.conduit.android.proto.Role
import app.conduit.android.proto.ToolStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Retry, Branch and Pin reply, plus the pure pinned-replies store rules. */
@OptIn(ExperimentalCoroutinesApi::class)
class RetryBranchPinTest {

    private val dispatcher = StandardTestDispatcher()
    private val live = "e7d5f071"
    private val stored = "20261201_102828_12a6b6"
    private val ids = ChatIds(live = live, stored = stored)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        HeldSends.clear()
    }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun transcript() = listOf(
        ChatMessage(id = "u1", role = Role.User, text = "first"),
        ChatMessage(id = "a1", role = Role.Assistant, text = "one"),
        ChatMessage(id = "u2", role = Role.User, text = "second"),
        ChatMessage(id = "a2", role = Role.Assistant, text = "two"),
    )

    // --- Retry ---

    @Test
    fun `retry undoes the last turn and resends the preceding user text`() = runTest {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()

        vm.retry("a2")
        advanceUntilIdle()

        assertEquals(listOf(live), conn.retryCalls)
        assertEquals(listOf(live to "second"), conn.sendCalls)
        assertEquals(
            listOf("first", "one", "second"),
            vm.state.value.messages.map { it.text },
        )
        assertTrue(vm.state.value.busy)
    }

    @Test
    fun `retry does nothing while a reply is running`() = runTest {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript(), initialBusy = true)
        advanceUntilIdle()

        vm.retry("a2")
        advanceUntilIdle()

        assertNull(vm.state.value.error)
        assertTrue(conn.retryCalls.isEmpty())
        assertTrue(conn.sendCalls.isEmpty())
    }

    @Test
    fun `retry does nothing on an older reply`() = runTest {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()

        vm.retry("a1")
        advanceUntilIdle()

        assertTrue(conn.retryCalls.isEmpty())
        assertTrue(conn.sendCalls.isEmpty())
    }

    @Test
    fun `the last reply keeps Retry while steps stand below it, and a branch doesn't count them`() = runTest {
        val conn = FakeConnection()
        conn.branchResult = "stored-branch"
        val steps = ChatMessage("s", Role.Assistant, "", tools = listOf(ToolStep("t", "terminal", null, "ok", done = true)))
        val vm = ChatViewModel(conn, ids, transcript().take(2) + steps + transcript().drop(2) + steps.copy(id = "s2"))
        advanceUntilIdle()
        vm.branch("a2")
        advanceUntilIdle()
        assertEquals(4, conn.branchCalls.single().throughCount)
        vm.retry("a2")
        advanceUntilIdle()
        assertEquals(listOf(live to "second"), conn.sendCalls)
    }

    // --- Branch ---

    @Test
    fun `branch counts the messages through the reply and opens the new chat`() = runTest {
        val conn = FakeConnection()
        conn.branchResult = "stored-branch"
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()
        val opened = mutableListOf<String>()
        val job = launch { vm.openChat.collect { opened += it } }
        advanceUntilIdle()

        vm.branch("a1")
        advanceUntilIdle()

        val call = conn.branchCalls.single()
        assertEquals(live, call.id)
        assertEquals(2, call.throughCount)
        assertNotNull(call.idempotencyKey)
        assertEquals(listOf("stored-branch"), opened)
        job.cancel()
    }

    @Test
    fun `branch failure sets the chat error`() = runTest {
        val conn = FakeConnection()
        conn.branchError = RuntimeException("nope")
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()

        vm.branch("a2")
        advanceUntilIdle()

        assertEquals("Couldn't branch this chat: nope", vm.state.value.error)
    }

    // --- Edit and resend ---

    @Test
    fun `edit and resend puts the sent words back in the composer`() = runTest {
        val conn = FakeConnection()
        val vm = ChatViewModel(conn, ids, transcript())
        advanceUntilIdle()

        vm.editAndResend("second")

        assertEquals("second", vm.composer.value)
        assertEquals(4, vm.state.value.messages.size)   // nothing deleted
    }
}

/** The pinned replies' pure rules (the SharedPreferences side is Android-only). */
class PinnedRepliesLogicTest {

    @Test
    fun `toggle pins and unpins one id`() {
        assertEquals(setOf("m1"), PinnedRepliesLogic.toggle(emptySet(), "m1"))
        assertEquals(setOf("m1", "m2"), PinnedRepliesLogic.toggle(setOf("m1"), "m2"))
        assertEquals(setOf("m2"), PinnedRepliesLogic.toggle(setOf("m1", "m2"), "m1"))
    }

    @Test
    fun `a pinned set round-trips through its stored form`() {
        val pinned = setOf("reply-b", "reply-a")
        assertEquals(pinned, PinnedRepliesLogic.decode(PinnedRepliesLogic.encode(pinned)))
        assertEquals(emptySet<String>(), PinnedRepliesLogic.decode(null))
        assertEquals(emptySet<String>(), PinnedRepliesLogic.decode(""))
    }
}
