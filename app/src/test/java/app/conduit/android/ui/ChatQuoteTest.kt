package app.conduit.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `ChatQuote.swift` and `ReplyQuoteEnvelope` (ChatQuote.swift:10-176). */
class ChatQuoteTest {

    @Test
    fun `blockquote marks every line and keeps blank lines inside the block`() {
        assertEquals("> first\n>\n>   indented\n> last", ChatQuote.blockquote("first\n\n  indented\nlast\n\n"))
        assertEquals("", ChatQuote.blockquote(" \n\n "))
    }

    @Test
    fun `quote is appended under the draft with a blank line either side`() {
        assertEquals("> pong\n\n", ChatQuote.inserting("> pong", ""))
        assertEquals("draft\n\n> pong\n\n", ChatQuote.inserting("> pong", "draft  "))
    }

    @Test
    fun `envelope round trips the whole reply and the user's words`() {
        val reply = "the earlier reply,\nline by line"
        val outbound = ReplyQuoteEnvelope.outboundText(reply = reply, message = "my message")
        assertTrue(outbound.startsWith(ReplyQuoteEnvelope.MARKER + "\n"))
        assertEquals(
            "[Replying to your earlier message]\n" +
                "> the earlier reply,\n" +
                "> line by line\n\n" +
                "my message",
            outbound,
        )
        val parsed = ReplyQuoteEnvelope.parse(outbound)!!
        assertEquals(reply, parsed.quote)
        assertEquals("my message", parsed.message)
    }

    @Test
    fun `a typed blockquote is not an envelope`() {
        // Only the Reply chip's marker makes an envelope; a typed "> " quote
        // stays the user's own message (ios UserMessageContent keeps it),
        // drawn as a Markdown blockquote.
        assertNull(ReplyQuoteEnvelope.parse("> typed quote\n\nanswer"))
        assertNull(ReplyQuoteEnvelope.parse("plain words"))
    }

    @Test
    fun `a reply chip's outbound text leaves slash commands alone`() {
        val reference = ComposerReplyReference(authorName = "Hermes", text = "earlier")
        val outbound = reference.outboundText("hello")
        assertEquals("hello", ReplyQuoteEnvelope.parse(outbound)?.message)
        assertEquals("earlier", ReplyQuoteEnvelope.parse(outbound)?.quote)
        // A slash command keeps the reply attached: it goes as typed.
        assertEquals("/status", reference.outboundText("/status"))
        assertFalse(ComposerReplyReference.appliesToDraft("/status", hasAttachments = false))
        assertTrue(ComposerReplyReference.appliesToDraft("/   ", hasAttachments = false))
    }

    @Test
    fun `several quotes travel numbered and read back`() {
        val quotes = List(10) { "passage ${it + 1}\n\nsecond line" }
        val sent = QuotedPartsEnvelope.outboundText(quotes, "my words\n\n- a list")
        assertTrue(sent, sent.startsWith("[Replying to parts of earlier messages]\n1. > passage 1\n   >\n   > second line\n\n2. > "))
        assertTrue(sent, "\n10. > passage 10\n    >\n    > second line\n\nmy words" in sent)
        val read = QuotedPartsEnvelope.parseAny(sent)!!
        assertEquals(quotes, read.parts.map { it.quote })
        assertEquals("my words\n\n- a list", read.message)
    }

    @Test
    fun `a message that starts like the next quote stays the message`() {
        val sent = QuotedPartsEnvelope.outboundText(listOf("a", "b"), "3. > mine")
        assertTrue(sent, sent.endsWith("\n\n3\\. > mine"))
        assertEquals("3. > mine", QuotedPartsEnvelope.parseAny(sent)?.message)
    }

    @Test
    fun `comments written on iPhone are read`() {
        val read = QuotedPartsEnvelope.parseAny(
            "[Replying to parts of earlier messages]\n1. > a\n\n   why?\n\n   really\n\n2. > b\n\nmine",
        )!!
        assertEquals(listOf(QuotedPartsEnvelope.Part("a", "why?\n\nreally"), QuotedPartsEnvelope.Part("b")), read.parts)
        assertEquals("why?\n\nreally\n\nmine", read.ownWords())
    }

    @Test
    fun `a message with one quote from before still reads`() {
        val read = QuotedPartsEnvelope.parseAny("[Replying to your earlier message]\n> old\n\nwords")!!
        assertEquals(listOf(QuotedPartsEnvelope.Part("old")) to "words", read.parts to read.message)
        assertNull(QuotedPartsEnvelope.parseAny("1. > typed\n\nanswer"))
        assertNull(QuotedPartsEnvelope.parseAny("[Replying to parts of earlier messages]\nno quote"))
    }

    @Test
    fun `removing leaves the other quotes, and nothing after the last`() {
        val two = ComposerReplyReference("Hermes", "a").adding(ComposerReplyReference("Hermes", "b"))
        assertEquals(listOf("b"), two.removing(0)?.quotes)
        assertEquals(ReplyQuoteEnvelope.outboundText("b", "hi"), two.removing(0)?.outboundText("hi"))
        assertNull(two.removing(0)?.removing(0))
    }

    @Test
    fun `excerpt drops Markdown markers`() {
        assertEquals("Plan the trip", ChatQuote.excerpt("## Plan the trip"))
        assertEquals("one two", ChatQuote.excerpt("- one\n- two"))
        assertEquals("code", ChatQuote.excerpt("`code`"))
    }
}
