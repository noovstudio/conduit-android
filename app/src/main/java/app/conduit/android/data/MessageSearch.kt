package app.conduit.android.data

import app.conduit.android.proto.SessionSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** A chat whose messages hold the words; [snippet] marks them `>>>like this<<<`. */
data class MessageHit(val session: SessionSummary, val snippet: String)

/** Chats found by what was said in them, through Hermes' own search (iOS `SessionContentSearch`). */
internal object MessageSearch {
    const val PATH = "/api/sessions/search"
    private const val RESULTS = 20
    private const val LONGEST_QUERY = 200

    private val notInWords = Regex("""[^\p{L}\p{M}\p{N}]+""")
    private val spaces = Regex("""\s+""")

    /** A worker stored before Hermes tagged them `kanban`. */
    private val oldKanbanWorker = Regex("""\s*work kanban task \S+\s*""", RegexOption.IGNORE_CASE)

    /** What Hermes can look for in [typed], or null while there is too little to ask about. */
    fun words(typed: String): String? {
        if (typed.trim().length < 2) return null
        val words = typed.replace(notInWords, " ").trim()
        val cut = if (words.length <= LONGEST_QUERY) words else words.take(LONGEST_QUERY).substringBeforeLast(' ')
        return cut.ifEmpty { null }
    }

    /** More than are shown: old Kanban workers are dropped after. */
    fun query(words: String): List<Pair<String, String>> =
        listOf("q" to words, "limit" to "${RESULTS * 3}", "exclude_sources" to "kanban,oneshot,tool")

    fun hits(answer: JsonObject, profile: String): List<MessageHit> =
        (answer["results"] as? JsonArray).orEmpty().mapNotNull { row ->
            fun value(key: String) = (row as? JsonObject)?.get(key) as? JsonPrimitive
            fun text(key: String) = value(key)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val id = text("session_id") ?: return@mapNotNull null
            if (value("archived")?.booleanOrNull == true || text("preview")?.matches(oldKanbanWorker) == true) return@mapNotNull null
            val session = SessionSummary(
                id = id,
                title = text("title").orEmpty(),
                preview = null,
                updatedAt = value("last_active")?.doubleOrNull ?: value("session_started")?.doubleOrNull,
                profile = profile,
                archived = false,
                source = text("source"),
                lineageRootId = text("lineage_root"),
            )
            MessageHit(session, text("snippet").orEmpty().replace(spaces, " "))
        }.distinctBy { it.session.id }.take(RESULTS)
}
