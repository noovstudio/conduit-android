package app.conduit.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTableWidthsTest {
    private fun widths(ideals: List<Int>, available: Int, words: List<Int> = ideals.map { 0 }) =
        tableColumnWidths(ideals, available, cap = 240, floor = 84) { words }

    @Test fun aTableThatFitsKeepsItsWidths() = assertEquals(listOf(160, 145, 50), widths(listOf(160, 145, 50), 390))

    @Test fun aLongColumnWraps() = assertEquals(listOf(240), widths(listOf(900), 390))

    @Test fun wideColumnsGiveUpTheirSpaceFirst() {
        val shrunk = widths(listOf(240, 160, 50), 390)
        assertEquals(50, shrunk[2])
        assertEquals(listOf(true, true), listOf(shrunk[0] in 84..239, shrunk[1] in 84..159))
        assertEquals(true, shrunk.sum() in 388..390)
    }

    @Test fun aWideTableScrollsAtTheFloor() = assertEquals(List(5) { 84 }, widths(List(5) { 500 }, 390))

    @Test fun aLongWordIsNotCut() = assertEquals(listOf(130, 84, 84, 84), widths(listOf(200, 200, 200, 200), 300, listOf(130, 20, 20, 20)))

    @Test fun anUnknownWidthOnlyCaps() = assertEquals(listOf(240, 50), widths(listOf(900, 50), 0))
}
