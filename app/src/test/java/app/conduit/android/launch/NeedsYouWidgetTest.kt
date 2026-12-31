package app.conduit.android.launch

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.view.View
import android.widget.TextView
import app.conduit.android.R
import app.conduit.android.data.NeedsYouItem
import app.conduit.android.data.NeedsYouKind
import app.conduit.android.push.DashboardRequest
import app.conduit.android.push.DirectHostPushWatcher
import app.conduit.android.push.DirectPollMemory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NeedsYouWidgetTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private var id = 0

    @Before fun place() {
        NeedsYouWidget.clear(context)
        id = shadowOf(AppWidgetManager.getInstance(context)).createWidget(NeedsYouWidget::class.java, R.layout.widget_needs_you)
    }

    private fun wait(id: String, kind: NeedsYouKind) =
        NeedsYouItem(waitId = id, profile = "ada", kind = kind, sessionIds = listOf(id), title = "Secret title", summary = "Secret words")

    private fun shown(view: Int): String? = shadowOf(AppWidgetManager.getInstance(context)).getViewFor(id)
        .findViewById<TextView>(view).takeIf { it.visibility == View.VISIBLE }?.text?.toString()

    @Test fun countsEachKindAndNamesNoChat() {
        NeedsYouWidget.publish(
            context,
            listOf(wait("a", NeedsYouKind.APPROVAL), wait("b", NeedsYouKind.QUESTION), wait("c", NeedsYouKind.QUESTION)),
        )
        assertEquals("3", shown(R.id.needs_you_count))
        assertEquals("Approvals 1 · Questions 2", shown(R.id.needs_you_kinds))
        assertTrue(shown(R.id.needs_you_time)!!.isNotEmpty())

        NeedsYouWidget.recount(context, emptyList())
        assertEquals("0", shown(R.id.needs_you_count))
        assertEquals(null, shown(R.id.needs_you_kinds))
    }

    @Test fun showsNoCountBeforeAWholeReadAfterSignOutOrOnceOld() {
        NeedsYouWidget.recount(context, listOf(wait("a", NeedsYouKind.APPROVAL)))
        NeedsYouWidget.clear(context)
        assertEquals(null, shown(R.id.needs_you_count))
        assertEquals("Open Conduit to refresh", shown(R.id.needs_you_kinds))

        val now = System.currentTimeMillis()
        val counts = NeedsYouWidget.countsOf(emptyList(), now)
        assertTrue(counts.isFresh(now + NeedsYouWidget.LIFETIME_MS - 1))
        assertFalse(counts.isFresh(now + NeedsYouWidget.LIFETIME_MS))
        assertFalse(counts.isFresh(now - 1))
        NeedsYouWidget.publish(context, emptyList(), now - NeedsYouWidget.LIFETIME_MS)
        assertEquals(null, shown(R.id.needs_you_count))
    }

    /** The background sweep hands on every profile's waits, and calls the read whole only when each one answered. */
    @Test fun aSweepPublishesOnlyAWholeRead() = runBlocking {
        var broken = false
        val read = mutableListOf<String>()
        var whole = 0
        val watcher = DirectHostPushWatcher(
            dashboard = DashboardRequest { _, path, profile, _, _ ->
                if (path != DirectHostPushWatcher.WAITING_PATH) return@DashboardRequest JsonObject(emptyMap())
                if (broken && profile == "ada") error("offline")
                Json.parseToJsonElement("""{"waiting":[{"id":"w-$profile","kind":"approval","session_ids":["s"]}]}""").jsonObject
            },
            activeProfile = { "default" },
            isSignedIn = { true },
            memory = DirectPollMemory(),
            onAlert = {},
            ringProfiles = { listOf("default", "ada") },
            onWaiting = { profile, response -> read += NeedsYouItem.parseList(response, profile)!!.single().waitId },
            onEveryWaitRead = { whole++ },
        )
        watcher.pollOnce()
        assertEquals(listOf("w-default", "w-ada"), read)
        assertEquals(1, whole)
        broken = true
        watcher.pollOnce()
        assertEquals(1, whole)
        watcher.pollOnce(profileOverride = "default")
        assertEquals(1, whole)
    }
}
