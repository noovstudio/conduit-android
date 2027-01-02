package app.conduit.android.ui

/**
 * Quoting chat text into the composer, copied from iOS
 * `Conduit/Views/Components/ChatQuote.swift`. Two ways in:
 * - words selected in a reply or a scheduled report, or the whole reply
 *   through its own Quote, wait over the composer as removable chips and
 *   travel with the next message (ReplyQuoteEnvelope, QuotedPartsEnvelope);
 * - words of your own message become a Markdown blockquote in the draft
 *   (ChatQuote.blockquote + inserting).
 */
object ChatQuote {
    /** `text` as a Markdown blockquote: every line `> `, blank lines `>`. */
    fun blockquote(text: String): String {
        val lines = text
            .replace("\r\n", "\n")
            .split("\n")
            .map { it.trimEnd() }
        val first = lines.indexOfFirst { it.isNotEmpty() }
        val last = lines.indexOfLast { it.isNotEmpty() }
        if (first < 0 || last < first) return ""
        return lines.subList(first, last + 1)
            .map { if (it.isEmpty()) ">" else "> $it" }
            .joinToString("\n")
    }

    /** The draft with `quote` added after whatever is already typed, then an empty line. */
    fun inserting(quote: String, into: String): String {
        if (quote.isEmpty()) return into
        val kept = into.trimEnd()
        return if (kept.isEmpty()) "$quote\n\n" else "$kept\n\n$quote\n\n"
    }

    /** `text` without its Markdown quote lines: what the sender wrote themselves. */
    fun removingQuotedLines(text: String): String =
        text.replace("\r\n", "\n")
            .split("\n")
            .filterNot { it.trimStart(' ', '\t').startsWith(">") }
            .joinToString("\n")

    /**
     * A one-line plain-text preview of a Markdown reply for the chip, copied
     * from iOS `ChatQuote.excerpt` (ChatQuote.swift:57): fences, heading and
     * list markers and emphasis are dropped, "## Plan" previews as "Plan".
     */
    fun excerpt(markdown: String, limit: Int = 200): String {
        val words = mutableListOf<String>()
        var length = 0
        for (rawLine in markdown.replace("\r\n", "\n").split("\n")) {
            if (length > limit) break
            var line = rawLine.trim()
            if (line.startsWith("```") || line.startsWith("~~~")) continue
            line = QUOTE_AND_MARKERS.replace(line, "")
            line = EMPHASIS.replace(line, "")
            if (line.isNotEmpty()) {
                words += line
                length += line.length + 1
            }
        }
        val joined = words.joinToString(" ").replace(Regex("\\s+"), " ")
        return if (joined.length <= limit) joined else joined.take(limit).trim() + "…"
    }

    private val QUOTE_AND_MARKERS =
        Regex("^(?:>\\s*)*(?:#{1,6}\\s+|[-*+]\\s+(?:\\[[ xX]\\]\\s+)?|\\d+[.)]\\s+)?")
    private val EMPHASIS = Regex("\\*\\*|__|`")
}

/**
 * The whole-reply quote as it travels to Hermes, copied from iOS
 * `ReplyQuoteEnvelope` (ChatQuote.swift:106). The reply rides ahead of the
 * user's words behind a fixed marker, as a Markdown quote:
 *
 *     [Replying to your earlier message]
 *     > the earlier reply
 *
 *     the user's message
 *
 * Hermes stores the text as sent, so the optimistic bubble and the saved row
 * match, and [parse] turns either back into a compact "Replying to" card.
 */
object ReplyQuoteEnvelope {
    /** Protocol text, deliberately not localized (ChatQuote.swift:109). */
    const val MARKER = "[Replying to your earlier message]"

    fun outboundText(reply: String, message: String): String {
        val quote = ChatQuote.blockquote(reply)
        if (quote.isEmpty()) return message
        return "$MARKER\n$quote\n\n$message"
    }

    /** Splits a sent message back into the quoted reply and the user's own words. */
    fun parse(content: String): QuotedMessage? {
        if (!content.startsWith("$MARKER\n")) return null
        val lines = content.substring(MARKER.length + 1).split("\n").toMutableList()
        val quoted = mutableListOf<String>()
        while (lines.isNotEmpty() && lines.first().startsWith(">")) {
            val line = lines.removeAt(0).substring(1)
            quoted += if (line.startsWith(" ")) line.substring(1) else line
        }
        if (quoted.isEmpty()) return null
        if (lines.isNotEmpty()) {
            if (lines.first().isNotEmpty()) return null
            lines.removeAt(0)
        }
        return QuotedMessage(quote = quoted.joinToString("\n"), message = lines.joinToString("\n"))
    }
}

/** A sent message split back into the reply it quoted and its own words. */
data class QuotedMessage(val quote: String, val message: String)

/**
 * Several quotes as they travel, the same text iOS and the desktop write and
 * read (`QuotedPartsEnvelope`, ChatQuote.swift). One quote without a comment
 * keeps [ReplyQuoteEnvelope].
 *
 *     [Replying to parts of earlier messages]
 *     1. > the first passage,
 *        > line by line
 *
 *        what the user says about it
 *
 *     2. > the second passage
 *
 *     the user's message
 */
