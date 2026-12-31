package app.conduit.android.ui

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.conduit.android.data.ArtifactsApi
import app.conduit.android.data.NotifierPluginCapabilities
import app.conduit.android.net.AuthMode
import app.conduit.android.net.DashboardHttp
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Remove from Artifacts, Undo, Show Removed and Put Back, against a host that keeps what was taken out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1400dp")
class ArtifactRemovalUiTest {
    @get:Rule val compose = createComposeRule()

    @Volatile private var out = false
    @Volatile private var refuses = false
    private val sent = CopyOnWriteArrayList<String>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "POST") {
                    if (refuses) return MockResponse().setResponseCode(400)
                    val body = request.body.readUtf8()
                    sent += body
                    out = body.startsWith("{\"remove\"")
                    return MockResponse().setBody("""{"ok":true,"changed":1}""")
                }
                val shown = !out || request.requestUrl!!.queryParameter("removed") == "show"
                val row = """{"kind":"file","source":"written","name":"notes.txt","path":"/notes.txt","exists":true,
                    "session_id":"s","session_title":"t","message_id":1,"timestamp":1,"removed":$out}"""
                return MockResponse().setBody("""{"ok":true,"items":[${if (shown) row else ""}]}""")
            }
        }
        start()
    }

    @After fun tearDown() = server.shutdown()

    private fun show(vararg capabilities: String) {
        val api = ArtifactsApi(DashboardHttp(server.url("/").toString().trimEnd('/'), AuthMode.Token("t"), OkHttpClient()))
        val fake = FakeConnection().apply { pluginCapabilities.value = NotifierPluginCapabilities.reported(capabilities.toSet()) }
        val connection = object : ConduitConnection by fake { override fun artifactsApi() = api }
        compose.setContent {
            ConduitTheme { ArtifactsScreen(connection, "default", emptyList(), null, {}, {}, chatScoped = false) }
        }
        waitFor("notes.txt")
    }

    private fun waitFor(text: String, count: Int = 1) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == count }

    private fun menu(entry: String) {
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText(entry).performClick()
    }

    @Test
    fun `an artifact leaves the list, comes back with Undo, and is put back from the removed ones`() {
        show(ArtifactsApi.REMOVE_CAPABILITY)
        menu("Remove from Artifacts")
        waitFor("notes.txt", 0)
        compose.onNodeWithText("Undo").performClick()
        waitFor("notes.txt")
        waitFor("Undo", 0)

        menu("Remove from Artifacts")
        waitFor("notes.txt", 0)
        compose.onNodeWithText("Show Removed").performScrollTo().performClick()
        waitFor("notes.txt")
        menu("Put Back")
        waitFor("Undo", 0)
        compose.onNodeWithText("Show Removed").performClick()
        compose.waitForIdle()
        waitFor("notes.txt")
        val remove = """{"remove":["/notes.txt"]}"""
        val restore = """{"restore":["/notes.txt"]}"""
        assertEquals(listOf(remove, restore, remove, restore), sent.toList())
    }

    @Test
    fun `a removal the host refuses leaves the artifact listed and says so`() {
        refuses = true
        show(ArtifactsApi.REMOVE_CAPABILITY)
        menu("Remove from Artifacts")
        waitFor("Couldn’t remove from Artifacts")
        waitFor("notes.txt")
        waitFor("Undo", 0)
    }

    @Test
    fun `a plugin without it offers nothing`() {
        show("feeds")
        compose.onNodeWithContentDescription("More").performClick()
        waitFor("Copy Path")
        waitFor("Remove from Artifacts", 0)
        waitFor("Show Removed", 0)
        assertEquals(1, compose.onAllNodesWithContentDescription("More").fetchSemanticsNodes().size)
    }
}
