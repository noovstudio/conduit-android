package app.conduit.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuData
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.conduit.android.data.tr

private object QuoteKey

/** Lets a button outside a [QuotableSelection] quote what is selected inside it. */
internal class SelectedQuote {
    internal var take: (() -> Boolean)? = null

    /** Quotes the selected words. False when nothing is selected. */
    fun quote(): Boolean = take?.invoke() == true
}

/**
 * Adds Quote to the menu of text selected inside [content], next to Copy (iOS
 * `SelectableTextView`). Compose doesn't tell anyone what is selected, so Quote runs the menu's own
 * Copy and hands [onQuote] the words on their way to the clipboard, which keeps what it held.
 */
@Composable
internal fun QuotableSelection(
    onQuote: (String) -> Unit,
    selected: SelectedQuote? = null,
    content: @Composable () -> Unit,
) {
    val quote by rememberUpdatedState(onQuote)
    val clipboard = LocalClipboard.current
    val quoting = remember(clipboard) { QuotingClipboard(clipboard) { quote(it) } }
    val label = tr("Quote")
    val toolbar = remember { QuoteNextToCopy() }
    DisposableEffect(selected, quoting) {
        selected?.take = { quoting.quoteSelection(NoMenu) }
        onDispose { selected?.take = null }
    }
    Box {
        // Android's own toolbar can only be had from inside a SelectionContainer, so an empty one hands it over.
        SelectionContainer(Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {}) {
            val androids = LocalTextContextMenuToolbarProvider.current
            SideEffect { toolbar.androids = androids }
        }
        CompositionLocalProvider(
            LocalClipboard provides quoting,
            LocalTextContextMenuToolbarProvider provides toolbar,
        ) {
            Box(
                Modifier
                    .appendTextContextMenuComponents {
                        quoting.copy = null
                        item(QuoteKey, label) { quoting.quoteSelection(this) }
                    }
                    // No Copy in the menu means nothing is selected. It comes before Quote.
                    .filterTextContextMenuComponents {
                        if (it.key == TextContextMenuKeys.CopyKey) quoting.copy = it as? TextContextMenuItem
                        it.key != QuoteKey || quoting.copy != null
                    },
            ) { content() }
        }
    }
}

/**
 * Android's toolbar with Quote right after Copy. Compose adds an app's items last, behind Select all
 * and every installed app's own, where a phone shows them only under the three dots.
 */
private class QuoteNextToCopy : TextContextMenuProvider {
    var androids: TextContextMenuProvider? = null

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        val ordered by derivedStateOf {
            val items = dataProvider.data().components
            val (quote, others) = items.partition { it.key == QuoteKey }
            val copy = others.indexOfFirst { it.key == TextContextMenuKeys.CopyKey }
            TextContextMenuData(others.take(copy + 1) + quote + others.drop(copy + 1))
        }
        androids?.showTextContextMenu(object : TextContextMenuDataProvider by dataProvider {
            override fun data() = ordered
        })
    }
}

private object NoMenu : TextContextMenuSession {
    override fun close() = Unit
}

private class QuotingClipboard(private val real: Clipboard, private val onQuote: (String) -> Unit) : Clipboard by real {
    /** The open menu's own Copy. */
    var copy: TextContextMenuItem? = null
    private var quoting = false

    private var quoted = false

    /** Copy reads the selection as it is now, and does nothing when there is none. */
    fun quoteSelection(menu: TextContextMenuSession): Boolean {
        quoting = true
        quoted = false
        copy?.onClick?.invoke(menu)
        quoting = false
        return quoted
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (quoting) clipEntry?.clipData?.getItemAt(0)?.text?.let {
            quoted = true
            onQuote(it.toString())
        }
        else real.setClipEntry(clipEntry)
    }
}
