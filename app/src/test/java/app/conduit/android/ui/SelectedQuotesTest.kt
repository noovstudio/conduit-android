package app.conduit.android.ui

import android.app.Application
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuDropdownProvider
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.conduit.android.data.Credentials
import app.conduit.android.proto.ChatMessage
import app.conduit.android.proto.Role
import app.conduit.android.ui.cards.replyContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val TWO_QUOTES =
    "[Replying to parts of earlier messages]\n1. > Rain today\n\n2. > Wind north,\n   > then south\n\nWhich one?"

/** Words selected in a reply or a scheduled report wait over the composer, never as `> ` lines in the draft. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [NoMagnifier::class])
class SelectedQuotesTest {
    @get:Rule val compose = createComposeRule()

    private val inDraft = mutableListOf<String>()
    private val asChip = mutableListOf<String>()
    private var menu: List<TextContextMenuItem> = emptyList()
    private val probe = object : TextContextMenuProvider {
        override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
            menu = dataProvider.data().components.filterIsInstance<TextContextMenuItem>()
        }
    }

    private fun show(message: ChatMessage) = compose.setContent {
        CompositionLocalProvider(
            LocalTextContextMenuDropdownProvider provides probe,
            LocalTextContextMenuToolbarProvider provides probe,
        ) {
            val host = LocalContext.current
            CompositionLocalProvider(LocalContext provides remember(host) { replyContext(host) }) {
                MaterialTheme { MessageItem(message, onQuote = { inDraft += it }, onReply = { asChip += it }) }
            }
        }
    }

    private fun quoteFirstWord() {
        compose.onNodeWithText("Rain today", useUnmergedTree = true).performTouchInput { longClick(centerLeft + Offset(1f, 0f)) }
        compose.waitUntil { menu.isNotEmpty() }
        compose.runOnIdle {
            menu.single { it.label == "Quote" }.onClick(object : TextContextMenuSession { override fun close() = Unit })
        }
    }

    @Test fun wordsSelectedInAReplyBecomeAChip() {
        show(ChatMessage("a", Role.Assistant, "Rain today"))
        quoteFirstWord()
        assertEquals(emptyList<String>() to listOf("Rain"), inDraft to asChip)
    }

    @Test fun wordsSelectedInAScheduledReportBecomeAChip() {
        show(ChatMessage("r", Role.System, "[Cronjob \"Forecast\" output]\n\nRain today", displayKind = "internal_notification"))
        compose.onNodeWithText("Forecast").performClick()
        quoteFirstWord()
        assertEquals(emptyList<String>() to listOf("Rain"), inDraft to asChip)
    }

    @Test fun wordsSelectedInYourOwnMessageGoInTheDraft() {
        show(ChatMessage("u", Role.User, "Rain today"))
        quoteFirstWord()
        assertEquals(listOf("Rain") to emptyList<String>(), inDraft to asChip)
    }

    @Test fun aSentMessageShowsACardForEachQuote() {
        show(ChatMessage("u", Role.User, TWO_QUOTES))
        compose.onNodeWithText("Rain today", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Wind north, then south", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Which one?", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Quote 2", useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithText("Replying to parts", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    private fun inAChat(test: suspend kotlinx.coroutines.test.TestScope.(FakeConnection) -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        HeldSends.useStorage(null); HeldSends.clear()
        try {
            runTest(dispatcher) { test(FakeConnection().apply { saved = Credentials("https://dash.example", null) }) }
        } finally {
            HeldSends.clear()
            Dispatchers.resetMain()
        }
    }

    private fun ChatViewModel.quoteTwo() {
        onComposerChange("Which one?")
        replyTo("Rain today")
        replyTo("Wind north,\nthen south")
        replyTo("Rain today")
        assertEquals("the draft stays as typed", "Which one?", composer.value)
    }

    @Test fun quotesAddUpAndTravelAsOnIPhone() = inAChat { link ->
        val chat = ChatViewModel.forStored(link, "s")
        advanceUntilIdle()
        chat.quoteTwo()
        chat.sendComposer()
        advanceUntilIdle()
        assertEquals(listOf(TWO_QUOTES), link.sendCalls.map { it.second })
        assertEquals(null, chat.replyReference.value)
    }

    @Test fun aFailedSendPutsEveryQuoteBack() = inAChat { link ->
        val chat = ChatViewModel.forStored(link, "s")
        advanceUntilIdle()
        link.sendError = RuntimeException("boom")
        chat.quoteTwo()
        chat.sendComposer()
        advanceUntilIdle()
        assertEquals("Which one?", chat.composer.value)
        link.sendError = null
        link.sendCalls.clear()
        chat.sendComposer()
        advanceUntilIdle()
        assertEquals(listOf(TWO_QUOTES), link.sendCalls.map { it.second })
    }

    @Test fun aChatLeftAndOpenedAgainStillHasItsQuotesAndDraft() = inAChat { link ->
        fun open(store: ViewModelStore) =
            ViewModelProvider(store, chatViewModelFactory { ChatViewModel.forStored(link, "s") })[RouteChat::class.java].chat
        val left = ViewModelStore()
        open(left).quoteTwo()
        advanceUntilIdle()
        left.clear()

        val back = ViewModelStore()
        val chat = open(back)
        advanceUntilIdle()
        assertEquals("Which one?", chat.composer.value)
        chat.sendComposer()
        advanceUntilIdle()
        assertEquals(listOf(TWO_QUOTES), link.sendCalls.map { it.second })
        back.clear()
    }
}
