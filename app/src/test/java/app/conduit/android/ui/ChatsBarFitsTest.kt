package app.conduit.android.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.conduit.android.data.AppStrings
import app.conduit.android.data.SessionSource
import app.conduit.android.data.SessionsFilter
import app.conduit.android.data.tr
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Chats bar on a Redmi 13 (1080 px at 440 dpi), in Indonesian: its words are never cut, and no icon is lost for them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "in-w393dp-h894dp-440dpi")
class ChatsBarFitsTest {
    @get:Rule val compose = createComposeRule()

    private var state by mutableStateOf(SessionsUiState(profiles = BOTS, currentProfile = BOTS.first()))
    private var local by mutableStateOf(LocalChatFilter.None)
    private var fontScale by mutableStateOf(1f)
    private var allPicked by mutableStateOf(true)
    private val tapped = mutableListOf<String>()
    private lateinit var view: View

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.resolver = { english ->
            app.resources.getIdentifier(AppStrings.resourceName(english), "string", app.packageName)
                .takeIf { it != 0 }?.let(app.resources::getString)
        }
        assertEquals("Semua", tr("All"))
        val all = AllChats(
            viewModel = CombinedChatsViewModel(MutableStateFlow(emptyList())), marks = emptyList(),
            faceOf = { null }, onOpen = {}, onRename = {}, onDelete = {},
        )
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                ConduitTheme {
                    V2ChatsTab(
                        state = state,
                        stripProfiles = BOTS,
                        botsByName = emptyMap(),
                        botStatuses = emptyMap(),
                        needsYouItems = emptyList(),
                        botPictures = emptyMap(),
                        profilePictures = rememberBotPictures({ null }),
                        projects = emptyList(),
                        searchQuery = "",
                        searchExpanded = false,
                        localFilter = local,
                        needsYouCount = 0,
                        inboxAvailable = true,
                        inboxUnreadCount = 0,
                        collapsedSections = emptySet(),
                        allChats = all.takeIf { allPicked },
                        onPickProfile = { tapped += it },
                        onOpenProfiles = {},
                        onOpenDashboards = {},
                        onSelectFilter = { _, _ -> },
                        onSelectSources = {},
                        onHideSources = {},
                        onToggleSearch = { tapped += "Search chats" },
                        onSearchChange = {},
                        onOpenNeedsYou = { tapped += "Needs you" },
                        onOpenInbox = { tapped += "Inbox" },
                        onOpenGroups = { tapped += "Group Chats" },
                        onNewChat = { tapped += "New chat" },
                        onPulse = {},
                        onProjects = {},
                        onOpenCapabilities = {},
                        onOpenWorkspace = {},
                        onOpenArtifacts = {},
                        onOpenScheduledJobs = {},
                        onOpenReorderPinned = {},
                        onToggleSection = {},
                        categoryActions = ChatCategoryActions(),
                        onOpenChat = { _, _ -> },
                        onAction = { _, _ -> },
                        onRefresh = {},
                        onClearError = {},
                        offersDesktop = false,
                        onRetireDesktopOffer = {},
                    )
                }
            }
        }
    }

    @After fun tearDown() { AppStrings.resolver = null }

    /** The screen as a picture, for a person to look at: only when TABLE_PICTURES names a folder. */
    private fun picture(name: String) {
        val folder = System.getenv("TABLE_PICTURES") ?: return
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(folder).mkdirs()
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun node(what: SemanticsMatcher) = compose.onNode(what, useUnmergedTree = true).fetchSemanticsNode()
    private fun dp(px: Float) = px / (440f / 160f)

    private fun assertWhole(text: SemanticsNode, where: String, lines: Int = 1) {
        val results = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { text.config[SemanticsActions.GetTextLayoutResult].action!!(results) }
        val drawn = results.single()
        // Not hasVisualOverflow: here it compares with the widest the text could be, and is always true.
        val right = (0 until drawn.lineCount).maxOf(drawn::getLineRight)
        val bottom = drawn.getLineBottom(drawn.lineCount - 1)
        assertFalse("$where is cut short", (0 until drawn.lineCount).any(drawn::isLineEllipsized))
        assertTrue("$where is cut: $right x $bottom in ${text.size}", right <= text.size.width + 1f && bottom <= text.size.height + 1f)
        assertTrue("$where takes ${drawn.lineCount} lines", drawn.lineCount <= lines)
        assertEquals("$where is clipped", text.size.width.toFloat(), text.boundsInRoot.width, 1f)
        assertEquals("$where is clipped", text.size.height.toFloat(), text.boundsInRoot.height, 1f)
    }

    /** The pill says all of [label], and every icon is beside or above it, on screen and big enough to tap. */
    private fun assertBarFits(label: String, lines: Int = 1) {
        compose.waitForIdle()
        val where = "\"$label\" at $fontScale"
        val text = node(hasText(label) and hasAnySibling(hasContentDescription(tr("Filter chats"))))
        assertWhole(text, where, lines)
        val icons = ICONS.map { node(hasContentDescription(tr(it))).boundsInRoot }
        icons.forEachIndexed { at, box ->
            assertTrue("$where: ${ICONS[at]} is ${dp(box.width)} x ${dp(box.height)} dp", dp(box.width) >= 35.5f && dp(box.height) >= 43.5f)
            assertTrue("$where: ${ICONS[at]} is off screen", box.left >= 0f && dp(box.right) <= 393f)
            assertFalse("$where: ${ICONS[at]} is over the words", box.overlaps(text.boundsInRoot))
        }
        assertTrue("$where: icons overlap", icons.zipWithNext().all { (a, b) -> a.right <= b.left + 1f })
    }

    @Test fun `every filter is named in full at every text size`() {
        val picks = SessionsFilter.entries.map { it to LocalChatFilter.None } +
            LocalChatFilter.entries.filter { it != LocalChatFilter.None }.map { SessionsFilter.All to it }
        for (scale in SCALES) for ((filter, pick) in picks) {
            fontScale = scale; state = state.copy(filter = filter); local = pick
            val label = if (pick == LocalChatFilter.None) filter.label else pick.label
            compose.waitForIdle()
            picture("saringan-$scale-${label.lowercase().replace(' ', '-')}")
            assertBarFits(label)
        }
    }

    @Test fun `every source is named in full, and several together`() {
        for (scale in SCALES) {
            fontScale = scale
            for (source in SessionSource.entries) {
                state = state.copy(sources = setOf(source))
                assertBarFits(source.label)
            }
            val several = setOf(SessionSource.Telegram, SessionSource.Teams, SessionSource.GoogleChat)
            state = state.copy(sources = several)
            compose.waitForIdle()
            picture("sumber-$scale")
            assertBarFits(several.sorted().joinToString(", ") { it.label }, lines = 2)
        }
    }

    @Test fun `every icon still works beside the longest filter`() {
        state = state.copy(filter = SessionsFilter.InProgress)
        for (icon in ICONS - "More options") compose.onNodeWithContentDescription(tr(icon)).performClick()
        assertEquals(ICONS - "More options", tapped)
        compose.onNodeWithContentDescription(tr("More options")).performClick()
        compose.onNode(hasText(tr("Scheduled Jobs"))).assertExists()
    }

    @Test fun `All is named beside its faces only while it is picked`() {
        val chip = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasContentDescription("Semua")
        val name = hasText("Semua") and hasAnyAncestor(chip)
        for (scale in SCALES) {
            fontScale = scale; allPicked = true
            compose.waitForIdle()
            picture("semua-$scale")
            assertWhole(node(name), "All at $scale")
            compose.onNodeWithContentDescription(BOTS.last(), substring = true, ignoreCase = true).performScrollTo().performClick()
            assertEquals(BOTS.last(), tapped.last())
            compose.onNode(chip).performScrollTo()
            allPicked = false
            compose.waitForIdle()
            compose.onNode(name, useUnmergedTree = true).assertDoesNotExist()
        }
        picture("satu-bot")
    }

    private companion object {
        val BOTS = listOf("laras", "arka", "rakit", "cipta", "pandu", "jajal", "rewang", "framey", "warta")
        val ICONS = listOf("Search chats", "Needs you", "Inbox", "Group Chats", "New chat", "More options")
        /** Ndan's own size, the usual one, and larger ones; the bar stops growing at 1.35. */
        val SCALES = listOf(0.9f, 1f, 1.3f, 2f)
    }
}
