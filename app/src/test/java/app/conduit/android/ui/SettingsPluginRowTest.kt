package app.conduit.android.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.conduit.android.data.*
import app.conduit.android.net.SocketState
import app.conduit.android.update.UpdateState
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
}
