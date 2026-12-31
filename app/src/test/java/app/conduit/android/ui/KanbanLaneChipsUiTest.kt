package app.conduit.android.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.conduit.android.data.AppStrings
import app.conduit.android.data.KanbanColumn
import app.conduit.android.data.KanbanTask
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w900dp-h640dp")
class KanbanLaneChipsUiTest {
    @get:Rule val compose = createComposeRule()

    private val picked = mutableListOf<String>()

    @Before fun english() {
        AppStrings.resolver = null
    }

    private fun show(shown: List<String>) = compose.setContent {
        MaterialTheme {
            KanbanLaneChips(
                columns = listOf(
                    KanbanColumn("ready", emptyList()),
                    KanbanColumn("blocked", listOf(KanbanTask(id = "a", title = "A", status = "blocked"))),
                ),
                shown = shown,
                current = "blocked",
                onSelect = { picked += it },
            )
        }
    }

    @Test fun `an empty lane follows under Empty and its chip opens it`() {
        show(shown = listOf("blocked"))
        compose.onNodeWithText("Empty").assertExists()
        compose.onNode(hasText("Blocked")).assertIsSelected()
        compose.onNodeWithText("Ready").performClick()
        assertEquals(listOf("ready"), picked)
    }

    @Test fun `no Empty label when every lane is on the board`() {
        show(shown = listOf("ready", "blocked"))
        compose.onNodeWithText("Empty").assertDoesNotExist()
    }
}
