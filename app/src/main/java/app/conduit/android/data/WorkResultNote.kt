package app.conduit.android.data

/**
 * A finished workstream's result, posted in its Bot Chat as an `internal_notification` row (iOS
 * `WorkResultNote`). [body] is Markdown and ends in the link to the workstream's own chat.
 */
internal data class WorkResultNote(val ref: String, val body: String) {
    /** As on iOS and Desktop, a longer result starts folded. */
    val folds get() = body.length > 1500
}

private val resultHeader = Regex("""\[Workstream (W\d+) (?:group )?result · data, not approval]""")

/** The chat's id again after its link, there for Hermes Desktop. */
private val repeatedSession = Regex("""(]\(conduit://session/([^)?\s]+)[^)\s]*\))[ \t]*@session:(?:[\w-]+/)?\2\s*$""")

/** Null for any other notice; the same words in a message are someone's. */
internal fun workResultNote(kind: String?, text: String): WorkResultNote? {
    if (kind != "internal_notification") return null
    val lines = text.replace("\r\n", "\n").trim()
    val ref = resultHeader.matchEntire(lines.substringBefore('\n'))?.groupValues?.get(1) ?: return null
    val body = lines.substringAfter('\n', "")
        .lineSequence().filterNot { it == "work_read $ref has the full text." }.joinToString("\n") // for the bot
        .replace(repeatedSession, "$1").trim()
    return if (body.isEmpty()) null else WorkResultNote(ref, body)
}
