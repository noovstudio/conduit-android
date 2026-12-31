package app.conduit.android.ui

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.conduit.android.data.MessageHit
import app.conduit.android.data.MessageSearch
import app.conduit.android.data.tr
import app.conduit.android.ui.theme.ConduitColors
import app.conduit.android.ui.theme.ConduitSectionHeader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

/** What a search of the messages has found so far. */
internal data class MessagesFound<T>(val hits: List<T> = emptyList(), val searching: Boolean = false)

/** Asks once the typing rests, again for another [scope]; a later search drops the one on its way. */
@Composable
internal fun <T> rememberMessagesFound(typed: String, scope: Any?, search: (String) -> Flow<List<T>>): MessagesFound<T> {
    val words = MessageSearch.words(typed)
    val found by produceState(MessagesFound<T>(searching = words != null), words, scope) {
        value = MessagesFound(searching = words != null)
        if (words == null) return@produceState
        delay(300)
        search(words).collect { value = MessagesFound(it, searching = true) }
        value = value.copy(searching = false)
    }
    return found
}

/** Under the chats found by name: the ones found by what was said in them. */
internal fun <T> LazyListScope.messagesFound(
    hits: List<T>,
    searching: Boolean,
    key: (T) -> String,
    row: @Composable (T) -> Unit,
) {
    if (hits.isEmpty() && !searching) return
    item(key = "in-messages") {
        ConduitSectionHeader(
            title = tr("In messages"),
            count = hits.size.takeIf { it > 0 },
            trailing = if (searching) {
                {
                    val label = tr("Searching messages")
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp).semantics { contentDescription = label },
                        color = ConduitColors.TextSecondary,
                        strokeWidth = 2.dp,
                    )
                }
            } else null,
        )
    }
    items(hits, key = { "message-${key(it)}" }) { row(it) }
}

@Composable
internal fun MessageHitRow(hit: MessageHit, onOpen: () -> Unit, leading: (@Composable () -> Unit)? = null) = SessionRow(
    session = hit.session,
    done = false,
    onClick = onOpen,
    onLongClick = null,
    leading = leading,
    snippet = snippetText(hit.snippet, ConduitColors.Accent),
)

/** A pair Hermes closed; a `>>>` before another one is the message's own. */
private val match = Regex(""">>>((?:(?!>>>).)*?)<<<""")

internal fun snippetText(marked: String, color: Color): AnnotatedString = buildAnnotatedString {
    var line = marked
    if (line.startsWith("...")) line = "…" + line.drop(3)
    if (line.endsWith("...")) line = line.dropLast(3) + "…"
    var end = 0
    for (found in match.findAll(line)) {
        append(line.substring(end, found.range.first))
        withStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold)) { append(found.groupValues[1]) }
        end = found.range.last + 1
    }
    append(line.substring(end))
}
