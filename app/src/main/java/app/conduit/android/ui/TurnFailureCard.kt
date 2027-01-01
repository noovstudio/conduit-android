package app.conduit.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.conduit.android.data.tr
import app.conduit.android.proto.TurnFailure
import app.conduit.android.proto.TurnFailure.Kind
import app.conduit.android.ui.theme.ConduitChatCard
import app.conduit.android.ui.theme.ConduitColors

/**
 * A reply that failed, in words a person can act on (iOS `TurnFailureCard`). iOS also folds the raw
 * error under Details; here it is never shown, since it can name a server address.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TurnFailureCard(
    failure: TurnFailure,
    /** The reply already ran steps, which a retry runs again: ask first. */
    ranSteps: Boolean,
    /** Null where the reply can't be retried: an older one, or a workstream beside its bot's chat. */
    onRetry: (() -> Unit)?,
    onSwitchModel: (() -> Unit)?,
) {
    var asking by remember { mutableStateOf(false) }
    val waits = failure.kind in setOf(Kind.Limit, Kind.Busy, Kind.Budget)
    val tint = if (waits) ConduitColors.Attention else ConduitColors.Error
    ConduitChatCard(modifier = Modifier.fillMaxWidth(), tint = tint.copy(alpha = 0.08f)) {
        Column(Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                Text(failureTitle(failure.kind), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(failureAdvice(failure.kind), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onRetry != null && failure.offersRetry) {
                    TextButton(onClick = { if (ranSteps) asking = true else onRetry() }) { Text(tr("Retry"), color = tint) }
                }
                if (onSwitchModel != null && failure.offersSwitchModel) {
                    TextButton(onClick = onSwitchModel) { Text(tr("Switch model"), color = tint) }
                }
            }
        }
    }
    if (asking && onRetry != null) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(tr("Retry this reply?")) },
            text = { Text(tr("Steps ran for this reply, and retrying runs them again.")) },
            confirmButton = { TextButton(onClick = { asking = false; onRetry() }) { Text(tr("Retry"), color = ConduitColors.Accent) } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(tr("Cancel")) } },
        )
    }
}

private fun failureTitle(kind: Kind): String = when (kind) {
    Kind.Limit -> tr("Usage limit reached")
    Kind.Busy -> tr("The model service is busy")
    Kind.Budget -> tr("Model budget used up")
    Kind.Outage -> tr("The model service is having trouble")
    Kind.Rejected -> tr("The model service refused this request")
    Kind.TooLong -> tr("This chat is too long for the model")
    Kind.NoModel -> tr("This model isn’t available")
    Kind.Auth -> tr("Couldn’t connect to the model service")
    Kind.Generic -> tr("Couldn’t get a reply")
}

private fun failureAdvice(kind: Kind): String = when (kind) {
    Kind.Limit, Kind.Busy, Kind.Outage, Kind.Generic -> tr("Try again in a few minutes, or switch to another model.")
    Kind.Budget -> tr("It renews when the budget period starts again. An administrator can raise it.")
    Kind.Rejected -> tr("Trying again the same way will likely fail. Switch to another model or start a new chat.")
    Kind.TooLong -> tr("Start a new chat, or send /compress to shorten this one.")
    Kind.NoModel -> tr("Switch to another model to keep going.")
    Kind.Auth -> tr("An administrator needs to check the connection to the model provider.")
}
