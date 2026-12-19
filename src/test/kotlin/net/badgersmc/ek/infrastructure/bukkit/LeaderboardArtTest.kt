package net.badgersmc.ek.infrastructure.bukkit

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LeaderboardArtTest {
    @Test fun `bottom trim fits inside Dawn's viewport on both lifetime boards`() {
        val dialog = LeaderboardDialog(io.mockk.mockk(), { null }, { emptyList() }, { it }, { null })
        // Measured from the first strip to the clipping edge in Dawn 26.3, in GUI pixels.
        assertEquals(280, dialog.panelHeight(lineCount = 7, buttonRows = 4))
        assertEquals(226, dialog.panelHeight(lineCount = 5, buttonRows = 4))
    }

    @Test fun `Vibe and its single win stay together without custom row offsets`() {
        val row = LeaderboardArt.row(Component.text("Vibe"), Component.text("1 win"))
        fun text(c: Component): String = (c as? TextComponent)?.content().orEmpty() +
            c.children().joinToString("") { text(it) }
        assertEquals("Vibe  |  1 win", text(row))
    }

    private fun spaces(component: Component): Int {
        val own = (component as? TextComponent)?.content().orEmpty().sumOf { c ->
            when (c.code) {
                in 0xE010..0xE017 -> -(1 shl (c.code - 0xE010))
                in 0xE018..0xE01F -> 1 shl (c.code - 0xE018)
                else -> 0
            }
        }
        return own + component.children().sumOf(::spaces)
    }

    @Test fun `shifts are built from power-of-two spaces`() {
        listOf(-241, -128, -7, -1, 1, 13, 120, 300).forEach { assertEquals(it, spaces(LeaderboardArt.shift(it)), "shift $it") }
        assertEquals(Component.empty(), LeaderboardArt.shift(0))
    }

    @Test fun `text over art leaves the cursor exactly after the art`() {
        // Only the art's own advance remains: the text and both moves cancel out.
        listOf(1, 9, 10, 57, 999).forEach { rank ->
            val badge = LeaderboardArt.rank(rank)
            val number = TextWidth.of(rank.toString())
            assertEquals(-number, spaces(badge), "rank $rank")
        }
        val heading = Component.text("Lifetime  Players  Page 1 of 1")
        assertEquals(-TextWidth.of(heading), spaces(LeaderboardArt.banner(heading)))
    }

    @Test fun `player and viewer rows add no cursor movement outside the badge`() {
        for (label in listOf("Your rank ", "PlayerName123456")) {
            val badge = LeaderboardArt.rank(12)
            val row = LeaderboardArt.row(Component.text(label).append(badge), Component.text("125 wins"))
            assertEquals(spaces(badge), spaces(row))
        }
    }

    @Test fun `buttons end exactly after their art`() {
        // Labels are 3 px narrower than the art's advance: 4 px inside the button, so the client never scrolls them.
        assertEquals(-TextWidth.of("Previous") - 3, spaces(LeaderboardArt.button("Previous", LeaderboardArt.Button.DISABLED)))
        assertEquals(-TextWidth.of("Close") - 3, spaces(LeaderboardArt.button("Close", LeaderboardArt.Button.NORMAL, wide = true)))
    }

    private fun strips(component: Component): List<Int> {
        val own = (component as? TextComponent)?.content().orEmpty().map { it.code }.filter { it in 0xE100..0xE6FF }
        return own + component.children().flatMap(::strips)
    }

    @Test fun `background is a column of strips that takes no width`() {
        val column = LeaderboardArt.background(100)
        // 100 px: the top strip, middles 9 px apart down to the bottom strip, and the bottom strip at exactly 90 px.
        assertEquals(listOf(0xE100) + (1..9).map { 0xE200 + it } + (0xE400 + 90), strips(column))
        // Each strip's advance is undone, so only the moves remain: one panel width back per strip.
        assertEquals(-11 * LeaderboardArt.PANEL_ADVANCE, spaces(column))
        assertEquals(0xE400 + LeaderboardArt.MAX_PANEL_HEIGHT - 10, strips(LeaderboardArt.background(10_000)).last())
    }

    @Test fun `default font widths`() {
        assertEquals(6 * 3, TextWidth.of("abc"))
        assertEquals(2 + 3 + 4, TextWidth.of("ilt"))
        assertEquals(7 + 7 + 7 + 4, TextWidth.of("Abc ", bold = true))
    }
}
