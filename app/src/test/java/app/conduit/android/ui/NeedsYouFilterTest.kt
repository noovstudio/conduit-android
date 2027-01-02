package app.conduit.android.ui

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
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
import java.util.concurrent.ConcurrentHashMap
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
 * Chats > Filter > Needs you lists what waits on the user, every bot's, in the real app on a host with two bots.
 * A package name no other test shares gives it a sandbox of its own, as [ConduitApp] sets hooks in many objects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h891dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.needsyoufiltertest"],
)
class NeedsYouFilterTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private lateinit var screen: ActivityController<MainActivity>

    @Before fun setUp() {
        waiting.clear()
        LiquidOrbFramePolicy.isHeldStillForTests = true; OrbClock.isHeldStillForTests = true
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(Gateway())
                val body = when {
                    path.startsWith("/api/profiles/sessions") && "source=cron" !in path -> CHATS
                    "/capabilities" in path -> """{"ok":true,"version":"0.343.0","capabilities":["waiting-list"]}"""
                    path.startsWith("/api/plugins/conduit_push/waiting") -> {
                        val bot = request.requestUrl?.queryParameter("profile") ?: "default"
                        """{"ok":true,"waiting":[${waiting[bot].orEmpty()}]}"""
                    }
                    else -> """{"ok":true}"""
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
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
        showChats()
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

    private fun open(intent: Intent = Intent(Intent.ACTION_MAIN), saved: Bundle? = null) {
        screen = Robolectric.buildActivity(MainActivity::class.java, intent.setClass(app, MainActivity::class.java))
        if (saved == null) screen.setup() else screen.create(saved).start().restoreInstanceState(saved).resume().visible()
    }

    private fun close() { screen.pause().stop().destroy() }

    /** The screen's own delays, as between two reads of the list, run on Compose's clock, not on the looper's. */
    private fun pass(millis: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.mainClock.advanceTimeBy(millis); rule.waitForIdle(); Thread.sleep(10)
    }

    private fun await(what: SemanticsMatcher, shown: Boolean = true, step: Long = 50) {
        val end = System.nanoTime() + 30_000_000_000
        while (isShown(what) != shown) {
            if (System.nanoTime() > end) throw AssertionError("never shown=$shown: ${what.description}\non screen: ${shown()}")
            pass(step)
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
    private fun picked(name: String) = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and chip(name)

    private fun showChats() = tap(tab("Chats"))
    private fun pick(name: String) { tap(chip(name)); assertPicked(name) }

    private fun isShown(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
    private fun assertShown(what: SemanticsMatcher, shown: Boolean) =
        assertEquals("${what.description}; on screen: ${shown()}", shown, isShown(what))

    private fun assertPicked(name: String) {
        await(picked(name)); await(hasText(if (name == "Atlas") "Atlas note" else "Laras note")); repeat(10) { pass() }
        assertShown(picked(name), true)
        for ((bot, chat) in listOf("Laras" to "Laras note", "Atlas" to "Atlas note")) {
            assertShown(hasText(chat), name == "All" || name == bot)
        }
    }

    private fun back() { rule.runOnUiThread { screen.get().onBackPressedDispatcher.onBackPressed() }; pass() }

    /** Waits until a chat covers the list. */
    private fun awaitChat() {
        val end = System.nanoTime() + 15_000_000_000
        while (rule.onAllNodes(tab("Chats")).fetchSemanticsNodes().isNotEmpty()) {
            assertTrue("no chat opened; on screen: ${shown()}", System.nanoTime() < end)
            pass()
        }
    }

    private fun filter(name: String) {
        rule.onNodeWithContentDescription("Filter chats").performClick(); pass()
        tap(hasText(name)); repeat(10) { pass() }
    }

    private val larasAsks = hasText("Water the plants?")
    private val atlasAsks = hasText("Book the van")
    private val closeList = hasContentDescription("Close Needs you")

    private fun bothWait() {
        waiting["default"] = wait("w1", "laras-2", "Water the plants?", "question")
        waiting["atlas"] = wait("w2", "atlas-2", "Book the van", "approval")
        // The list is read every 20 seconds.
        await(hasContentDescription("2 waiting"), step = 500)
    }

    @Test fun `it lists what every bot waits for, not unread chats, and leaves the picked bot alone`() {
        for (name in listOf("All", "Atlas", "Laras")) {
            pick(name); bothWait()
            filter("Needs you")
            await(closeList)
            assertShown(larasAsks, true); assertShown(atlasAsks, true)
            assertShown(hasText("Laras · Question", substring = true), true)
            assertShown(hasText("Atlas · Approval needed", substring = true), true)
            assertShown(hasText("2 waiting"), true)
            assertShown(hasText("Unread chats"), false)
            tap(closeList); repeat(10) { pass() }
            assertShown(closeList, false)
            assertPicked(name)
        }
    }

    @Test fun `opening one and going back keeps All`() {
        pick("All"); bothWait()
        filter("Needs you"); await(closeList)
        tap(atlasAsks); awaitChat(); back()
        assertPicked("All")
    }

    /** Hermes' list of running chats, read on its own, goes on saying Atlas waits: that must not bring the wait back. */
    @Test fun `an answered one leaves the list and the count`() {
        pick("All"); bothWait()
        filter("Needs you"); await(closeList)
        waiting.remove("atlas")
        await(atlasAsks, shown = false, step = 500); repeat(20) { pass(100) }
        assertShown(atlasAsks, false); assertShown(larasAsks, true)
        assertShown(hasText("1 waiting"), true)
        tap(closeList); await(hasContentDescription("1 waiting"))
    }

    @Test fun `with only unread chats nothing needs you`() {
        pick("All"); repeat(20) { pass(100) }
        assertShown(hasContentDescription("Needs you"), true)
        filter("Needs you")
        await(hasText("Nothing needs you"))
        assertShown(hasText("waiting", substring = true), false)
        tap(closeList); repeat(10) { pass() }
        assertPicked("All")
    }

    @Test fun `unread still lists the picked bot's unread chats`() {
        assertPicked("Laras"); await(hasText("Laras read"))
        filter("Unread")
        await(hasText("Laras read"), shown = false)
        assertShown(hasText("Laras note"), true); assertShown(hasText("Atlas note"), false)
    }

    /** Hermes with the bots Laras (the default profile), Atlas and Chef. */
    private class Gateway : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready"}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val id = Regex("\"id\":(\\d+|\"[^\"]*\")").find(text)?.groupValues?.get(1) ?: return
            val result = when {
                "\"profiles.list\"" in text -> BOTS
                "\"session.active_list\"" in text && "\"atlas\"" in text && waiting.isNotEmpty() ->
                    """{"sessions":[{"id":"live-2","session_key":"atlas-2","status":"waiting","source":"desktop","title":"Book the van"}]}"""
                else -> "{}"
            }
            webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    companion object {
        /** What the host's waiting list holds, by bot. */
        private val waiting = ConcurrentHashMap<String, String>()
        private fun wait(id: String, chat: String, title: String, kind: String) =
            """{"id":"$id","kind":"$kind","session_ids":["$chat"],"title":"$title","at":1700000000.0}"""
        private const val BOTS =
            """{"profiles":[{"name":"default","display_name":"Laras","is_default":true},{"name":"atlas","display_name":"Atlas"},{"name":"chef","display_name":"Chef"}]}"""
        private val CHATS = (System.currentTimeMillis() / 1000).let { now ->
            """{"sessions":[{"id":"laras-1","title":"Laras note","profile":"default","message_count":2,"last_active":$now,"unread":true},""" +
                """{"id":"laras-3","title":"Laras read","profile":"default","message_count":2,"last_active":$now},""" +
                """{"id":"atlas-1","title":"Atlas note","profile":"atlas","message_count":2,"last_active":$now,"unread":true}]}"""
        }

        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
