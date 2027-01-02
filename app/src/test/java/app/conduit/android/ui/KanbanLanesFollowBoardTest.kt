package app.conduit.android.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import app.conduit.android.data.AppStrings
import app.conduit.android.data.KanbanApi
import app.conduit.android.net.AuthMode
import app.conduit.android.net.DashboardHttp
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val LANES = listOf("triage", "todo", "scheduled", "ready", "running", "blocked", "review", "done")

/** The lane chips and the lanes below them on a phone, through the whole Tasks screen: another board, a swipe, a reload, a search. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Without it words have no width and every chip fits.
@Config(sdk = [35], application = Application::class, qualifiers = "w392dp-h894dp-xhdpi")
class KanbanLanesFollowBoardTest {
    @get:Rule val compose = createComposeRule()

    private val host = MockWebServer()

    /** Lanes with a card, by board; the card is named after its lane and [round]. */
    private val filled = mutableMapOf("full" to LANES - "triage", "quiet" to listOf("done"))
    @Volatile private var round = 1

    @Before fun setUp() {
        AppStrings.resolver = null
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val body = if (url.encodedPath.endsWith("/boards")) {
                    """{"current":"full","boards":[{"slug":"full","name":"Full"},{"slug":"quiet","name":"Quiet"}]}"""
                } else {
                    val board = url.queryParameter("board")!!
                    LANES.joinToString(",", """{"columns":[""", "]}") { lane ->
                        val card = """{"id":"$board-$lane","title":"$board $lane $round","status":"$lane"}"""
                        """{"name":"$lane","tasks":[${card.takeIf { lane in filled.getValue(board) }.orEmpty()}]}"""
                    }
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
            }
        }
        host.start()
        val api = KanbanApi(DashboardHttp(host.url("/").toString().trimEnd('/'), AuthMode.Token("t"), OkHttpClient()))
        val connection = object : ConduitConnection by FakeConnection() {
            override fun kanbanApi() = api
        }
        compose.setContent { MaterialTheme { TasksScreen(connection) } }
        await("full todo 1")
    }

    @After fun tearDown() { host.shutdown() }

    private fun await(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    /** Kanban and Scheduled Jobs above are tabs; the chips are buttons. */
    private val anyChip = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun tapChip(name: String) {
        compose.onNode(anyChip and hasText(name)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun pick(from: String, to: String, card: String) {
        compose.onNode(hasText(from) and hasClickAction()).performClick()
        compose.onNode(hasText(to) and hasClickAction()).performClick()
        await(card)
    }

    private fun swipeChips() {
        val y = compose.onAllNodes(anyChip).fetchSemanticsNodes().first().boundsInRoot.center.y
        repeat(4) {
            compose.onRoot().performTouchInput { swipe(center.copy(x = width * 0.9f, y = y), center.copy(x = width * 0.1f, y = y)) }
            compose.waitForIdle()
        }
    }

    /** The one marked chip is [name]'s and it is whole on the screen; returns where it starts. */
    private fun assertOpen(name: String): Float {
        compose.waitForIdle()
        val chips = compose.onAllNodes(anyChip)
            .fetchSemanticsNodes()
        fun words(node: SemanticsNode) =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        val marked = chips.filter { it.config[SemanticsProperties.Selected] }
        assertEquals("marked, of ${chips.map(::words)}", listOf(name), marked.map { words(it).first() })
        val box = marked.single().let { it.positionInRoot.x..(it.positionInRoot.x + it.size.width) }
        val width = compose.onRoot().fetchSemanticsNode().size.width.toFloat()
        assertTrue("$name is at $box of $width", box.start >= 0f && box.endInclusive <= width)
        return box.start
    }

    private fun assertLane(card: String) {
        val node = compose.onAllNodesWithText(card).fetchSemanticsNodes().firstOrNull()
        val width = compose.onRoot().fetchSemanticsNode().size.width
        assertTrue("$card is at ${node?.positionInRoot}", node != null && node.positionInRoot.x in 0f..width / 2f)
    }

    private val leftEdge get() = compose.onRoot().fetchSemanticsNode().size.width * 0.1f

    @Test fun `a board with only Done opens there after a full one whose chips were scrolled`() {
        swipeChips()
        pick("Full", "Quiet", "quiet done 1")
        assertTrue(assertOpen("Done") < leftEdge)
        assertLane("quiet done 1")
    }

    @Test fun `a full board opens on its first lane after one with only Done`() {
        pick("Full", "Quiet", "quiet done 1")
        swipeChips()
        compose.onNode(hasText("Quiet") and hasClickAction()).performClick()
        compose.onNode(hasText("Full") and hasClickAction()).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("quiet done 1").fetchSemanticsNodes().isEmpty() }
        assertTrue(assertOpen("To Do") < leftEdge)
        assertLane("full todo 1")
    }

    @Test fun `the chips follow a swipe over the lanes and a tap`() {
        assertOpen("To Do")
        repeat(8) { compose.onRoot().performTouchInput { swipeLeft() }; compose.waitForIdle() }
        assertOpen("Done")
        assertLane("full done 1")
        tapChip("Review")
        assertOpen("Review")
        assertLane("full review 1")
    }

    @Test fun `a reload keeps the lane in view when a lane before it fills and another empties`() {
        tapChip("Ready")
        assertOpen("Ready")
        filled["full"] = LANES - "scheduled" // Triage, before all others, fills.
        round = 2
        compose.onNodeWithContentDescription("Refresh board").performClick()
        await("full ready 2")
        assertOpen("Ready")
        assertLane("full ready 2")
    }

    @Test fun `a search keeps the open lane's chip in view and so does ending it`() {
        swipeChips()
        tapChip("Done")
        compose.onNodeWithContentDescription("Search tasks").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("done")
        assertOpen("Done")
        assertLane("full done 1")
        compose.onNodeWithContentDescription("Clear search").performClick()
        assertOpen("Done")
        assertLane("full done 1")
    }
}
