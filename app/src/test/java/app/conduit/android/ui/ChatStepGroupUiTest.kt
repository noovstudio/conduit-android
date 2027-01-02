package app.conduit.android.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.conduit.android.data.AppStrings
import app.conduit.android.proto.ToolStep
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A reply's steps: one line once it is done, open while it works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatStepGroupUiTest {
    @get:Rule val compose = createComposeRule()

    private var live by mutableStateOf(false)

    @Before fun english() {
        AppStrings.resolver = null
        AppStrings.pluralResolver = null
    }

    private fun show(count: Int, detailed: Boolean = false, seconds: Double? = null) = compose.setContent {
        MaterialTheme {
            ChatStepGroupCard(
                steps = List(count) { ChatStepEntry.Tool("t$it", ToolStep("t$it", "step_$it", null, "ok", done = true)) },
                isLive = live,
                initiallyExpandedTools = detailed,
                seconds = seconds,
            )
        }
    }

    private fun assertOpen(open: Boolean) {
        val step = compose.onNodeWithText(prettyToolName("step_0"))
        if (open) step.assertExists() else step.assertDoesNotExist()
    }

    @Test fun `a finished run is one line that opens and closes on a tap`() {
        show(3)
        assertOpen(false)
        compose.onNodeWithText("3 steps").performClick()
        assertOpen(true)
        compose.onNodeWithText("3 steps").performClick()
        assertOpen(false)
    }

    @Test fun `a running run is open and folds when the reply is done`() {
        live = true
        show(2)
        assertOpen(true)
        live = false
        compose.waitForIdle()
        assertOpen(false)
    }

    @Test fun `closing a running run keeps it closed`() {
        live = true
        show(2)
        compose.onNodeWithText("2 steps").performClick()
        assertOpen(false)
    }

    @Test fun `a run says how long it took once it is done`() {
        live = true
        show(2, seconds = 12.4)
        compose.onNodeWithText("2 steps").assertExists()
        live = false
        compose.waitForIdle()
        compose.onNodeWithText("2 steps · 12s").assertExists()
    }

    @Test fun `a lone step keeps its own row`() {
        show(1)
        assertOpen(true)
        compose.onNodeWithText("1 steps").assertDoesNotExist()
    }

    @Test fun `Detailed leaves a finished run open`() {
        show(2, detailed = true)
        assertOpen(true)
    }
}
