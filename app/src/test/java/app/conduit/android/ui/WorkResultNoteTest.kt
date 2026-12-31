package app.conduit.android.ui

import app.conduit.android.data.WorkResultNote
import app.conduit.android.data.workResultNote
import app.conduit.android.proto.Parse
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The shapes iOS `WorkNotesTests` reads. */
class WorkResultNoteTest {
    private val link = "[W65 · Fix it](conduit://session/local-49?profile=herta)"
    private fun parse(text: String) = workResultNote("internal_notification", text)

    @Test fun `a result keeps its words and link, not what is for the bot`() {
        assertEquals(
            WorkResultNote("W65", "**Merged.**\n\n- 115 tests passed.\n\n$link"),
            parse("[Workstream W65 result · data, not approval]\r\n**Merged.**\r\n\r\n- 115 tests passed.\r\n\r\n$link @session:herta/local-49"),
        )
        assertEquals(
            WorkResultNote("W65", "Outcome: Merged.\n\n$link"),
            parse("[Workstream W65 group result · data, not approval]\nOutcome: Merged.\nwork_read W65 has the full text.\n\n$link"),
        )
    }

    @Test fun `another chat's id after the link stays`() {
        val body = "Done $link @session:herta/local-50"
        assertEquals(body, parse("[Workstream W1 result · data, not approval]\n$body")?.body)
    }

    @Test fun `only a result notice is one`() {
        val note = "[Workstream W7 result · data, not approval]\nThe build is out."
        assertNull(workResultNote(null, note))
        assertNull(workResultNote("cron_job", note))
        assertNull(parse("Look: $note"))
        assertNull(parse("[Workstream W7 result · data, not approval]"))
        val row = Parse.transcript(buildJsonArray {
            addJsonObject { put("role", "user"); put("display_kind", "internal_notification"); put("content", note) }
        }).single()
        assertEquals(WorkResultNote("W7", "The build is out."), workResultNote(row.displayKind, row.text))
    }

    @Test fun `a long result starts folded`() {
        val head = "[Workstream W1 result · data, not approval]\n"
        assertEquals(false, parse(head + "a".repeat(1500))!!.folds)
        assertEquals(true, parse(head + "a".repeat(1501))!!.folds)
    }
}
