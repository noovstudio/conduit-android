package app.conduit.android.ui

import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.conduit.android.ConduitApp
import app.conduit.android.FakeAesSpi
import app.conduit.android.FakeKeyStoreSpi
import app.conduit.android.MainActivity
import app.conduit.android.data.Credentials
import app.conduit.android.net.AuthMode
import app.conduit.android.ui.orbs.OrbClock
import java.security.Provider
import java.security.Security
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * A past run of a scheduled job opens its chat in the bot that ran it, in the real app on a host that runs as
 * Laras while the job is Atlas's. A run without a chat unfolds its output, and one that is gone says so.
 * A package name no other test shares gives it a sandbox of its own, as [ConduitApp] sets hooks in many objects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h891dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.runhistorytest"],
)
class RunHistoryOpensTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private lateinit var screen: ActivityController<MainActivity>

    /** What Hermes answers when asked for the run's chat, and for the script's document. */
    @Volatile private var chatStatus = 200
    @Volatile private var documentStatus = 200

    @Before fun setUp() {
        LiquidOrbFramePolicy.isHeldStillForTests = true; OrbClock.isHeldStillForTests = true
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(Gateway(sockets))
                var status = 200
                val body = when {
                    path.startsWith("/api/profiles/sessions") && "source=cron" !in path -> """{"sessions":[$LARAS]}"""
                    path.startsWith("/api/cron/jobs/") && "/runs" in path && "profile=atlas" in path -> RUNS
                    path.startsWith("/api/cron/jobs") -> if ("profile=atlas" in path) """[{"id":"j1","name":"Tide check"}]""" else "[]"
                    path.startsWith("/api/sessions/run-1?") && "profile=atlas" in path -> CHAT.also { status = chatStatus }
                    path.substringBefore('?') == "/api/profiles" -> """{"profiles":[{"name":"atlas","path":"/h/profiles/atlas"}]}"""
                    path.startsWith("/api/fs/read-text") && "atlas" in path -> DOCUMENT.also { status = documentStatus }
                    "/capabilities" in path -> """{"ok":true,"version":"0.300.0","capabilities":[]}"""
                    else -> """{"ok":true}"""
                }
                return MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
            }
        }
        host.start()
        var signedIn: Result<Unit>? = null
        CoroutineScope(Dispatchers.Main).launch {
            signedIn = runCatching {
                app.connection.signIn(Credentials(host.url("/").toString().trimEnd('/'), AuthMode.Token("t")))
            }
        }
        val end = System.nanoTime() + 10_000_000_000
        while (signedIn == null && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        signedIn!!.getOrThrow()
        open()
        tap(tab("Chats"))
    }

    @After fun tearDown() {
        runCatching { close() }
        app.connection.signOut()
        val background = app.appScope.coroutineContext.job.apply { cancel() }
        val end = System.nanoTime() + 5_000_000_000
        while (!background.isCompleted && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        runCatching { host.shutdown() }
        LiquidOrbFramePolicy.isHeldStillForTests = false; OrbClock.isHeldStillForTests = false
    }

    private fun open(intent: Intent = Intent(Intent.ACTION_MAIN)) {
        screen = Robolectric.buildActivity(MainActivity::class.java, intent.setClass(app, MainActivity::class.java))
        screen.setup()
    }

    private fun close() { screen.pause().stop().destroy() }

    private fun pass(millis: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.mainClock.advanceTimeBy(millis)  // The search waits on this clock for the typing to rest.
        rule.waitForIdle(); Thread.sleep(10)
    }

    private fun await(what: SemanticsMatcher) {
        val end = System.nanoTime() + 15_000_000_000
        while (rule.onAllNodes(what).fetchSemanticsNodes().isEmpty()) {
            if (System.nanoTime() > end) throw AssertionError("never shown: ${what.description}\non screen: ${shown()}")
            pass()
        }
    }

    private fun shown() = rule.onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes().mapNotNull { node ->
        val words = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } +
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
        words.takeIf { it.isNotEmpty() }?.joinToString("/")
    }

    private fun tap(what: SemanticsMatcher) { await(what); rule.onAllNodes(what).onFirst().performClick(); pass() }
    private fun tab(name: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and (hasText(name) or hasContentDescription(name, substring = true))
    private fun chip(name: String) =
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasContentDescription(name, substring = true)

    /** Atlas's job, opened from Tasks with [pick] chosen in Chats. */
    private fun openHistory(pick: String) {
        tap(chip("Atlas")); repeat(20) { pass() }
        if (pick != "Atlas") { tap(chip(pick)); repeat(10) { pass() } }
        tap(tab("Tasks"))
        tap(hasText("Scheduled", substring = true) and hasClickAction())
        tap(hasText("Tide check") and hasClickAction())
        await(hasText("Evening tide"))
    }

    private fun tapRun(name: String) {
        await(hasText(name))
        rule.onAllNodes(hasText(name)).onFirst().performScrollTo().performClick()
        pass()
    }

    private fun assertChatOpened() {
        val end = System.nanoTime() + 15_000_000_000
        while (rule.onAllNodes(tab("Tasks")).fetchSemanticsNodes().isNotEmpty() ||
            rule.onAllNodes(hasText("Run history")).fetchSemanticsNodes().isNotEmpty() ||
            rule.onAllNodes(hasText("Evening tide")).fetchSemanticsNodes().isEmpty()
        ) {
            if (System.nanoTime() > end) throw AssertionError("the run's chat didn't open; on screen: ${shown()}")
            pass()
        }
    }

    @Test fun `a run opens its chat while All is picked`() { openHistory("All"); tapRun("Evening tide"); assertChatOpened() }

    @Test fun `a run opens its chat while its bot is picked`() { openHistory("Atlas"); tapRun("Evening tide"); assertChatOpened() }

    @Test fun `a chat that is gone or fails to load says so, and the next tap tries again`() {
        openHistory("All")
        chatStatus = 404; tapRun("Evening tide"); await(hasText("That chat is no longer available."))
        chatStatus = 500; tapRun("Evening tide"); await(hasText("Couldn't open that chat. Try again."))
        chatStatus = 200; tapRun("Evening tide"); assertChatOpened()
    }

    @Test fun `a script's run unfolds what it printed, or why it can't`() {
        openHistory("All")
        documentStatus = 500; tapRun("Tide table"); await(hasText("Couldn't load the output", substring = true))
        documentStatus = 200; tapRun("Tide table"); await(hasText("High tide at nine."))
        tapRun("No such script"); await(hasText("tide.sh was not found"))
        tapRun("Nothing kept"); await(hasText("No output recorded."))
    }

    /** Hermes with the bots Laras (the default profile) and Atlas. */
    private class Gateway(private val sockets: MutableList<WebSocket>) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            sockets += webSocket
            webSocket.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready"}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val id = Regex("\"id\":(\\d+|\"[^\"]*\")").find(text)?.groupValues?.get(1) ?: return
            val result = if ("\"profiles.list\"" in text) BOTS else "{}"
            webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    companion object {
        private const val BOTS =
            """{"profiles":[{"name":"default","display_name":"Laras","is_default":true},{"name":"atlas","display_name":"Atlas"}]}"""
        private val NOW = System.currentTimeMillis() / 1000
        private val LARAS = """{"id":"laras-1","title":"Laras note","profile":"default","message_count":2,"last_active":$NOW}"""

        private val CHAT =
            """{"id":"run-1","title":"Evening tide","profile":"atlas","source":"cron","message_count":2,"last_active":$NOW,"pinned":0,"archived":0,"hidden":0}"""
        private const val RUNS = """{"runs":[{"id":"run-1","title":"Evening tide","source":"cron","profile":"atlas"},
            {"id":"cron_output:j1:2027-01-02_07-00-00","title":"Tide table","source":"cron_output"},
            {"id":"cron_output:j1:exec:0","title":"No such script","preview":"tide.sh was not found","source":"cron_output"},
            {"id":"cron_output:j1:latest","title":"Nothing kept","source":"cron_output"}]}"""
        private const val DOCUMENT =
            """{"text":"# Cron Job: Tide\\n\\n**Mode:** no_agent (script)\\n\\n---\\n\\nHigh tide at nine.\\n","binary":false}"""

        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
