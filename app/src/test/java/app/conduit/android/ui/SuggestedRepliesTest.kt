package app.conduit.android.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class SuggestedRepliesTest {
    private fun parse(raw: String) = SuggestedReplies.parse(Json.parseToJsonElement(raw).jsonObject)

    @Test fun `guesses come best first, once each, and a too long one is dropped`() {
        val long = "x".repeat(201)
        assertEquals(
            listOf("Gas", "Kenapa?"),
            parse(
                """{"ok":true,"replies":[{"text":"Kenapa?","p":0.4},{"text":" Gas ","p":0.9},{"text":"Gas","p":0.2},
                {"text":"$long","p":1},{"text":"  "},"junk"]}""",
            ),
        )
        assertEquals(emptyList<String>(), parse("""{"ok":true}"""))
    }

    @Test fun `the question names the live chat`() {
        val body = SuggestedReplies.body("live-1")
        assertEquals("live-1", body["session_id"]!!.jsonPrimitive.content)
        assertEquals("replies", body["kind"]!!.jsonPrimitive.content)
    }
}
