package app.conduit.android.ui

import androidx.compose.ui.graphics.Color
import app.conduit.android.data.MessageSearch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The answers iOS `SessionContentSearchTests` reads. */
class MessageSearchTest {
    private fun hits(rows: String) =
        MessageSearch.hits(Json.parseToJsonElement("""{"results":[$rows]}""") as JsonObject, "atlas")

    @Test fun `only words are asked about, and not too few`() {
        assertEquals("daur ulang café 2", MessageSearch.words(" \"daur-ulang\" (café) 2* "))
        assertNull(MessageSearch.words("a "))
        assertNull(MessageSearch.words("?!"))
        assertEquals("whole words only", "a".repeat(150), MessageSearch.words("a".repeat(150) + " " + "b".repeat(100)))
        assertEquals(200, MessageSearch.words("a".repeat(300))!!.length)
    }

    @Test fun `a hit is a chat of its profile with the line that matched`() {
        val hit = hits("""{"session_id":"tip","lineage_root":"root","title":"Sampah","snippet":"...soal\n>>>daur<<< ulang","last_active":12,"source":"gui"}""").single()
        assertEquals(setOf("root", "tip"), hit.session.pinIds)
        assertEquals("atlas", hit.session.profile)
        assertEquals(12.0, hit.session.updatedAt!!, 0.0)
        assertEquals("...soal >>>daur<<< ulang", hit.snippet)
    }

    @Test fun `an archived chat, a worker and a second row of one chat are left out`() {
        val found = hits(
            """{"session_id":"a"},{"session_id":"a"},{"session_id":"b","archived":true},{"snippet":"no id"},""" +
                """{"session_id":"c","preview":"work kanban task t_1"},{"session_id":"d","preview":"work kanban task lists please"}""",
        )
        assertEquals(listOf("a", "d"), found.map { it.session.id })
        assertEquals(emptyList<Any>(), MessageSearch.hits(JsonObject(emptyMap()), "atlas"))
    }

    @Test fun `the matched words stand out, the message's own marks stay text`() {
        val text = snippetText("...run >>> print, then >>>daur<<< and >>>ulang<<<...", Color.Red)
        assertEquals("…run >>> print, then daur and ulang…", text.text)
        assertEquals(listOf("daur", "ulang"), text.spanStyles.map { text.text.substring(it.start, it.end) })
        assertEquals("plain", snippetText("plain", Color.Red).text)
    }
}
