package app.conduit.android.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.conduit.android.data.AppStrings
import app.conduit.android.ui.theme.AccentChoice
import app.conduit.android.ui.theme.AppearanceSettings
import app.conduit.android.ui.theme.ThemePreference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A reply's table is one grid: every row has the same columns, and only the table scrolls sideways. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
class MarkdownTableUiTest {
    @get:Rule val compose = createComposeRule()

    private var text by mutableStateOf("")
    private lateinit var view: View

    @Before fun setUp() {
        AppStrings.resolver = null
    }

    @After fun tearDown() {
        AppearanceSettings.apply(ThemePreference.DARK, AccentChoice.Default)
    }

    private fun show(markdown: String, look: ThemePreference = ThemePreference.DARK, fontScale: Float = 1f) {
        text = markdown
        AppearanceSettings.apply(look, AccentChoice.Default)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                ConduitTheme {
                    Column(
                        Modifier.fillMaxWidth().background(if (look == ThemePreference.DARK) Color.Black else Color.White)
                            .verticalScroll(rememberScrollState()).padding(16.dp),
                    ) { MarkdownContent(text, isComplete = false) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun box(cell: String) = compose.onNodeWithText(cell).fetchSemanticsNode().let { it.positionInRoot.x to it.size.width }

    /** Each list is one column, top to bottom. */
    private fun assertColumns(vararg columns: List<String>) {
        columns.forEach { column -> assertEquals("$column", 1, column.map(::box).distinct().size) }
        val lefts = columns.map { box(it.first()).first }
        assertTrue("$lefts", lefts.zipWithNext().all { (a, b) -> a < b })
    }

    /** The screen as a picture, for a person to look at: only when TABLE_PICTURES names a folder. */
    private fun picture(name: String) {
        val folder = System.getenv("TABLE_PICTURES") ?: return
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(folder).mkdirs()
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private val two = """
        | Bagian | Keterangan |
        |---|---|
        | A | Kalimat panjang yang harus turun ke baris berikutnya dan tetap terbaca sampai kata terakhir |
        | Bagian kedua | **tebal**, `kode`, dan [tautan](https://example.com) |
        | C | pendek |
    """.trimIndent()

    private val five = """
        | Nama barang | Harga | Jumlah | Status pengiriman | Catatan |
        |:---|---:|:---:|---|---|
        | Kursi | 125.000 | 2 | Dikirim | Kalimat panjang yang harus turun ke baris berikutnya |
        | Meja kayu besar | 1.250.000 | 10 | Menunggu pembayaran | singkat |
        | Lampu |  | 1 | Selesai | [tautan toko](https://example.com) |
    """.trimIndent()

    private fun assertTwo() = assertColumns(
        listOf("Bagian", "A", "Bagian kedua", "C"),
        listOf(
            "Keterangan",
            "Kalimat panjang yang harus turun ke baris berikutnya dan tetap terbaca sampai kata terakhir",
            "tebal, kode, dan tautan",
            "pendek",
        ),
    )

    private fun assertFive() = assertColumns(
        listOf("Nama barang", "Kursi", "Meja kayu besar", "Lampu"),
        listOf("Harga", "125.000", "1.250.000"),
        listOf("Jumlah", "2", "10", "1"),
        listOf("Status pengiriman", "Dikirim", "Menunggu pembayaran", "Selesai"),
        listOf("Catatan", "Kalimat panjang yang harus turun ke baris berikutnya", "singkat", "tautan toko"),
    )

    @Test fun twoColumnsLineUpAndFit() {
        show(two)
        picture("2-kolom-gelap")
        assertTwo()
        val (left, width) = box("Keterangan")
        assertTrue("fits a 360 dp screen", left + width <= 720)
    }

    @Test fun twoColumnsLineUpInLight() {
        show(two, ThemePreference.LIGHT)
        picture("2-kolom-terang")
        assertTwo()
    }

    @Test fun largeTextLinesUp() {
        show(two, fontScale = 1.6f)
        picture("2-kolom-huruf-besar")
        assertTwo()
    }

    @Test fun aWideTableScrollsAndTheReplyStays() {
        show("Kalimat di atas tabel.\n\n$five")
        picture("5-kolom-gelap")
        assertFive()
        val above = box("Kalimat di atas tabel.")
        assertTrue("starts past the 360 dp edge", box("singkat").let { it.first + it.second } > 720)
        compose.onNodeWithText("singkat").performScrollTo().assertIsDisplayed()
        assertTrue("scrolled into view", box("singkat").let { it.first + it.second } <= 720)
        picture("5-kolom-gelap-digeser")
        assertFive()
        assertEquals(above, box("Kalimat di atas tabel."))
    }

    @Test fun aWideTableLinesUpInLightAndLargeText() {
        show(five, ThemePreference.LIGHT, fontScale = 1.6f)
        picture("5-kolom-terang-huruf-besar")
        assertFive()
    }

    @Test fun aTableStillBeingWrittenLinesUp() {
        show("| Kota | Isi |\n|---|---|\n| Tuban | satu |")
        assertColumns(listOf("Kota", "Tuban"), listOf("Isi", "satu"))
        text += "\n| Sendangduwur | dua kata"
        compose.waitForIdle()
        picture("sedang-ditulis")
        assertColumns(listOf("Kota", "Tuban", "Sendangduwur"), listOf("Isi", "satu", "dua kata"))
    }

    @Test fun aFormulaDoesNotCutTheTable() {
        show("| Nama | Rumus |\n|---|---|\n| Luas | \$a \\cdot b\$ |\n| Keliling | akhir |")
        picture("rumus")
        assertColumns(listOf("Nama", "Luas", "Keliling"), listOf("Rumus", "akhir"))
    }
}
