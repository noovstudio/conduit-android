package app.conduit.android.ui.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A menu is glass like on the iPhone: the colours behind it come through, lines of text don't. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h894dp-440dpi")
class MenuBlurTest {
    @get:Rule val compose = createComposeRule()

    private var open by mutableStateOf(false)
    private var behind by mutableStateOf(Color.White to Color.Black)
    private val line = 6 * 440 / 160f

    @After fun tearDown() = AppearanceSettings.apply(ThemePreference.DARK, AccentChoice.Default)

    private fun show(theme: ThemePreference) {
        AppearanceSettings.apply(theme, AccentChoice.Default)
        compose.setContent {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    drawRect(behind.first)
                    for (n in 0..(size.height / line).toInt() step 2) drawRect(behind.second, Offset(0f, n * line), Size(size.width, line))
                },
            ) {
                ConduitDropdownMenu(expanded = open, onDismissRequest = {}) { Spacer(Modifier.size(200.dp)) }
            }
        }
    }

    /** One column of pixels down the middle of the open menu, as they end up on the screen. */
    private fun menuOver(first: Color, second: Color): List<Int> {
        open = false
        behind = first to second
        compose.waitForIdle()
        open = true
        compose.waitForIdle()
        return compose.runOnIdle {
            val windows = WindowInspector.getGlobalWindowViews()
            assertTrue("the menu is not open", windows.size > 1)
            val screen = Bitmap.createBitmap(windows[0].width, windows[0].height, Bitmap.Config.ARGB_8888)
            val at = IntArray(2)
            for (window in windows) {
                window.getLocationOnScreen(at)
                Canvas(screen).apply { translate(at[0].toFloat(), at[1].toFloat()) }.let(window::draw)
            }
            val menu = windows.last()
            (menu.height / 5..menu.height * 4 / 5).map { screen.getPixel(at[0] + menu.width / 2, at[1] + it) }
        }
    }

    private fun apart(a: Int, b: Int) = (0..16 step 8).maxOf { abs((a shr it and 255) - (b shr it and 255)) }

    private fun assertGlass(theme: ThemePreference) {
        show(theme)
        val lines = menuOver(Color.White, Color.Black)
        val seen = lines.zip(lines.drop(line.toInt()), ::apart).max()
        assertTrue("$theme: lines behind the menu differ by $seen of 255", seen <= 4)
        val colours = menuOver(Color.Red, Color.Red).zip(menuOver(Color.Blue, Color.Blue), ::apart).min()
        assertTrue("$theme: red and blue behind the menu differ by only $colours of 255", colours >= 25)
    }

    @Test fun `dark menus blur what is behind them`() = assertGlass(ThemePreference.DARK)

    @Test fun `light menus blur what is behind them`() = assertGlass(ThemePreference.LIGHT)
}
