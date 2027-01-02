package app.conduit.android.ui

import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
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
 * Projects lists every bot's projects while Chats shows All, and one bot's while that bot is picked, in the real
 * app on a host with two bots. Both have a project named Garden, even with the same id, in folders of their own.
 * A package name no other test shares gives it a sandbox of its own, as [ConduitApp] sets hooks in many objects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ConduitApp::class, qualifiers = "w411dp-h891dp-xhdpi",
    instrumentedPackages = ["app.conduit.android.allprojectstest"],
)
class ProjectsOfAllBotsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as ConduitApp
    private val host = MockWebServer()
    private lateinit var screen: ActivityController<MainActivity>

    @Before fun setUp() {
        asked.clear(); failing = ""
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
        screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        tap(tab("Chats"))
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

    private fun pick(name: String) { tap(chip(name)); await(picked(name)) }
    private fun back() { rule.runOnUiThread { screen.get().onBackPressedDispatcher.onBackPressed() }; pass() }
    private fun isShown(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    private fun openProjects() {
        tap(hasContentDescription("More") and hasClickAction())
        tap(hasText("Projects") and hasAnyAncestor(isPopup()))
        await(hasContentDescription("Sort Projects"))
    }

    private fun leaveProjects() { back(); await(tab("Chats")) }

    /** The projects listed from the top, each as its folder and the bots named on it. */
    private fun assertListed(vararg rows: Pair<String, String?>) {
        rows.forEach { (folder, _) -> await(hasText(folder)) }
        repeat(20) { pass() }
        val listed = FOLDERS.flatMap { folder -> rule.onAllNodes(hasText(folder)).fetchSemanticsNodes() }
            .sortedBy { it.boundsInRoot.top }
            .map { node -> node.config[SemanticsProperties.Text].map { it.text }.let { words -> words.first { it in FOLDERS } to words.firstOrNull { it in NAMES } } }
        assertEquals("on screen: ${shown()}", rows.toList(), listed)
    }

    private fun assertEveryBots() = assertListed("/src/shared" to "Laras and Atlas", "/work/garden" to "Atlas", "/src/garden" to "Laras")

    @Test fun `All lists every bot's projects, one picked bot only its own`() {
        pick("All"); openProjects(); assertEveryBots(); leaveProjects()
        pick("Atlas"); openProjects(); assertListed("/src/shared" to null, "/work/garden" to null); leaveProjects()
        pick("All"); openProjects(); assertEveryBots()
    }

    @Test fun `two projects of one name open their own bot's chats`() {
        pick("All"); openProjects(); assertEveryBots()
        for ((folder, bot, other) in listOf(Triple("/work/garden", "atlas", "default"), Triple("/src/garden", "default", "atlas"))) {
            tap(hasText(folder)); await(hasText("garden of $bot")); repeat(10) { pass() }
            assertEquals("on screen: ${shown()}", false, isShown(hasText("garden of $other")))
            back(); await(hasContentDescription("Sort Projects"))
        }
    }

    @Test fun `a project both bots have opens with the chats of both`() {
        pick("All"); openProjects()
        tap(hasText("/src/shared")); await(hasText("shared of default")); await(hasText("shared of atlas"))
    }

    @Test fun `a bot that can't be read is named, and the others' projects stay`() {
        for ((bot, name, rest) in listOf(
            Triple("atlas", "Atlas", arrayOf("/src/garden" to "Laras", "/src/shared" to "Laras")),
            Triple("default", "Laras", arrayOf("/src/shared" to "Atlas", "/work/garden" to "Atlas")),
        )) {
            if (!isShown(picked("All"))) pick("All")
            failing = bot
            openProjects(); assertListed(*rest); await(hasText("$name: database is locked"))
            failing = ""
            leaveProjects(); openProjects(); assertEveryBots()
            assertEquals(false, isShown(hasText("database is locked", substring = true)))
            leaveProjects()
        }
    }

    @Test fun `under All only the projects of the bot in use can be renamed`() {
        pick("Atlas"); pick("All"); openProjects(); assertEveryBots()
        rule.onAllNodes(hasText("/src/garden")).onFirst().performTouchInput { longClick() }; repeat(10) { pass() }
        assertEquals(false, isShown(hasText("Rename…")))
        rule.onAllNodes(hasText("/work/garden")).onFirst().performTouchInput { longClick() }
        tap(hasText("Rename…")); await(hasSetTextAction() and hasText("Garden"))
        rule.onNode(hasSetTextAction() and hasText("Garden")).performTextReplacement("Greenhouse")
        tap(hasText("Rename") and hasClickAction())
        val end = System.nanoTime() + 15_000_000_000
        while (asked.isEmpty() && System.nanoTime() < end) pass()
        assertEquals(listOf("atlas p_garden Greenhouse"), asked.toList())
    }

    /** Hermes with the bots Laras (the default profile), Atlas and Chef, who has no projects. */
    private class Gateway : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready"}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            fun of(key: String) = Regex("\"$key\":\"([^\"]*)\"").find(text)?.groupValues?.get(1)
            val id = Regex("\"id\":(\\d+|\"[^\"]*\")").find(text)?.groupValues?.get(1) ?: return
            val bot = of("profile") ?: "default"
            val answer = when (of("method")) {
                "profiles.list" -> """"result":$BOTS"""
                "projects.tree" -> if (bot == failing) """"error":{"code":5061,"message":"database is locked"}""" else """"result":{"projects":[${PROJECTS[bot].orEmpty()}]}"""
                "projects.project_sessions" -> {
                    val project = of("project_id").orEmpty()
                    val name = "${project.removePrefix("p_")} of $bot"
                    """"result":{"project":{"id":"$project","label":"$project","repos":[{"label":"repo","groups":[{"id":"main","label":"main","sessions":[""" +
                        """{"id":"$bot-$project","title":"$name","profile":"$bot","message_count":2,"last_active":1700000000}]}]}]}}"""
                }
                "projects.update" -> {
                    asked += "$bot ${Regex("\"id\":\"(p_[^\"]*)\"").find(text)?.groupValues?.get(1)} ${of("name")}"
                    """"result":{}"""
                }
                else -> """"result":{}"""
            }
            webSocket.send("""{"jsonrpc":"2.0","id":$id,$answer}""")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    companion object {
        /** The renames Hermes was asked for: bot, project and new name. */
        private val asked = CopyOnWriteArrayList<String>()

        /** The bot whose projects can't be read. */
        @Volatile private var failing = ""

        private fun project(id: String, label: String, path: String, at: Int) =
            """{"id":"$id","label":"$label","path":"$path","isAuto":false,"sessionCount":1,"lastActive":$at}"""
        private val PROJECTS = mapOf(
            "default" to project("p_garden", "Garden", "/src/garden", 300) + "," + project("p_shared", "Shared", "/src/shared", 100),
            "atlas" to project("p_garden", "Garden", "/work/garden", 400) + "," + project("p_shared", "Shared", "/src/shared", 500),
        )
        private val FOLDERS = listOf("/src/garden", "/work/garden", "/src/shared")
        private val NAMES = listOf("Laras", "Atlas", "Laras and Atlas")
        private const val BOTS =
            """{"profiles":[{"name":"default","display_name":"Laras","is_default":true},{"name":"atlas","display_name":"Atlas"},{"name":"chef","display_name":"Chef"}]}"""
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
