package app.conduit.android.push

import android.app.Application
import app.conduit.android.FakeAesSpi
import app.conduit.android.FakeKeyStoreSpi
import java.security.Provider
import java.security.Security
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EncryptedPushStoreTest {

    /** Four cursors a bot: replies, waits, calls and feeds. A lost one skips what came while the app was closed. */
    @Test
    fun `every bot of a large roster keeps its cursors and names after a restart`() {
        val bots = (1..200).map { "bot-$it" }
        val cursors = bots.flatMap { bot -> listOf("", "wait:", "ring:", "feeds:").map { "$it$bot" } }.associateWith { 100.0 }
        val names = bots.associateWith { "Name of $it" }
        EncryptedPushStore(RuntimeEnvironment.getApplication()).apply {
            directReplyCursors = cursors
            directKnownProfiles = bots
            directProfileNames = names
        }

        val restarted = EncryptedPushStore(RuntimeEnvironment.getApplication())
        assertEquals(cursors, restarted.directReplyCursors)
        assertEquals(bots, restarted.directKnownProfiles)
        assertEquals(names, restarted.directProfileNames)
    }

    private fun open() = EncryptedPushStore(RuntimeEnvironment.getApplication())

    /** NOOV: a new install shows the reply's own words, in both places that hold the level. */
    @Test
    fun `a new install shows what the bot said`() {
        val store = open()
        assertEquals(NotificationDetail.Previews, store.notificationDetail)
        assertEquals(true, store.notificationPreferences.showPreviews)
    }

    @Test
    fun `a level already picked stays after the update`() {
        for (picked in NotificationDetail.entries) {
            open().notificationDetail = picked
            assertEquals(picked, open().notificationDetail)
        }
    }

    /** An earlier version saves the level with the other switches even when only one of those was changed. */
    @Test
    fun `switches saved by an earlier version keep their level`() {
        open().notificationPreferences = NotificationPreferences(pulse = false, showPreviews = false, showChatNames = true)
        val updated = open()
        assertEquals(NotificationDetail.ChatNames, updated.notificationDetail)
        assertEquals(false, updated.notificationPreferences.showPreviews)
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
