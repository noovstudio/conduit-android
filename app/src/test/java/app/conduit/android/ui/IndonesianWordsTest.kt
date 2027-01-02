package app.conduit.android.ui

import android.app.Application
import android.app.NotificationManager
import app.conduit.android.R
import app.conduit.android.assistant.parsePhoneConfirmation
import app.conduit.android.data.AppStrings
import app.conduit.android.data.BotWorkLook
import app.conduit.android.data.CronScheduleText
import app.conduit.android.data.PulseText
import app.conduit.android.data.tr
import app.conduit.android.net.DashboardHttpException
import app.conduit.android.phone.PhoneChange
import app.conduit.android.phone.PhoneChangeFields
import app.conduit.android.push.InMemoryPushStore
import app.conduit.android.push.MemorySeenStore
import app.conduit.android.push.PushNotifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** Words that stayed English in an Indonesian app. That none is missing is checked by tools/l10n/check_id.py. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "in")
class IndonesianWordsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val indonesian = { english: String ->
        app.resources.getIdentifier(AppStrings.resourceName(english), "string", app.packageName).takeIf { it != 0 }?.let(app::getString)
    }

    @Before
    fun speakIndonesian() {
        AppStrings.resolver = indonesian
    }

    @After
    fun english() {
        AppStrings.resolver = null
    }

    @Test
    fun anEmptyGroupListNamesTheButtonAsItReads() {
        assertEquals("Ketuk Baru untuk mengumpulkan beberapa bot dalam satu obrolan grup.", tr("Tap New to bring bots together in a group chat."))
        assertEquals("Baru", tr("New"))
    }

    @Test
    fun wordsInsideALongerTextAreTranslated() {
        assertEquals("ada kartu Pulse baru", tr("New Pulse cards"))
        assertEquals("ada laporan belum dibaca", tr("unread reports"))
    }

    @Test
    fun timesAndErrorsAreTranslated() {
        val now = Instant.parse("2027-01-02T03:00:00Z")
        assertEquals("5 menit lagi", CronScheduleText.runTimeText(now.plusSeconds(300), now))
        assertEquals("2 jam lalu", PulseText.relative(now.minusSeconds(7200).toEpochMilli(), now.toEpochMilli()))
        assertEquals(tr(DashboardHttpException.NETWORK_MESSAGE), DashboardHttpException(0, "").userMessage)
    }

    @Test
    fun shortTimesAreTranslated() {
        val now = 1_800_000_000L
        fun listed(secondsAgo: Long) = BotsListTime.label((now - secondsAgo).toDouble(), now * 1000)
        assertEquals(listOf("baru saja", "6 mnt", "2 jam"), listOf(30L, 360L, 7_200L).map(::listed))
        fun worked(secondsAgo: Long) = BotWorkLook.relativeTime((now - secondsAgo).toDouble(), now.toDouble())
        assertEquals(listOf("baru saja", "6 mnt", "2 jam", "3 hari"), listOf(30L, 360L, 7_200L, 259_200L).map(::worked))
        fun timer(seconds: Int) = PhoneChangeWording.detail(PhoneChange("t", PhoneChange.Kind.SET_TIMER, fields = PhoneChangeFields(seconds = seconds)))
        assertEquals(listOf("45 dtk", "5 mnt", "1 mnt 30 dtk", "1 jam", "1 jam 5 mnt"), listOf(45, 300, 90, 3_600, 3_900).map(::timer))
    }

    @Test
    fun anOldDayIsSaidDayFirst() {
        val device = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("id"))
            val day = ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, ZoneId.systemDefault())
            assertEquals("20/12", BotsListTime.label(day.toEpochSecond().toDouble(), day.plusDays(13).toInstant().toEpochMilli()))
        } finally {
            Locale.setDefault(device)
        }
    }

    @Test
    fun widgetsAndTheTileAreTranslated() {
        assertEquals("Widget agen", app.getString(R.string.widget_agent_label))
        assertEquals("Tanya tentang layar", app.getString(R.string.tile_ask_screen_label))
    }

    @Test
    fun notificationChannelsFollowTheLanguage() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val notifier = PushNotifier(app, InMemoryPushStore(), MemorySeenStore())
        AppStrings.resolver = null
        notifier.ensureChannels()
        assertEquals("Replies", manager.getNotificationChannel("replies").name.toString())
        AppStrings.resolver = indonesian
        notifier.ensureChannels()
        assertEquals("Balasan", manager.getNotificationChannel("replies").name.toString())
        assertEquals("Persetujuan dan pertanyaan", manager.getNotificationChannel("approvals").name.toString())
    }

    @Test
    fun theAnswersAPromptAsksForAreUnderstood() {
        val timer = PhoneChange(id = "t", kind = PhoneChange.Kind.SET_TIMER, fields = PhoneChangeFields(seconds = 300))
        val cancelAlarm = PhoneChange(id = "a", kind = PhoneChange.Kind.CANCEL_ALARM, alarmId = "1")
        assertEquals(true, parsePhoneConfirmation("Iya.", timer))
        assertEquals(false, parsePhoneConfirmation("Tidak", timer))
        assertEquals(false, parsePhoneConfirmation("batal", timer))
        assertNull(parsePhoneConfirmation("batal", cancelAlarm))  // Cancel the alarm, or cancel this?
    }
}
