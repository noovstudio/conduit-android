package app.conduit.android.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.conduit.android.data.*
import app.conduit.android.net.SocketState
import app.conduit.android.update.UpdateState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings has a page for the Conduit plugin, where the files screen sends people to update it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h844dp")
class SettingsPluginRowTest {
    @get:Rule val composeRule = createComposeRule()

    @Before fun setUp() { AppStrings.resolver = null }

    @Test fun `Conduit plugin opens its page`() {
        var opened = ""
        composeRule.setContent {
            MaterialTheme(typography = ConduitTypography) {
                SettingsHomeTab(
                    state = SessionsUiState(currentProfile = "default"),
                    botsByName = emptyMap(),
                    dashboardUrl = "https://hermes.example.com",
                    activeDashboardName = "Home Hermes",
                    socketState = SocketState.Open,
                    savedDashboardsCount = 2,
                    biometricOn = true,
                    notificationsAvailable = true,
                    showsCallsSettings = true,
                    showsPulseSettings = true,
                    showsBotDirectory = true,
                    showsPhoneSettings = true,
                    showsShortcutInbox = true,
                    configSchema = ProfileConfigSchema(),
                    updateState = UpdateState.Idle,
                    hasAvailableUpdate = false,
                    currentVersionName = "0.3.0",
                    onDownloadUpdate = {},
                    onInstallUpdate = {},
                    onCancelUpdateDownload = {},
                    onOpenProfiles = {},
                    onSignOut = {},
                    onOpenDestination = { page, _ -> opened = page.name },
                )
            }
        }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Connection Setup"))
        composeRule.onNodeWithText("Conduit plugin").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("CONDUIT_PLUGIN", opened)
    }

    @Test fun `its line finds a newer version without another screen opened first`() {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("version: 0.350.0\nstable: 0.349.0\n".toResponseBody()).build()
        }.build()
        val prefs = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("plugin_row_test", 0)
        val controller = ConduitPluginController(prefs, http, CoroutineScope(Dispatchers.Unconfined), callActive = { false })
        val link = FakeConnection().apply {
            pluginCapabilities.value = NotifierPluginCapabilities(
                NotifierPluginCapabilities.State.Reported("0.349.0", PluginStatus.USED_CAPABILITIES), loadedVersion = "0.349.0",
            )
        }
        val target = PluginTarget("home", link)
        composeRule.setContent { Text(conduitPluginDetail(controller, target)) }
        val offered = composeRule.onAllNodesWithText("0.349.0 · Update available")
        runCatching { composeRule.waitUntil(10_000) { offered.fetchSemanticsNodes().isNotEmpty() } }
        offered.assertCountEquals(1)
        assertEquals(1, link.refreshPluginCapabilitiesCalls)
    }
}
