package app.conduit.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.conduit.android.data.BotSearch
import app.conduit.android.data.tr
import app.conduit.android.ui.theme.ConduitColors
import app.conduit.android.ui.theme.ConduitSheetHeader
import app.conduit.android.ui.theme.ConduitSpacing

/** New chat under Chats > All asks which bot (iOS `NewChatInPicker`), in the order of [profiles]. Closing it starts nothing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewChatInSheet(
    profiles: List<String>,
    nameOf: (String) -> String,
    face: @Composable (String) -> Unit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    var query by rememberSaveable { mutableStateOf("") }
    val shown = profiles.filter { BotSearch.matches(listOf(it, nameOf(it)), query) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ConduitColors.Background,
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding()) {
            ConduitSheetHeader(title = tr("New chat in"), onDismiss = onDismiss)
            if (BotSearch.offered(profiles.size)) {
                Box(Modifier.padding(horizontal = ConduitSpacing.ScreenHorizontal, vertical = ConduitSpacing.SM)) {
                    ExtraSearchBar(query, tr("Search bots")) { query = it }
                }
            }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (shown.isEmpty()) {
                    item(key = "none") {
                        Text(
                            tr("No bots match"),
                            color = ConduitColors.TextSecondary,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = ConduitSpacing.ScreenHorizontal, vertical = 16.dp),
                        )
                    }
                }
                items(shown, key = { "bot:$it" }) { profile ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                Haptics.tap(view)
                                onPick(profile)
                            }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = ConduitSpacing.ScreenHorizontal, vertical = ConduitSpacing.SM),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.clearAndSetSemantics {}) { face(profile) }
                        Text(
                            nameOf(profile),
                            color = ConduitColors.TextPrimary,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
