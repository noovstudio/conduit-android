package app.conduit.android.ui

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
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
import org.junit.Assert.assertEquals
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
        created.clear()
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

    private fun notification(chat: String = "laras-1") = Intent().apply { putPushTapExtras(PushTap(sessionId = chat, profile = "default")) }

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

    /** The heading of today's chats, which opens and closes them. */
    private val today = hasText("Today") and hasClickAction()

    private fun assertListed(vararg chats: String) {
        repeat(20) { pass(100) }
        assertEquals(chats.toList(), listOf("Laras note", "Atlas note", "Laras recipe").filter { isShown(hasText(it)) })
    }

    @Test fun `a section closed under All stays closed after a relaunch, and in one bot's list`() {
        pick("All")
        tap(today); assertListed()
        close(); open(); showChats()
        await(picked("All")); await(today); assertListed()
        tap(chip("Atlas")); await(picked("Atlas")); await(today); assertListed()
        tap(today); assertListed("Atlas note")
        tap(chip("All")); await(picked("All")); assertListed("Laras note", "Atlas note")
        close(); open(); showChats()
        assertPicked("All")
    }

    @Test fun `a chat opened from its notification opens its closed section, which can be closed again`() {
        for ((name, chats) in listOf("All" to arrayOf("Laras note", "Atlas note"), "Laras" to arrayOf("Laras note"))) {
            pick(name)
            tap(today); assertListed()
            close(); open(notification()); awaitChat(); back(); showChats()
            await(hasText("Laras note")); assertListed(*chats)
            tap(today); assertListed()
            tap(tab("Settings")); showChats()
            await(today); assertListed()
            screen.newIntent(notification()); awaitChat(); back()
            await(hasText("Laras note")); assertListed(*chats)
        }
    }

    @Test fun `a notification of an older chat opens its day, category or folder alone`() {
        fun opened() {
            screen.newIntent(notification("laras-2")); awaitChat(); back()
            await(hasText("Laras recipe")); assertListed("Laras recipe")
        }
        pick("All")
        tap(today); assertListed()
        opened()
        app.chatCategories.file(setOf("laras-2"), "laras-2", "default", "Dinner")
        tap(chip("Laras")); await(picked("Laras"))
        tap(hasText("Dinner") and hasClickAction()); assertListed()
        opened()
        app.chatCategories.setUseFolders(true)
        tap(hasText("Folders") and hasClickAction()); assertListed()
        opened()
    }

    @Test fun `a search under All finds a chat in a closed section, which is closed again afterwards`() {
        pick("All")
        tap(today); assertListed()
        tap(hasContentDescription("Search"))
        rule.onNode(hasSetTextAction()).performTextInput("atlas")
        await(hasText("Atlas note"))
        check(!isShown(today)) { "a search can't close a section; on screen: ${shown()}" }
        rule.onNode(hasSetTextAction()).performTextClearance()
        await(today); assertListed()
    }

    @Test fun `a search in one bot finds a chat in a closed section, which is closed again afterwards`() {
        pick("Atlas")
        tap(today); assertListed()
        tap(hasContentDescription("Search"))
        rule.onNode(hasSetTextAction()).performTextInput("atlas")
        await(hasText("Atlas note"))
        check(!isShown(today)) { "a search can't close a section; on screen: ${shown()}" }
        tap(hasContentDescription("Search"))
        await(today); assertListed()
        close(); open(); showChats()
        await(picked("Atlas")); await(today); assertListed()
    }

    private val goldPlus = hasTestTag("mainActionButton")
    private val barPlus = hasContentDescription("New chat") and !goldPlus
    private val whichBot = hasText("New chat in")
    private fun choice(name: String) = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasText(name)
    private fun isShown(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    /** The bots the list offers, from the top. */
    private fun choices() = listOf("Laras", "Atlas", "Chef")
        .flatMap { name -> rule.onAllNodes(choice(name)).fetchSemanticsNodes().map { name to it.boundsInRoot.top } }
        .sortedBy { it.second }.map { it.first }

    private fun askWhichBot(plus: SemanticsMatcher) { tap(plus); await(whichBot); repeat(10) { pass() } }

    private fun assertCreated(vararg profiles: String) {
        val end = System.nanoTime() + 15_000_000_000
        while (created.size < profiles.size && System.nanoTime() < end) pass()
        repeat(10) { pass() }
        assertEquals(profiles.toList(), created.toList())
    }

    @Test fun `a new chat under All asks which bot, and All stays picked`() {
        pick("All")
        for (plus in listOf(goldPlus, barPlus)) {
            askWhichBot(plus)
            assertCreated()
            tap(choice("Atlas")); awaitChat()
            assertCreated("atlas")
            back(); assertPicked("All")
            created.clear()
        }
        close(); open(); showChats()
        assertPicked("All")
    }

    @Test fun `the bot in use comes first, and the list can be searched`() {
        pick("Atlas"); pick("All")
        askWhichBot(goldPlus)
        assertEquals(listOf("Atlas", "Laras", "Chef"), choices())
        rule.onNode(hasSetTextAction()).performTextInput("che"); repeat(5) { pass() }
        assertEquals(listOf("Chef"), choices())
        rule.onNode(hasSetTextAction()).performTextInput("zz"); repeat(5) { pass() }
        assertEquals(emptyList<String>(), choices())
        await(hasText("No bots match"))
    }

    @Test fun `closing the list of bots starts no chat`() {
        pick("All")
        askWhichBot(goldPlus)
        tap(hasContentDescription("Close New chat in")); repeat(10) { pass() }
        check(!isShown(whichBot)) { "the list is still open; on screen: ${shown()}" }
        assertCreated()
        assertPicked("All")
    }

    @Test fun `with one bot picked a new chat opens at once`() {
        pick("Atlas")
        for (plus in listOf(goldPlus, barPlus)) {
            tap(plus); awaitChat()
            check(!isShown(whichBot)) { "it asked which bot; on screen: ${shown()}" }
            back(); assertPicked("Atlas")
        }
        assertEquals(2, created.size)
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
                "\"session.create\"" in text -> {
                    created += Regex("\"profile\":\"([^\"]*)\"").find(text)?.groupValues?.get(1).orEmpty()
                    """{"session_id":"live-$id","stored_session_id":"new-$id"}"""
                }
                else -> "{}"
            }
            webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    companion object {
        /** The bot each new chat was asked for; empty for the one the dashboard runs as. */
        private val created = CopyOnWriteArrayList<String>()
        private const val BOTS =
            """{"profiles":[{"name":"default","display_name":"Laras","is_default":true},{"name":"atlas","display_name":"Atlas"},{"name":"chef","display_name":"Chef"}]}"""
        private val CHATS = (System.currentTimeMillis() / 1000).let { now ->
            """{"sessions":[{"id":"laras-1","title":"Laras note","profile":"default","message_count":2,"last_active":$now},""" +
                """{"id":"atlas-1","title":"Atlas note","profile":"atlas","message_count":2,"last_active":$now},""" +
                """{"id":"laras-2","title":"Laras recipe","profile":"default","message_count":2,"last_active":${now - 20 * 86_400}}]}"""
        }

        @JvmStatic @BeforeClass fun addKeystore() {
            Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "Keys in memory") {
                init { put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name); put("KeyGenerator.AES", FakeAesSpi::class.java.name) }
            })
        }

        @JvmStatic @AfterClass fun removeKeystore() { Security.removeProvider("AndroidKeyStore") }
    }
}
