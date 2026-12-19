package net.badgersmc.ek.application

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PresenceHudTest {
    private val plain = PlainTextComponentSerializer.plainText()

    @Test fun compactStandings() {
        val bar = PresenceHud.standings("24s", listOf("Glacier" to 18, "Summit" to 12, "Alpine" to 9, "Extra" to 2))
        assertEquals("24s  •  #1 Glacier 18  •  #2 Summit 12  •  #3 Alpine 9", plain.serialize(bar))
        assertTrue(bar.children().mapNotNull { it.color() }.distinct().size >= 4)
    }

    @Test fun literalNamesAndOvertime() {
        val bar = PresenceHud.standings("OVERTIME • 1m 20s", listOf("<red>" to 8, "A".repeat(32) to 7))
        assertEquals("OVERTIME • 1m 20s  •  #1 <red> 8  •  #2 AAAAAAAAA… 7", plain.serialize(bar))
    }

    @Test fun guildStandingsIgnoreDarkColorsDecorationsAndForeignFonts() {
        val bar = PresenceHud.standings("12m 14s", listOf(
            "<bold>Vibe</bold>" to 99,
            "<shadow:#000000><font:custom:hud><obfuscated>WinterWanderers</obfuscated></font></shadow>" to 69,
            "§0\uE010Okay" to 39,
        ), guild = true)
        assertEquals("12m 14s  •  #1 Vibe 99  •  #2 WinterWanderers 69  •  #3 Okay 39", plain.serialize(bar))
        val nodes = bar.iterator(net.kyori.adventure.text.ComponentIteratorType.DEPTH_FIRST).asSequence().toList()
        assertTrue(nodes.none { it.font() != null || it.color()?.value() == 0 })
        val textNodes = nodes.filterIsInstance<net.kyori.adventure.text.TextComponent>()
        for (name in listOf("Vibe", "WinterWanderers", "Okay")) {
            assertEquals(0xfff6e0, textNodes.single { it.content() == name }.color()?.value())
        }
    }

    @Test fun longGuildsAreBoundedAndNeverSplitAGrapheme() {
        val prefix = "12345678e\u0301"
        val bar = PresenceHud.standings("1s", listOf(
            "$prefix" + "A".repeat(20) to 3, "B".repeat(32) to 2, "C".repeat(32) to 1,
        ), guild = true)
        assertEquals("1s  •  #1 $prefix… 3  •  #2 BBBBBBBBB… 2  •  #3 CCCCCCCCC… 1", plain.serialize(bar))
    }

    @Test fun chatGuildLabelsStillKeepTheirColors() {
        val label = PresenceHud.teamLabel("<gradient:#ff0000:#0000ff>Enthusiast</gradient>", true)
        assertEquals("Enthusiast", plain.serialize(label))
        val colors = label.iterator(net.kyori.adventure.text.ComponentIteratorType.DEPTH_FIRST)
            .asSequence().mapNotNull { it.color()?.value() }.toSet()
        assertTrue(colors.containsAll(setOf(0xff0000, 0x0000ff)))
    }

    @Test fun guildStylesCannotAddActionsAndKeepWholeCodePoints() {
        val label = PresenceHud.teamLabel("<click:run_command:'/test'><red>Tag</red></click>", true)
        assertFalse(label.iterator(net.kyori.adventure.text.ComponentIteratorType.DEPTH_FIRST)
            .asSequence().any { it.clickEvent() != null })
        val bar = PresenceHud.standings("1s", listOf("<bold>12345678🌟AB</bold>" to 2), guild = true)
        assertEquals("1s  •  #1 12345678🌟AB 2", plain.serialize(bar))
    }

    @Test fun mixedLegacyAndMiniMessageTagsRemainReadable() {
        assertEquals("R & D", plain.serialize(PresenceHud.teamLabel("R & D", true)))
        assertEquals("Frost", plain.serialize(PresenceHud.teamLabel("§a<bold>Frost</bold>", true)))
    }

    @Test fun scoreFeedback() {
        assertEquals("GUILD  •  24 pts  •  +1/s", plain.serialize(PresenceHud.score(true, 24)))
        assertEquals("SOLO  •  1 pt  •  +1/s", plain.serialize(PresenceHud.score(false, 1)))
        assertEquals("GUILD  •  Ineligible to score", plain.serialize(PresenceHud.score(true, null)))
    }
}
