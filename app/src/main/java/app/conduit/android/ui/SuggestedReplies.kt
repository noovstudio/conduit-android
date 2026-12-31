package app.conduit.android.ui

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.conduit.android.data.tr
import app.conduit.android.ui.cards.CardActions
import app.conduit.android.ui.theme.ConduitColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Settings > Chat > Suggested replies (iOS `Predictive.swift`): after a reply, the messages the user will
 * most likely send next. Each ask is an extra request to the agent's model, so it is off by default.
 * ponytail: always three, no own instructions, no guesses for a paused draft; add those from iOS if they are missed.
 */
object SuggestedReplies {
    const val CAPABILITY = "predict"
    const val PATH = "/api/plugins/conduit_push/predict"
    const val WAIT_S = 20
    private const val COUNT = 3

    /** A tap sends the whole text, so a longer guess is dropped, not cut (iOS `maxGuessLength`). */
    private const val MAX_LENGTH = 200
    private const val PREFS_NAME = "conduit_device"
    private const val KEY = "conduit.predictive.replies"

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun init(context: Context) {
        _enabled.value = prefs(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY, value).apply()
        _enabled.value = value
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun body(liveSessionId: String): JsonObject = buildJsonObject {
        put("session_id", liveSessionId)
        put("kind", "replies")
        put("count", COUNT)
        put("language", Locale.getDefault().getDisplayLanguage(Locale.ENGLISH))
        put("model", "fast")
        put("wait_s", WAIT_S)
    }

    /** The answer's guesses, best first, each wording once. */
    fun parse(answer: JsonObject): List<String> =
        (answer["replies"] as? JsonArray).orEmpty().mapNotNull { element ->
            val guess = element as? JsonObject ?: return@mapNotNull null
            val text = (guess["text"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (text.isNullOrEmpty() || text.length > MAX_LENGTH) return@mapNotNull null
            text to ((guess["p"] as? JsonPrimitive)?.doubleOrNull ?: 0.5)
        }.sortedByDescending { it.second }.map { it.first }.distinct().take(COUNT)
}

/** The strip inside the composer's top (iOS `PredictiveRow`): a tap sends, a long press edits first. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun SuggestedRepliesStrip(replies: List<String>, actions: CardActions) {
    if (replies.isEmpty() || !actions.composerEmpty || !actions.canSend) return
    // A finger already on its way as they appear sends nothing (iOS `tapGuard`).
    var ready by remember(replies) { mutableStateOf(false) }
    LaunchedEffect(replies) {
        delay(400)
        ready = true
    }
    val label = tr("Suggestions")
    Column(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            replies.forEachIndexed { index, text ->
                if (index > 0) Box(Modifier.size(1.dp, 18.dp).background(ConduitColors.Divider))
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .combinedClickable(
                            onClickLabel = tr("Send"),
                            onLongClickLabel = tr("Edit"),
                            onLongClick = { if (ready) actions.edit(text) },
                            onClick = { if (ready) actions.send(text) },
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(text, Modifier.widthIn(max = 250.dp), color = ConduitColors.TextPrimary, fontSize = 15.sp)
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).heightIn(min = 1.dp).background(ConduitColors.Divider))
    }
}
