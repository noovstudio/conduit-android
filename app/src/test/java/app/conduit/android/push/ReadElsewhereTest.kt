package app.conduit.android.push

import android.app.Application
import android.app.NotificationManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A chat read on another device: its notification leaves this shade, and what is newer stays. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReadElsewhereTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val store = InMemoryPushStore()
    private val memory = DirectPollMemory(store)
    private val cursors = mutableMapOf<String, Double>()
    private val asked = mutableListOf<String>()
    private var replies = ""
    private var clears = ""
    private var seq = 7
    private var hostNow = 1500.0

    private val notifier = PushNotifier(context, store, MemorySeenStore(), sharedPollMemory = memory)
    private val watcher = DirectHostPushWatcher(
        dashboard = DashboardRequest { _, path, _, query, _ ->
            when (path) {
                DirectHostPushWatcher.CLEARS_PATH -> {
                    asked += query.joinToString { "${it.first}=${it.second}" }
                    json("""{"ok":true,"seq":$seq,"clears":[${if (query.isEmpty()) "" else clears}]}""")
                }
                DirectHostPushWatcher.WAITING_PATH -> json("""{"waiting":[],"replies":[$replies],"now":$hostNow}""")
                else -> JsonObject(emptyMap())
            }
        },
        activeProfile = { "default" },
        isSignedIn = { true },
        memory = memory,
        onAlert = notifier::postDirectNotification,
        readReplyCursor = { cursors[it] },
        writeReplyCursor = { key, value -> cursors[key] = value },
        onReadElsewhere = notifier::clearReadElsewhere,
    )

    private fun json(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private fun reply(id: String, at: Double, chat: String) =
        """{"id":"$id","session_ids":["$chat"],"session_id":"$chat","at":$at,"session_title":"Chat $chat","body":"Done."}"""

    private fun clear(seq: Int, at: Double, chat: String) =
        """{"seq":$seq,"at":$at,"kind":"completion","session_ids":["$chat"]}"""

    private fun shown() = manager.activeNotifications.size

    @Before fun setUp() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        manager.cancelAll()
        cursors["wait:default"] = 1000.0
    }

    @After fun tearDown() = manager.cancelAll()

    @Test fun `a chat read elsewhere leaves the shade, another chat stays`() = runTest {
        replies = listOf(reply("r1", 1010.0, "chat-a"), reply("r2", 1011.0, "chat-b")).joinToString()
        watcher.pollOnce()
        assertEquals(2, shown())
        assertEquals("the first look only asks where the list ends", listOf(""), asked)

        clears = clear(8, System.currentTimeMillis() / 1000.0 + 60, "chat-a")
        seq = 8
        watcher.pollOnce()
        assertEquals(1, shown())
        assertEquals(listOf("", "after=7"), asked)
        assertEquals(8.0, cursors["clear:default"]!!, 0.0)
    }

    @Test fun `news after the read stays`() = runTest {
        replies = reply("r1", 1010.0, "chat-a")
        watcher.pollOnce()
        clears = clear(8, System.currentTimeMillis() / 1000.0 - 60, "chat-a")
        watcher.pollOnce()
        assertEquals(1, shown())
    }

    @Test fun `a reply already read elsewhere is not announced, a later one is`() = runTest {
        cursors["clear:default"] = 7.0
        clears = clear(8, 1020.0, "chat-a")
        replies = reply("r1", 1010.0, "chat-a")
        watcher.pollOnce()
        assertEquals(0, shown())

        clears = ""
        replies = reply("r2", 1030.0, "chat-a")
        watcher.pollOnce()
        assertEquals(1, shown())
    }

    @Test fun `opening a chat here reports it read once`() = runTest {
        val calls = mutableListOf<String>()
        val sync = ChatOnScreenSync(
            DashboardRequest { method, path, profile, _, body ->
                calls += "$method $path $profile $body"
                JsonObject(emptyMap())
            },
            isSignedIn = { true },
            scope = backgroundScope,
        )
        sync.show("arka", listOf("chat-a"))
        runCurrent()
        sync.show("arka", listOf("chat-a"))
        runCurrent()
        assertEquals(
            listOf("""POST ${ChatOnScreenSync.READ_PATH} arka {"kind":"completion","session_ids":["chat-a"]}"""),
            calls.filter { it.startsWith("POST") },
        )
    }
}
