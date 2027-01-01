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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
 * The top of a chat names it, whichever bot it belongs to and however it was opened, in the real app on a
 * host that runs as Laras while the chats are Atlas's.
 * A package name no other test shares gives it a sandbox of its own, as [ConduitApp] sets hooks in many objects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h891dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.chattitletest"],
)
class ChatTitleTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private lateinit var screen: ActivityController<MainActivity>

    /** Atlas's chats: id to title. */
    @Volatile private var titles = mapOf("atlas-1" to "Atlas note", "atlas-2" to LONG, "atlas-3" to "")

    @Before fun setUp() {
        LiquidOrbFramePolicy.isHeldStillForTests = true; OrbClock.isHeldStillForTests = true
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(Gateway(sockets))
                val body = when {
                    path.startsWith("/api/profiles/sessions") && "source=cron" !in path ->
                        """{"sessions":[${(listOf(LARAS) + titles.keys.map { row(it, "false") }).joinToString(",")}]}"""
                    path.startsWith("/api/sessions/search") ->
                        if ("profile=atlas" in path) """{"results":[{"session_id":"atlas-1","title":"${titles["atlas-1"]}","snippet":"the >>>ferry<<< leaves"}]}"""
                        else """{"results":[]}"""
                    path.substringBefore('?').removePrefix("/api/sessions/") in titles && "profile=atlas" in path ->
                        row(path.substringBefore('?').removePrefix("/api/sessions/"), "0").replace(Regex(""""preview":"[^"]*","""), "")  // As Hermes 0.23 does.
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

    private fun showChats() = tap(tab("Chats"))

    private fun row(id: String, off: String) =
        """{"id":"$id","title":"${titles[id]}","preview":"How $id began","profile":"atlas","message_count":2,""" +
            """"last_active":$NOW,"pinned":$off,"archived":$off,"hidden":$off}"""

    private fun back() { rule.runOnUiThread { screen.get().onBackPressedDispatcher.onBackPressed() }; pass() }

    /** A chat covers the list, its top reads [title], and still does once everything has loaded. */
    private fun assertTitle(title: String) {
        val end = System.nanoTime() + 15_000_000_000
        fun listed() = rule.onAllNodes(tab("Chats")).fetchSemanticsNodes().isNotEmpty()
        while (listed() || rule.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty()) {
            if (System.nanoTime() > end) throw AssertionError("the chat isn't named $title; on screen: ${shown()}")
            pass()
        }
        repeat(20) { pass(100) }
        if (listed() || rule.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty()) {
            throw AssertionError("the chat didn't stay named $title; on screen: ${shown()}")
        }
    }

    private fun notification(id: String) = Intent().apply { putPushTapExtras(PushTap(sessionId = id, profile = "atlas")) }

    @Test fun `opened from All`() {
        tap(chip("All"))
        tap(hasText("Atlas note")); assertTitle("Atlas note"); back()
        tap(hasText(LONG)); assertTitle(LONG)
    }

    @Test fun `opened from its bot`() {
        tap(chip("Atlas"))
        tap(hasText("Atlas note")); assertTitle("Atlas note"); back()
        tap(hasText(LONG)); assertTitle(LONG)
    }

    @Test fun `opened from a search for words said in it`() {
        tap(chip("All"))
        tap(hasContentDescription("Search"))
        await(hasSetTextAction()); rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("ferry")
        tap(hasText("Atlas note")); assertTitle("Atlas note")
    }

    @Test fun `opened from a notification, with the app open or closed`() {
        screen.newIntent(notification("atlas-1")); assertTitle("Atlas note")
        close(); open(notification("atlas-2")); assertTitle(LONG)
    }

    @Test fun `without a title it goes by how it began, until Hermes names it`() {
        screen.newIntent(notification("atlas-3")); assertTitle("How atlas-3 began")
        rename("atlas-3", "Ferries"); assertTitle("Ferries")
    }

    @Test fun `renamed elsewhere while it is open`() {
        tap(chip("All"))
        tap(hasText("Atlas note")); assertTitle("Atlas note")
        rename("atlas-1", "Atlas plan"); assertTitle("Atlas plan")
    }

    private fun rename(id: String, title: String) {
        titles = titles + (id to title)
        sockets.forEach { it.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"sessions.changed"}}""") }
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
        private const val LONG = "Comparing every train, bus and ferry between Lisbon, Porto and the Azores for spring"
        private val NOW = System.currentTimeMillis() / 1000
        private val LARAS = """{"id":"laras-1","title":"Laras note","profile":"default","message_count":2,"last_active":$NOW}"""

        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
