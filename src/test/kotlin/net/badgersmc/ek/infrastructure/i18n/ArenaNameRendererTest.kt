package net.badgersmc.ek.infrastructure.i18n

import net.badgersmc.nexus.i18n.LangHost
import net.badgersmc.nexus.i18n.LangService
import net.badgersmc.nexus.i18n.Locale
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ArenaNameRendererTest {
    @TempDir lateinit var directory: Path
    private val plain = PlainTextComponentSerializer.plainText()
    private fun lang(): LangService {
        val host = object : LangHost {
            override val dataFolder = directory.toFile()
            override val resourceClassLoader = KothLang::class.java.classLoader
        }
        return LangService(host, Locale("en_US"), KothLang::class.java).also { it.reload(); it.registerKothTags() }
    }
    private fun leaves(component: Component, parent: Style = Style.empty()): List<Pair<String, Style>> {
        val inherited = component.style().merge(parent, Style.Merge.Strategy.IF_ABSENT_ON_TARGET)
        return (if (component is TextComponent && component.content().isNotEmpty()) listOf(component.content() to inherited) else emptyList()) +
            component.children().flatMap { leaves(it, inherited) }
    }
    @Test fun `both RGB syntaxes and legacy decorations retain emojis`() {
        for (raw in listOf("&#12AbEF&lSummit 🧑🏽‍🚀", "&x&1&2&a&b&e&f&lSummit 🧑🏽‍🚀", "§x§1§2§a§b§e§f§lSummit 🧑🏽‍🚀")) {
            val value = raw.arenaComponent()
            assertEquals("Summit 🧑🏽‍🚀", plain.serialize(value))
            val style = leaves(value).single().second
            assertEquals(TextColor.color(0x12ABEF), style.color())
            assertEquals(TextDecoration.State.TRUE, style.decoration(TextDecoration.BOLD))
        }
        assertEquals("Crête & Summit 🏆", plain.serialize("Crête & Summit 🏆".arenaComponent()))
    }
    @Test fun `crown lines render their wording, arena and command`() {
        val service = lang()
        val usage = plain.serialize(service.msg("crown.usage"))
        assertTrue(usage.contains("/ekoth crown accept-binding <final> <revision> for a recovery final"), usage)
        assertTrue(usage.contains("/ekoth crown accept-helmet-loss <final> <revision> for the first final"), usage)
        val announcement = service.arenaMsg("crown.announce-recovery", "arena" to "&cSummit".arenaComponent(),
            "command" to Component.text("/ekoth crown accept-binding slot test-v1"))
        assertTrue(plain.serialize(announcement).contains("Crown of Sorrow recovery final at Summit."))
        assertTrue(plain.serialize(announcement).endsWith("Accept before the start with /ekoth crown accept-binding slot test-v1."))
        assertEquals(TextColor.color(0xFFD0C6), leaves(service.msg("crown.binding-refused")).first { it.first.startsWith("That") }.second.color())
    }
    @Test fun `error lines use the configurable error prefix in crimson`() {
        val result = lang().msg("command.error.no_permission")
        assertEquals("[KOTH] You don't have permission.", plain.serialize(result))
        assertEquals(TextColor.color(0xC0261D), leaves(result).first { it.first.startsWith("[") }.second.color())
    }
    @Test fun `actual Nexus templates preserve prefix and scope arena styling`() {
        val service = lang()
        service.registerGlobalResolver("entered", Placeholder.parsed("entered", "<aqua>FainNoir"))
        val result = service.arenaMsg("koth.enter", "koth_name" to "&#12ABEF&lSummit 🏆".arenaComponent(), "captime" to "3m")
        assertTrue(plain.serialize(result).contains("FainNoir entered the Summit 🏆 KOTH! Cap in 3m!"))
        assertTrue(plain.serialize(result).startsWith("[KOTH] FainNoir"))
        val rendered = leaves(result)
        val name = rendered.first { it.first.contains("Summit") }.second
        val after = rendered.first { it.first.contains("KOTH!") }.second
        assertEquals(TextColor.color(0x12ABEF), name.color())
        assertNotEquals(name.color(), after.color())
        assertNotEquals(TextDecoration.State.TRUE, after.decoration(TextDecoration.BOLD))
    }
    @Test fun `default bossbar inserts components without debug text and retains time style`() {
        val service = lang()
        val result = service.arenaMsg("bossbar.format_with_capper", "koth_name" to "&cSummit 🏆".arenaComponent(),
            "capper" to "FainNoir", "contested" to service.msg("bossbar.contested"), "time" to "1m 45s")
        assertTrue(plain.serialize(result).contains("Summit 🏆"))
        assertFalse(plain.serialize(result).contains("TextComponent"))
        // Each separator has a space after it, so the capper and the time don't run into the bar.
        assertTrue(plain.serialize(result).contains("| FainNoir"))
        assertTrue(plain.serialize(result).contains("| 1m 45s"))
        assertTrue(plain.serialize(service.arenaMsg("bossbar.format_no_capper", "koth_name" to "Summit".arenaComponent(), "time" to "2m 0s"))
            .endsWith("| 2m 0s"))
        val rendered = leaves(result)
        assertEquals(TextColor.color(0xFF5555), rendered.first { it.first.contains("Summit") }.second.color())
        // The time keeps the studio gold from the bossbar template rather than inheriting the arena name colour.
        assertEquals(TextColor.color(0xFFCF1F), rendered.first { it.first.contains("1m 45s") }.second.color())
    }
    @Test fun `scheduled warning renders a formatted name using the real language service`() {
        val result = lang().arenaMsg("koth.warning_starts_in", "koth_name" to "&#FFAA00Summit 🏆".arenaComponent(),
            "when" to net.badgersmc.ek.application.ScheduleService.startsIn(5))
        assertTrue(plain.serialize(result).contains("Summit 🏆"))
        assertFalse(plain.serialize(result).contains("TextComponent"))
        assertTrue(plain.serialize(result).contains("starts in 5 minutes!"))
        // One minute reads naturally rather than "1 minutes".
        val one = lang().arenaMsg("koth.warning_starts_in", "koth_name" to "Summit".arenaComponent(),
            "when" to net.badgersmc.ek.application.ScheduleService.startsIn(1))
        assertTrue(plain.serialize(one).contains("starts in 1 minute!"))
    }
    @Test fun `flare interpolation and scoreboard serialization preserve boundaries`() {
        val result = "&aFlare: {KOTH} / Ready".withArenaName("&#12ABEF&lSummit 🏆")
        assertEquals("Flare: Summit 🏆 / Ready", plain.serialize(result))
        val rendered = leaves(result)
        assertEquals(TextColor.color(0x12ABEF), rendered.first { it.first.contains("Summit") }.second.color())
        assertEquals(TextColor.color(0x55FF55), rendered.first { it.first.contains("Ready") }.second.color())
        assertTrue("&#12ABEFHill".arenaLegacyText().startsWith("§x§1§2§a§b§e§f"))
    }
}
