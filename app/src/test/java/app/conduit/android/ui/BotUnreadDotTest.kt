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
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
 * Bots shows which Bot Chats have an unread reply, by Hermes' own read mark, in the real app.
 * Everything goes through the host, so this file also compiles on the code before the dots.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h891dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.botunreadtest"],
)
class BotUnreadDotTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private lateinit var screen: ActivityController<MainActivity>

    /** When each Bot Chat was last read, as Hermes keeps it: null never, 0 marked unread. */
    private val readAt = ConcurrentHashMap(mapOf("laras-main" to "2000", "atlas-main" to "500"))

    /** When each Bot Chat got its last reply. Hermes' own `last_active` stays at 1000: it is written once a minute at most. */
    private val repliedAt = ConcurrentHashMap(mapOf("laras-main" to 1000, "atlas-main" to 1000))
    private val sockets = CopyOnWriteArrayList<WebSocket>()

    @Before fun setUp() {
        LiquidOrbFramePolicy.isHeldStillForTests = true; OrbClock.isHeldStillForTests = true
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(Gateway())
                val chat = readAt.keys.firstOrNull { path.substringBefore('?') == "/api/sessions/$it" }
                if (chat != null && request.method == "PATCH") {
                    mark(chat, if ("\"unread\":true" in request.body.readUtf8()) "0" else "2000")
                }
                val body = when {
                    chat != null -> """{"id":"$chat","last_activity_at":1000,"last_read_at":${readAt[chat]}}"""
                    path.substringBefore('?').endsWith("/sessions/last-visible") ->
                        """{"ok":true,"sessions":{${repliedAt.entries.joinToString { "\"${it.key}\":${it.value}" }}}}"""
                    path.startsWith("/api/profiles/sessions") -> """{"sessions":[]}"""
                    "/muted-chats" in path -> """{"ok":true,"chats":[{"session_ids":["atlas-main"],"remaining_s":null}]}"""
                    "/capabilities" in path -> """{"ok":true,"version":"0.300.0","capabilities":["chat-mute"]}"""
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
        screen = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).setClass(app, MainActivity::class.java)).setup()
        tab("Bots").let { await(it); rule.onAllNodes(it).onFirst().performClick() }
        await(bot("Atlas")); await(bot("Laras"))
    }

    @After fun tearDown() {
        runCatching { screen.pause().stop().destroy() }
        app.connection.signOut()
        val background = app.appScope.coroutineContext.job.apply { cancel() }
        val end = System.nanoTime() + 5_000_000_000
        while (!background.isCompleted && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        runCatching { host.shutdown() }
        LiquidOrbFramePolicy.isHeldStillForTests = false; OrbClock.isHeldStillForTests = false
    }

    /** Hermes keeps the mark and tells every app that a chat changed. */
    private fun mark(chat: String, at: String) {
        readAt[chat] = at
        changed()
    }

    private fun reply(chat: String, at: Int) {
        repliedAt[chat] = at
        changed()
    }

    private fun changed() {
        sockets.forEach { it.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"sessions.changed","payload":{}}}""") }
    }

    /** The screen's own waits run on Compose's clock, which stands still unless it is moved. */
    private fun pass(millis: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis)); rule.mainClock.advanceTimeBy(millis); rule.waitForIdle(); Thread.sleep(10)
    }

    private fun shows(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    private fun await(what: SemanticsMatcher, shown: Boolean = true) {
        val end = System.nanoTime() + 15_000_000_000
        while (shows(what) != shown) {
            if (System.nanoTime() > end) throw AssertionError("${if (shown) "never shown" else "still shown"}: ${what.description}")
            pass()
        }
    }

    private fun tab(name: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and (hasText(name) or hasContentDescription(name, substring = true))
    private fun bot(name: String) = hasContentDescription("Open $name")
    private fun unread(name: String) = bot(name) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Unread")
    private val tabDot = tab("Bots, New")

    private fun choose(bot: String, item: String) {
        rule.onAllNodes(bot(bot)).onFirst().performTouchInput { longClick() }
        await(hasText(item)); rule.onAllNodes(hasText(item)).onFirst().performClick(); pass()
    }

    @Test fun `an unread reply marks its bot and the tab until it is read elsewhere`() {
        await(unread("Atlas")); await(tabDot)
        assertTrue("Laras was read", !shows(unread("Laras")))
        mark("atlas-main", "2000")
        await(unread("Atlas"), shown = false); await(tabDot, shown = false)
    }

    @Test fun `every reply within a minute brings the dot back after the one before was read`() {
        await(unread("Atlas")); await(tabDot)
        for (at in listOf(1020, 1040)) {
            mark("atlas-main", "${at - 10}")
            await(unread("Atlas"), shown = false); await(tabDot, shown = false)
            reply("atlas-main", at)
            await(unread("Atlas")); await(tabDot)
        }
    }

    @Test fun `Mark as Unread and Mark as Read reach Hermes`() {
        await(unread("Atlas"))
        choose("Laras", "Mark as Unread")
        await(unread("Laras")); assertTrue(readAt["laras-main"] == "0")
        choose("Laras", "Mark as Read")
        await(unread("Laras"), shown = false); assertTrue(readAt["laras-main"] == "2000")
    }

    /** Hermes with the bots Laras (the default profile) and Atlas, each with its Bot Chat. */
    private inner class Gateway : WebSocketListener() {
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
        private fun bot(name: String, label: String, chat: String) =
            """{"name":"$name","display_name":"$label","is_default":${name == "default"},""" +
                """"canonical_session":{"id":"$chat","resolved_id":"$chat","root_title":"Bot Chat","last_active":1000}}"""
        private val BOTS = """{"profiles":[${bot("default", "Laras", "laras-main")},${bot("atlas", "Atlas", "atlas-main")}]}"""

        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
