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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import app.conduit.android.ConduitApp
import app.conduit.android.FakeAesSpi
import app.conduit.android.FakeKeyStoreSpi
import app.conduit.android.MainActivity
import app.conduit.android.data.Credentials
import app.conduit.android.net.AuthMode
import app.conduit.android.push.PushTap
import app.conduit.android.push.putPushTapExtras
import app.conduit.android.ui.orbs.OrbClock
import java.security.Provider
import java.security.Security
import java.time.Duration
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
 * The Chats tab opens as it was left, All or one bot, in the real app on a host with two bots.
 * A package name no other test shares gives it a sandbox of its own, as [ConduitApp] sets hooks in many objects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h891dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.chatspicktest"],
)
class ChatsPickIsKeptTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private lateinit var screen: ActivityController<MainActivity>

    @Before fun setUp() {
        LiquidOrbFramePolicy.isHeldStillForTests = true; OrbClock.isHeldStillForTests = true
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(Gateway())
                val body = when {
                    path.startsWith("/api/profiles/sessions") && "source=cron" !in path -> CHATS
                    "/capabilities" in path -> """{"ok":true,"version":"0.300.0","capabilities":[]}"""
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

    private fun pass(millis: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis)); rule.waitForIdle(); Thread.sleep(10)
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
    private fun picked(name: String) = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and chip(name)

    private fun showChats() = tap(tab("Chats"))
    private fun pick(name: String) { tap(chip(name)); assertPicked(name) }

    /** [name] is the pick, and stays it once everything has loaded; its chats are the ones listed. */
    private fun assertPicked(name: String) {
        await(picked(name))
        await(hasText(if (name == "Atlas") "Atlas note" else "Laras note"))
        repeat(20) { pass(100) }
        await(picked(name))
        for ((bot, chat) in listOf("Laras" to "Laras note", "Atlas" to "Atlas note")) {
            val listed = rule.onAllNodesWithText(chat).fetchSemanticsNodes().isNotEmpty()
            check(listed == (name == "All" || name == bot)) { "$chat listed=$listed with $name picked; on screen: ${shown()}" }
        }
    }

    private fun back() { rule.runOnUiThread { screen.get().onBackPressedDispatcher.onBackPressed() }; pass() }

    /** Waits until a chat covers the list. */
    private fun awaitChat() {
        val end = System.nanoTime() + 15_000_000_000
        while (rule.onAllNodes(tab("Chats")).fetchSemanticsNodes().isNotEmpty()) {
            check(System.nanoTime() < end) { "no chat opened; on screen: ${shown()}" }
            pass()
        }
    }

    private fun notification() = Intent().apply { putPushTapExtras(PushTap(sessionId = "laras-1", profile = "default")) }

    @Test fun `another tab and back`() {
        for (name in listOf("All", "Atlas")) {
            pick(name)
            tap(tab("Settings")); showChats()
            assertPicked(name)
        }
    }

    @Test fun `a chat and back to the list`() {
        pick("All")
        tap(hasText("Laras note")); awaitChat(); back()
        assertPicked("All")
        pick("Atlas")
        tap(hasText("Atlas note")); awaitChat(); back()
        assertPicked("Atlas")
    }

    @Test fun `the background and back`() {
        for (name in listOf("All", "Atlas")) {
            pick(name)
            screen.pause().stop(); screen.start().resume()
            assertPicked(name)
            // Android may end the screen meanwhile, and hands back what it saved.
            val saved = Bundle()
            screen.pause().stop().saveInstanceState(saved).destroy()
            open(saved = saved); showChats()
            assertPicked(name)
        }
    }

    @Test fun `closed and opened again`() {
        for (name in listOf("All", "Atlas", "All", "Laras")) {
            pick(name)
            close(); open(); showChats()
            assertPicked(name)
        }
    }

    @Test fun `a notification opens Laras's chat, with the app closed or open`() {
        for (name in listOf("All", "Atlas")) {
            pick(name)
            close(); open(notification()); awaitChat(); back(); showChats()
            assertPicked(name)
            screen.newIntent(notification()); awaitChat(); back()
            assertPicked(name)
        }
    }

    @Test fun `the Scheduled filter lists one bot and keeps All for later`() {
        pick("All")
        rule.onNodeWithContentDescription("Filter chats").performClick(); pass()
        tap(hasText("Scheduled")); await(picked("Laras"))
        close(); open(); showChats()
        assertPicked("All")
    }

    /** Hermes with the bots Laras (the default profile) and Atlas. */
    private class Gateway : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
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
        private val CHATS = (System.currentTimeMillis() / 1000).let { now ->
            """{"sessions":[{"id":"laras-1","title":"Laras note","profile":"default","message_count":2,"last_active":$now},""" +
                """{"id":"atlas-1","title":"Atlas note","profile":"atlas","message_count":2,"last_active":$now}]}"""
        }

        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
