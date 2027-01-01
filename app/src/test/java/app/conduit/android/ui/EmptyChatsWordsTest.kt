package app.conduit.android.ui

import android.app.Application
import app.conduit.android.data.AppStrings
import app.conduit.android.data.SessionsFilter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An empty "In progress" or "Done" list speaks the app's language, as on iPhone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "in")
class EmptyChatsWordsTest {
    @After
    fun english() {
        AppStrings.resolver = null
    }

    @Test
    fun emptyListsAreTranslated() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.resolver = { english ->
            app.resources.getIdentifier(AppStrings.resourceName(english), "string", app.packageName).takeIf { it != 0 }?.let(app::getString)
        }
        assertEquals(
            "Tidak ada chat yang berjalan\nSemua chat di sini sudah ditandai selesai.",
            filterEmptyState(SessionsFilter.InProgress, searching = false),
        )
        assertEquals(
            "Tidak ada chat yang selesai\nGeser chat atau sentuh dan tahan untuk menandainya selesai.",
            filterEmptyState(SessionsFilter.Done, searching = false),
        )
    }
}
