package app.conduit.android.proto

import app.conduit.android.proto.TurnFailure.Kind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnFailureTest {

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun surface(layer: String, code: String) =
        TurnFailure.parse(json("""{"status":"error","error_surface":{"layer":"$layer","code":"$code"}}"""))!!

    @Test
    fun `the notice decides, then the code, then the layer`() {
        assertEquals(Kind.Limit, surface("provider", "rate_limit").kind)
        assertEquals(Kind.Auth, surface("auth", "new_code").kind)
        assertEquals(Kind.Generic, surface("runtime", "agent_init_failed").kind)
        assertEquals(Kind.TooLong, TurnFailure.parse(json("""{"status":"error","notice":{"kind":"too_long"},"error_surface":{"code":"timeout"}}"""))!!.kind)
        assertNull(TurnFailure.parse(json("""{"status":"complete","error_surface":{"code":"timeout"}}""")))
    }

    @Test
    fun `Retry is offered only where it can help`() {
        assertTrue(surface("provider", "overloaded").offersRetry)
        listOf("billing", "format_error", "context_overflow", "auth").forEach { assertFalse(it, surface("provider", it).offersRetry) }
        assertFalse(TurnFailure(Kind.Outage, retryable = false).offersRetry)
    }

    private val inflight = json("""{"user":"count","assistant":"w01 w02 ","status":"error","error_surface":{"code":"overloaded"}}""")
    private val user = ChatMessage("u", Role.User, "count")

    @Test
    fun `a chat opened again still says why its last reply failed`() {
        val closed = Parse.transcript(json("""{"messages":[{"role":"user","content":"count"},{"role":"assistant","display_kind":"failed_turn","content":"Your request was not processed. Send it again if you still want me to carry it out."}]}"""))
        assertEquals(Kind.Generic, closed.last().failure?.kind)
        assertEquals("", closed.last().text)
        for (rows in listOf(closed, listOf(user))) {
            val shown = TurnFailure.shownIn(rows, inflight)
            assertEquals(2, shown.size)
            assertEquals("w01 w02", shown.last().text)
            assertEquals(Kind.Outage, shown.last().failure?.kind)
        }
        val saved = TurnFailure.shownIn(listOf(user, ChatMessage("a", Role.Assistant, "w01")), inflight)
        assertEquals("w01", saved.last().text)
    }

    @Test
    fun `a message with a file says why its reply failed too`() {
        val withFile = json("""{"user":"@file:home/attachments/ferry.txt\n\ncount","assistant":"","status":"error","error_surface":{"code":"overloaded"}}""")
        assertEquals(Kind.Outage, TurnFailure.shownIn(listOf(user), withFile).last().failure?.kind)
    }

    @Test
    fun `a failed turn that was undone does not come back`() {
        val rows = listOf(ChatMessage("u0", Role.User, "hi"), ChatMessage("a0", Role.Assistant, "Hello."))
        assertEquals(rows, TurnFailure.shownIn(rows, inflight))
    }
}
