package app.conduit.android.ui

import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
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
import okhttp3.mockwebserver.SocketPolicy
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
 * Pulse in Places and on Bots while it is off, on, unread or unreadable, in the real app.
 * A package name no other test shares gives it a sandbox of its own, as [ConduitApp] sets hooks in many objects.
 * The screen is tall enough to show all of Settings without scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h2600dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.pulseofftest"],
)
class PulseOffIsHiddenTest {
    private enum class Answer { Given, Failed, Missing }

    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private lateinit var screen: ActivityController<MainActivity>
    @Volatile private var on = false
    @Volatile private var cards = ""
    @Volatile private var answer = Answer.Given

    private fun pulse(request: RecordedRequest): String {
        if (request.method == "PUT") on = "\"enabled\":true" in request.body.readUtf8()
        return if ("/pulse/feed" in request.path.orEmpty()) """{"cards":[$cards],"unseen":0}""" else """{"enabled":$on,"running":$on}"""
    }

    @Before fun setUp() {
        LiquidOrbFramePolicy.isHeldStillForTests = true; OrbClock.isHeldStillForTests = true
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        host.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/ws")) return MockResponse().withWebSocketUpgrade(Gateway())
                val aboutPulse = "conduit_push/pulse" in path
                if (aboutPulse && answer == Answer.Failed) return MockResponse().setResponseCode(503)
                if (aboutPulse && answer == Answer.Missing) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                val body = when {
                    aboutPulse -> pulse(request)
                    "/capabilities" in path -> """{"ok":true,"version":"0.300.0","capabilities":["pulse","pulse_feed","artifacts"]}"""
                    else -> """{"ok":true}"""
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
            }
        }
        host.start()
    }

    private fun start() {
        var signedIn: Result<Unit>? = null
        CoroutineScope(Dispatchers.Main).launch {
            signedIn = runCatching {
                app.connection.signIn(Credentials(host.url("/").toString().trimEnd('/'), AuthMode.Token("t")))
            }
        }
        val end = System.nanoTime() + 10_000_000_000
        while (signedIn == null && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        signedIn!!.getOrThrow()
        screen = Robolectric.buildActivity(MainActivity::class.java).setup()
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

    private fun pass(millis: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis)); rule.waitForIdle(); Thread.sleep(10)
    }

    private fun isShown(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    /** Waits until [what] is shown, or isn't, and sees that it stays so once everything has loaded. */
    private fun await(what: SemanticsMatcher, shown: Boolean = true) {
        val end = System.nanoTime() + 15_000_000_000
        while (isShown(what) != shown && System.nanoTime() < end) pass()
        repeat(20) { pass() }
        if (isShown(what) != shown) throw AssertionError("${what.description} shown=${!shown}\non screen: ${onScreen()}")
    }

    private fun onScreen() = rule.onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes().mapNotNull { node ->
        val words = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } +
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
        words.takeIf { it.isNotEmpty() }?.joinToString("/")
    }

    private fun tap(what: SemanticsMatcher) { await(what); rule.onAllNodes(what).onFirst().performClick(); pass() }
    private fun tab(name: String) = tap(
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and (hasText(name) or hasContentDescription(name, substring = true)),
    )
    private fun back() { rule.runOnUiThread { screen.get().onBackPressedDispatcher.onBackPressed() }; pass() }

    private val artifacts = hasText("Artifacts")
    private val pulse = hasText("Pulse")
    private val caughtUp = pulse and hasText("All caught up")
    private val unreadable = pulse and hasText("Couldn't read Pulse")

    @Test fun `off, Pulse is in neither Places nor Bots`() {
        start()
        tab("Places"); await(artifacts); await(pulse, shown = false)
        tab("Bots"); await(artifacts); await(pulse, shown = false)
    }

    @Test fun `Settings turns Pulse on, and it comes back`() {
        start()
        tab("Bots"); await(artifacts)
        tab("Settings"); tap(hasText("What Hermes would bring up on its own"))
        tap(hasText("Enable Pulse")); back()
        tab("Places"); await(caughtUp)
        tab("Bots"); await(pulse)
    }

    @Test fun `on without cards, Pulse is caught up`() {
        on = true
        start()
        tab("Bots"); await(pulse)
        tab("Places"); await(caughtUp)
    }

    @Test fun `on with a card, Places shows it`() {
        on = true
        cards = """{"id":1,"kind":"noticed","level":"push","title":"Water the garden","created_at":${System.currentTimeMillis() / 1000}}"""
        start()
        tab("Places"); await(pulse); await(hasText("Water the garden", substring = true)); await(caughtUp, shown = false)
    }

    @Test fun `unreadable, Pulse stays and says so`() {
        answer = Answer.Failed
        start()
        tab("Bots"); await(pulse)
        tab("Places"); await(unreadable); await(caughtUp, shown = false)
    }

    @Test fun `a failed read takes back All caught up, and the next answer restores it`() {
        on = true
        start()
        tab("Places"); await(caughtUp)
        answer = Answer.Failed
        tab("Bots"); await(pulse); tab("Places"); await(unreadable)
        answer = Answer.Given
        tab("Bots"); tab("Places"); await(caughtUp)
    }

    @Test fun `until Hermes answers, Pulse stays without a claim`() {
        answer = Answer.Missing
        start()
        tab("Bots"); await(pulse)
        tab("Places"); await(pulse); await(caughtUp, shown = false)
    }

    private class Gateway : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready"}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val id = Regex("\"id\":(\\d+|\"[^\"]*\")").find(text)?.groupValues?.get(1) ?: return
            val result = if ("\"profiles.list\"" in text) """{"profiles":[{"name":"default","display_name":"Laras","is_default":true}]}""" else "{}"
            webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    companion object {
        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
