package net.badgersmc.ek.infrastructure.i18n

import io.mockk.mockk
import net.badgersmc.ek.domain.*
import net.badgersmc.nexus.i18n.LangHost
import net.badgersmc.nexus.i18n.LangService
import net.badgersmc.nexus.i18n.Locale
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

class OvertimeMessagesTest {
    @TempDir lateinit var directory: Path
    private val plain = PlainTextComponentSerializer.plainText()

    @Test fun `bundled titles announcements and hold text render without unexpanded variables`() {
        val lang = LangService(object : LangHost {
            override val dataFolder = directory.toFile()
            override val resourceClassLoader = KothLang::class.java.classLoader
        }, Locale("en_US"), KothLang::class.java).also { it.reload(); it.registerKothTags() }
        val text = OvertimeMessages(lang)
        val rules = text.rules(true, true)
        assertEquals("[KOTH] Guild KOTH • Each guild on the hill earns 1 point per second, even when contested. Highest score wins. Tied leaders enter overtime. No invisibility on the hill.", plain.serialize(rules))
        val colors = rules.iterator(net.kyori.adventure.text.ComponentIteratorType.DEPTH_FIRST)
            .asSequence().mapNotNull { it.color()?.value() }.toSet()
        assertTrue(colors.containsAll(setOf(0xffcf1f, 0xfff6e0, 0xff8f82)))
        val blitz = plain.serialize(text.rules(false, false))
        assertTrue(blitz.startsWith("[KOTH] Solo KOTH • Each player"))
        assertTrue(blitz.endsWith("No overtime in Blitz. No invisibility on the hill."))
        val arena = "WinterFell"
        assertEquals("OVERTIME", plain.serialize(text.title(arena).title()))
        assertEquals("WinterFell • Hold the hill for 10s", plain.serialize(text.title(arena).subtitle()))
        assertEquals("[KOTH] The clock has struck zero. WinterFell stands unclaimed. Tied leaders: hold the hill alone for 10 seconds. 90 seconds remain.",
            plain.serialize(text.opening(arena, false, 90)))
        assertTrue(plain.serialize(text.opening(arena, true, 86)).contains("Any eligible side: hold the hill alone for 10 seconds. 86 seconds remain."))
        assertEquals("[KOTH] Enthusiast broke the deadlock and claimed WinterFell in overtime!",
            plain.serialize(text.victory(arena, "Enthusiast")))
        assertEquals("[KOTH] The final bell tolls. No side held WinterFell long enough.", plain.serialize(text.timeout(arena)))
        assertEquals("[KOTH] Enthusiast broke the deadlock and claimed WinterFell in overtime!",
            plain.serialize(text.victory(arena, "<gradient:red:gold>Enthusiast</gradient>", guild = true)))
        val now = Instant.parse("2026-12-12T20:15:00Z")
        val event = KothEvent(UUID.randomUUID(), KothArena("hill", "conquest", mockk(), durationSeconds = 900,
            captureSeconds = 60), now.minusSeconds(900), now).also { it.overtimeEnabled = true }
        val overtime = checkNotNull(ConquestOvertime.open(event, now))
        assertTrue(plain.serialize(text.action(overtime, 90, false, "<red>Guild")).contains("<red>Guild"))
    }
}