object QuotedPartsEnvelope {
    /** Protocol text, deliberately not localized. */
    const val MARKER = "[Replying to parts of earlier messages]"

    /** [comment] is "" when the user wrote none. Android only reads comments, which iOS and the desktop write. */
    data class Part(val quote: String, val comment: String = "")

    data class Parsed(val parts: List<Part>, val message: String) {
        /** Everything the user wrote: each quote's comment, then the message (iOS `QuotedMessage.ownWords`). */
        fun ownWords(message: String = this.message): String =
            (parts.map { it.comment } + message).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    fun outboundText(quotes: List<String>, message: String): String {
        val blocks = quotes.map(ChatQuote::blockquote).filter { it.isNotEmpty() }
        if (blocks.isEmpty()) return message
        val items = blocks.mapIndexed { index, block ->
            val head = "${index + 1}. "
            head + block.replace("\n", "\n" + " ".repeat(head.length)) + "\n\n"
        }
        // A message that starts like the next quote has its number escaped, as Markdown does.
        val next = "${blocks.size + 1}"
        val own = if (message.startsWith("$next. >")) next + "\\" + message.removePrefix(next) else message
        return "$MARKER\n${items.joinToString("")}$own"
    }

    /** The quotes, comments and own words of a message sent with either envelope, or null when it quotes nothing. */
    fun parseAny(content: String): Parsed? =
        parse(content) ?: ReplyQuoteEnvelope.parse(content)?.let { Parsed(listOf(Part(it.quote)), it.message) }

    fun parse(content: String): Parsed? {
        if (!content.startsWith("$MARKER\n")) return null
        val lines = content.substring(MARKER.length + 1).split("\n")
        val parts = mutableListOf<Part>()
        var i = 0
        fun line(at: Int) = lines.getOrNull(at)
        fun unquoted(line: String) = line.removePrefix(">").removePrefix(" ")
        while (true) {
            val head = "${parts.size + 1}. "
            val pad = " ".repeat(head.length)
            if (parts.isNotEmpty() && line(i)?.isEmpty() == true && line(i + 1)?.startsWith("$head>") == true) i++
            if (line(i)?.startsWith("$head>") != true) break
            val quote = mutableListOf(unquoted(lines[i++].removePrefix(head)))
            while (line(i)?.startsWith("$pad>") == true) quote += unquoted(lines[i++].removePrefix(pad))
            // The comment: lines indented under the quote after a blank one, blank lines inside it kept.
            val comment = mutableListOf<String>()
            fun commented(at: Int) = line(at)?.let { it.startsWith(pad) && it.isNotBlank() } == true
            while (line(i)?.isEmpty() == true) {
                var next = i
                while (line(next)?.isEmpty() == true) next++
                if (!commented(next)) break
                if (comment.isNotEmpty()) repeat(next - i) { comment += "" }
                i = next
                while (commented(i)) comment += lines[i++].removePrefix(pad)
            }
            parts += Part(quote.joinToString("\n"), comment.joinToString("\n"))
        }
        if (parts.isEmpty()) return null
        if (i < lines.size && lines[i++].isNotEmpty()) return null
        val message = lines.drop(i).joinToString("\n")
        val next = "${parts.size + 1}"
        val own = if (message.startsWith("$next\\. >")) next + message.removePrefix("$next\\") else message
        return Parsed(parts, own)
    }
}

/**
 * The quotes attached to the next message (the composer's chips), in the
 * order quoted, copied from iOS `ComposerReplyReference` (ChatQuote.swift).
 */
class ComposerReplyReference(
    val authorName: String,
    /** Never empty. */
    val quotes: List<String>,
) {
    constructor(authorName: String, text: String) : this(authorName, listOf(text))

    /** The first quote: what a single chip shows. */
    val text: String get() = quotes.first()

    /** Worked out once: the chips re-render with every composer update. */
    val excerpts: List<String> = quotes.map { ChatQuote.excerpt(markdown = it) }
    val excerpt: String get() = excerpts.first()

    /** With [other]'s quotes after these; one already here isn't added twice. */
    fun adding(other: ComposerReplyReference) = ComposerReplyReference(authorName, (quotes + other.quotes).distinct())

    /** Without the quote at [index]; null when it was the last. */
    fun removing(index: Int): ComposerReplyReference? =
        quotes.filterIndexed { at, _ -> at != index }.takeIf { it.isNotEmpty() }?.let { ComposerReplyReference(authorName, it) }

    /** The text to submit for [draft]; a slash command keeps the quotes attached. */
    fun outboundText(draft: String, hasAttachments: Boolean = false): String = when {
        !appliesToDraft(draft, hasAttachments) -> draft
        quotes.size == 1 -> ReplyQuoteEnvelope.outboundText(reply = text, message = draft)
        else -> QuotedPartsEnvelope.outboundText(quotes, draft)
    }

    companion object {
        /** False only for a slash command with no attachments (ChatQuote.swift:170). */
        fun appliesToDraft(draft: String, hasAttachments: Boolean): Boolean {
            if (hasAttachments) return true
            val trimmed = draft.trimStart()
            if (!trimmed.startsWith("/")) return true
            return trimmed.dropWhile { it == '/' }.all { it.isWhitespace() }
        }
    }
}
