package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.every
import io.mockk.mockk
import net.badgersmc.ek.application.ScheduleService
import net.badgersmc.ek.config.*
import net.badgersmc.ek.domain.CaptureZone
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.LockState
import net.badgersmc.ek.infrastructure.persistence.InMemoryScheduleStateStore
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.*

/** Exercise the real automatic calendar and player presentation with a fixed Eastern clock. */
class KothScheduleCommandTest {
    private val zone = ZoneId.of("America/New_York")
    private val sunday = Instant.parse("2026-12-13T18:00:00Z")
    private val friday = Instant.parse("2026-12-18T18:00:00Z")
    private val weekly = WeeklySchedule(sunday, friday, listOf(5, 13, 21).map { LocalTime.of(it, 0) }, listOf("koth2"))
    private val base = EnthusiaKothConfig(
        schedule = ScheduleConfig(enabled = true, zone = zone, weekly = weekly,
            blitz = BlitzConfig(enabled = true, days = setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
                startTimes = listOf("13:00"), rounds = 4, arenas = listOf("koth2"))),
        arenas = mapOf("koth2" to ArenaConfig(family = "conquest")),
    )

    private fun view(at: Instant, cfg: EnthusiaKothConfig = base, admin: Boolean = false): String {
        val lang = mockk<LangService>()
        every { lang.msg(any(), *anyVararg()) } answers {
            @Suppress("UNCHECKED_CAST")
            val values = (args[1] as Array<Pair<String, Any>>).joinToString(" ") { it.second.toString() }
            Component.text("${firstArg<String>()} $values")
        }
        val loaded = mapOf("koth2" to KothArena(id="koth2", family="conquest", zone=mockk<CaptureZone>(),
            durationSeconds=900, captureSeconds=120, displayName="WinterFell"))
        val scheduler = ScheduleService({ cfg }, mockk(), { loaded }, InMemoryScheduleStateStore(),
            Clock.fixed(at, zone), logger = {})
        val command = KothCommand(mockk(relaxed = true), { cfg }, mockk(), scheduler,
            mockk(), mockk(), mockk(), mockk(), lang, { loaded }, {}, {}, { _, _, _ -> "" },
            { _, _ -> "" }, { _, _ -> "" }, { emptyList() }, openCrownFinals = { emptyMap() })
        val lines = mutableListOf<String>()
        val player = mockk<Player>(relaxed = true)
        every { player.hasPermission(any<String>()) } answers { admin || firstArg<String>() == "enthusiakoth.command" }
        every { player.sendMessage(any<Component>()) } answers {
            lines.add(PlainTextComponentSerializer.plainText().serialize(firstArg<Component>()))
            Unit
        }
        command.schedule(player, at)
        return lines.joinToString("\n").also {
            if (!admin) assertFalse("schedule-id" in it || "koth2" in it, it)
        }
    }

    @Test fun winterFellShowsTheSelectedModeForEachRegularTime() {
        val cfg = base.copy(schedule = base.schedule.copy(weekly = weekly.copy(normalModeSeed = 94173021L)))
        val result = view(sunday.minusSeconds(60), cfg)
        val slots = net.badgersmc.ek.application.WeeklyCalendar.occurrences(cfg, sunday.atZone(zone).toLocalDate())
        assertEquals(2, slots.size)
        for (slot in slots) {
            val label = if (slot.teamMode == net.badgersmc.ek.domain.TeamMode.SOLO) "Solo" else "Guild"
            assertTrue("${slot.instant.atZone(zone).toLocalTime()} · $label" in result, result)
        }
        assertEquals(view(friday.minusSeconds(30)), view(friday.minusSeconds(30), cfg))
    }

    @Test fun futureCutoverShowsTomorrowAndDoesNotInventTheManualOpener() {
        val result = view(Instant.parse("2026-12-12T06:00:00Z"))
        assertTrue("Sun, Dec 13 2026 at 1:00 PM EST" in result, result)
        assertTrue("1d 12h" in result && "WinterFell" in result && "America/New_York" in result, result)
        assertTrue("13:00" in result && "21:00" in result, result)
        assertFalse("15:00" in result || "05:00" in result, result)
        assertTrue("Sun, Dec 13 2026" in view(sunday.minus(Duration.ofDays(12))))
    }

    @Test fun warningLookbackDoesNotIncludeAnAlreadyStartedMatchOrOmitTheNextOne() {
        assertTrue("Next automatic KOTH in 1s" in view(sunday.minusMillis(200)))
        val result = view(sunday)
        assertTrue("Sun, Dec 13 2026 at 9:00 PM EST" in result && "8h" in result, result)
        assertFalse("entry_time 13:00" in result, result)
        assertTrue("Mon, Dec 14 2026 at 5:00 AM EST" in view(sunday.plusSeconds(28_800)))
        assertTrue("crown.schedule-id" in view(sunday, admin = true))
    }

    @Test fun disabledEmptyAndLockedCalendarsDoNotShowAPhantomStart() {
        val disabled = view(sunday, base.copy(schedule = base.schedule.copy(enabled = false)))
        assertTrue("schedule_disabled" in disabled && "Next automatic" !in disabled)
        val empty = view(sunday, base.copy(arenas = emptyMap()))
        assertTrue("No upcoming automatic KOTH" in empty && "entry_time" !in empty)
        val locked = view(sunday, base.copy(locks = LockConfig(LockState.ALL_LOCKED)))
        assertTrue("paused" in locked && "Next automatic" !in locked && "entry_time" !in locked)
    }

    @Test fun playerScheduleShowsAllFourBlitzRulesAndFixedStartTimes() {
        val day = friday.atZone(zone).toLocalDate().plusDays(1)
        val start = day.atTime(13, 0).atZone(zone).toInstant()
        val rules = listOf(BlitzRule.SOLO_HOLD, BlitzRule.GUILD_CONTROL, BlitzRule.SOLO_PRESENCE, BlitzRule.GUILD_PRESENCE)
        val custom = base.copy(schedule = base.schedule.copy(
            blitz = base.schedule.blitz.copy(breakSeconds = 10),
            weekly = weekly.copy(times = listOf(LocalTime.of(13, 0)), blitzRotationFrom = day,
                blitzRotation = mapOf(DayOfWeek.SATURDAY to rules))))
        val display = view(start.minusSeconds(1), custom)
        listOf("13:00", "13:05", "13:10", "13:15").zip(rules).forEach { (time, rule) ->
            assertTrue("$time \u2022 Blitz \u2022 ${rule.label}" in display, display)
        }
    }

    @Test fun blitzStartsAtItsOwnCutoverAndDoesNotExposeAnInternalRoundId() {
        val first = view(friday.minusSeconds(60))
        assertTrue("Fri, Dec 18 2026 at 1:00 PM EST" in first && "1m" in first, first)
        val next = view(friday)
        assertTrue("WinterFell" in next && "1:00 PM EST" !in next && "blitz:" !in next, next)
    }
}
