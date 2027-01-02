package app.conduit.android.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.conduit.android.data.AppStrings
import app.conduit.android.proto.Approval
import app.conduit.android.proto.ApprovalStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Semantic Compose UI tests on Robolectric at a fixed 360x640dp phone viewport. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp")
class ApprovalCardUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    @After
    fun resetStrings() {
        AppStrings.resolver = null
    }

    private fun longLines(prefix: String, count: Int = 120): String =
        (1..count).joinToString("\n") { "$prefix line $it with extra words to wrap and overflow the viewport" }

    private fun assertActionsDisplayed(command: String, description: String) {
        var picked: String? = null
        composeRule.setContent {
            MaterialTheme(typography = ConduitTypography) {
                ApprovalCard(
                    approval = Approval(
                        sessionId = "sess-1",
                        requestId = "req-1",
                        command = command,
                        description = description,
                        status = ApprovalStatus.Pending,
                    ),
                    onChoice = { picked = it },
                )
            }
        }
        for (label in listOf("Once", "This session", "Always", "Deny")) {
            composeRule.onNodeWithText(label).assertIsDisplayed()
        }
        composeRule.onNodeWithText("Deny").performClick()
        assertEquals("deny", picked)
    }

    @Test
    fun `over-long command keeps Deny and Allow buttons displayed inside viewport`() =
        assertActionsDisplayed(
            command = longLines("echo approval"),
            description = "Run a multi-step deployment script.",
        )

    @Test
    fun `over-long description keeps Deny and Allow buttons displayed inside viewport`() =
        assertActionsDisplayed(
            command = "rm -rf /tmp/build",
            description = longLines("Deployment note"),
        )

    @Test
    fun `over-long command and description together keep Deny and Allow buttons displayed inside viewport`() =
        assertActionsDisplayed(
            command = longLines("echo approval"),
            description = longLines("Deployment note"),
        )

    private val question = "Always allow this command?"
    private val sent = mutableListOf<String>()
    private var shown by mutableStateOf(
        Approval(sessionId = "sess-1", requestId = "req-1", command = "rm -rf build", description = "Clean the build."),
    )

    private fun showCard() = composeRule.setContent {
        MaterialTheme(typography = ConduitTypography) { ApprovalCard(approval = shown, onChoice = { sent += it }) }
    }

    private fun tap(label: String) = composeRule.onNodeWithText(label).performClick()

    @Test
    fun `Always asks first, and Cancel sends nothing and leaves the card answerable`() {
        showCard()
        tap("Always")
        assertEquals(emptyList<String>(), sent)
        composeRule.onNodeWithText(question).assertIsDisplayed()
        composeRule.onNodeWithText("Hermes will save this approval pattern for future commands.").assertIsDisplayed()

        tap("Cancel")
        composeRule.onNodeWithText(question).assertDoesNotExist()
        assertEquals(emptyList<String>(), sent)
        for (label in listOf("Once", "This session", "Always", "Deny")) composeRule.onNodeWithText(label).assertIsEnabled()
        tap("Once")
        assertEquals(listOf("once"), sent)
    }

    @Test
    fun `agreeing to Always sends it once and closes the question`() {
        showCard()
        tap("Always")
        tap("Always allow")
        assertEquals(listOf("always"), sent)
        composeRule.onNodeWithText(question).assertDoesNotExist()
    }

    @Test
    fun `Once, This session and Deny answer on the first tap`() {
        showCard()
        for (label in listOf("Once", "This session", "Deny")) tap(label)
        assertEquals(listOf("once", "session", "deny"), sent)
        composeRule.onNodeWithText(question).assertDoesNotExist()
    }

    @Test
    fun `the question goes when another command takes the card or it is answered elsewhere`() {
        showCard()
        for (next in listOf(shown.copy(requestId = "req-2", command = "rm -rf /"), shown.copy(status = ApprovalStatus.Expired))) {
            tap("Always")
            composeRule.onNodeWithText(question).assertIsDisplayed()
            composeRule.runOnIdle { shown = next }
            composeRule.onNodeWithText(question).assertDoesNotExist()
        }
        assertEquals(emptyList<String>(), sent)
    }
}
