package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.WeeklyCalendar
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.TeamMode
import org.bukkit.configuration.file.YamlConfiguration
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

class WeeklyScheduleLoaderTest {
    @Test fun winterFellRegularSlotsMixModesWithoutTriples() {
        val input = profile().apply { set("schedule.weekly.normal-mode-seed", 94173021L) }
        val cfg = EnthusiaKothConfig(
            schedule = ScheduleConfigLoader.load(input, eastern),
            arenas = ArenaConfigLoader.load(input))
        val modes = (0L until 730L).flatMap { day ->
            WeeklyCalendar.occurrences(cfg, LocalDate.of(2026, 12, 13).plusDays(day))
        }.filter { it.arenaId == "plain" }.map { it.teamMode }
        val solos = modes.count { it == TeamMode.SOLO }
        println("Regular slots: $solos Solo, ${modes.size - solos} Guild. First two: ${modes.take(2)}")
        assertTrue(solos.toDouble()/modes.size in 0.45..0.55, "solo count $solos of ${modes.size}")
        assertTrue(modes.windowed(3).none { it.distinct().size == 1 })
        assertTrue(modes.zipWithNext().any { it.first == it.second })
    }
    private val eastern = ZoneId.of("America/New_York")
    private fun profile() = YamlConfiguration().apply {
        set("general.timezone", eastern.id)
        set("schedule.enabled", true)
        set("schedule.weekly.enabled", true)
        set("schedule.weekly.normal-from", "2026-12-13T13:00")
        set("schedule.weekly.blitz-from", "2026-12-18T13:00")
        set("schedule.weekly.times", listOf("13:00","21:00","05:00"))
        set("schedule.weekly.normal-arenas", listOf("plain"))
        set("schedule.blitz.enabled", true)
        set("schedule.blitz.days", listOf("FRIDAY","SATURDAY","SUNDAY"))
        set("schedule.blitz.arenas", listOf("fast"))
        set("arenas.plain.family", "conquest")
        set("arenas.fast.family", "score")
        set("arenas.secret.family", "moving")
    }
    @Test fun rejectInvalidSeedAndIncompatibleRotation() {
        for ((path, value) in listOf(
            "schedule.weekly.normal-mode-seed" to "unseeded",
            "schedule.weekly.normal-arenas" to listOf("plain", "fast"),
            "arenas.plain.ignore-factions" to true
        )) {
            val input = profile().apply { set("schedule.weekly.normal-mode-seed", 10); set(path, value) }
            assertThrows(IllegalArgumentException::class.java) { ScheduleConfigLoader.load(input, eastern) }
        }
    }

    @Test fun explicitBlitzPlansRequireCompleteSafeWeekAndKeepTheOriginalLaunch() {
        val friday = listOf("GUILD_CONTROL", "SOLO_HOLD", "GUILD_PRESENCE", "SOLO_PRESENCE")
        val sunday = List(4) { "GUILD_CONTROL" }
        val input = profile().apply {
            set("schedule.blitz.arenas", listOf("plain"))
            set("schedule.weekly.blitz-pioneer-mode", "GUILD")
            set("match-resolution.enabled", true)
            set("reward-protection.enabled", true)
            set("schedule.weekly.blitz-rotation-from", "2026-12-19")
            set("schedule.weekly.blitz-rotation.friday", friday)
            set("schedule.weekly.blitz-rotation.saturday", friday.reversed())
            set("schedule.weekly.blitz-rotation.sunday", sunday)
        }
        fun read() = requireNotNull(ScheduleConfigLoader.load(input, eastern).weekly)
        assertEquals(Instant.parse("2026-12-18T18:00:00Z"), read().blitzFrom)
        assertNull(read().blitzPlan(LocalDate.parse("2026-12-18")))
        assertEquals(friday.reversed(), read().blitzPlan(LocalDate.parse("2026-12-19"))!!.map { it.name })
        for ((key, bad) in listOf(
            "schedule.weekly.blitz-rotation.saturday" to listOf("GUILD_CONTROL"),
            "schedule.weekly.blitz-rotation.saturday" to List(4) { "MOVING" },
            "schedule.weekly.blitz-rotation.sunday" to friday,
            "schedule.weekly.blitz-rotation-from" to "2026-12-17",
            "match-resolution.enabled" to false,
            "arenas.plain.ignore-factions" to true,
        )) {
            val old = input.get(key)
            input.set(key, bad)
            assertThrows(IllegalArgumentException::class.java, { read() }, key)
            input.set(key, old)
        }
    }

    @Test fun legacyAndNewDefaultStayOff() {
        val default = YamlConfiguration.loadConfiguration(java.io.File("src/main/resources/config.yml"))
        for (cfg in listOf(default, YamlConfiguration())) {
            val schedule = ScheduleConfigLoader.load(cfg, eastern)
            assertFalse(schedule.enabled)
            assertNull(schedule.weekly)
        }
    }
    @Test fun cutoversAreExplicitLocalInstants() {
        val schedule = requireNotNull(ScheduleConfigLoader.load(profile(), eastern).weekly)
        assertEquals(Instant.parse("2026-12-13T18:00:00Z"),schedule.normalFrom)
        assertEquals(Instant.parse("2026-12-18T18:00:00Z"),schedule.blitzFrom)
        assertEquals(listOf(5,13,21),schedule.times.map { it.hour })
        assertFalse(schedule.permits("secret", "MOVING"))
        assertFalse(schedule.permits("moving", "capture"))
    }
    @Test fun configuredFloorMustFitBeforeItCanOwnAWeeklySlot() {
        val cfg = profile().apply {
            set("arenas.fast.center.x", .5)
            set("arenas.fast.center.z", .5)
            set("arenas.fast.capture-footprint", listOf(".#.", "###", ".#."))
        }
        assertNotNull(ScheduleConfigLoader.load(cfg,eastern).weekly)
        cfg.set("arenas.fast.capture-footprint", "not a list")
        assertThrows(IllegalArgumentException::class.java) { ScheduleConfigLoader.load(cfg,eastern) }
    }

    @Test fun duplicatePhysicalDestinationIsNotAnAlternateVenue() {
        val cfg = profile().apply {
            set("schedule.blitz.arenas",listOf("plain","fast"))
            set("arenas.plain.world","world")
            set("arenas.fast.world","world")
        }
        assertThrows(IllegalArgumentException::class.java) { ScheduleConfigLoader.load(cfg,eastern) }
        cfg.set("arenas.fast.world","other")
        assertNotNull(ScheduleConfigLoader.load(cfg,eastern).weekly)
    }

    @Test fun malformedOrUnsafeProfilesAreRejected() {
        for ((key,value) in listOf(
            "weekly.times" to listOf("13:00","13:00"),
            "weekly.enabled" to "maybe",
            "weekly.normal-from" to "2026-12-13T06:00",
            "weekly.blitz-from" to "2026-12-17T13:00",
            "weekly.normal-arenas" to emptyList<String>(),
            "weekly.normal-arenas" to listOf("secret"),
            "blitz.arenas" to listOf("secret"),
            "blitz.arenas" to emptyList<String>(),
            "blitz.arenas" to listOf("unknown"),
            "blitz.days" to listOf("Friday","Funday"),
            "blitz.enabled" to false,
            "blitz.round-seconds" to 7200,
        )) {
            val input = profile().apply { set("schedule.$key", value) }
            assertThrows(IllegalArgumentException::class.java, { ScheduleConfigLoader.load(input, eastern) },key)
        }
    }

    @Test fun pioneerModeRequiresVerifiedProtectionAndACompatibleRoster() {
        val cfg = profile().apply {
            set("schedule.weekly.blitz-pioneer-mode","GUILD")
            set("schedule.blitz.arenas",listOf("plain"))
        }
        fun load() = ScheduleConfigLoader.load(cfg,eastern).weekly?.pioneerMode?.name
        assertThrows(IllegalArgumentException::class.java) { load() }
        cfg.set("reward-protection.enabled",true)
        cfg.set("match-resolution.enabled",true)
        cfg.set("reward-protection.allow-unopposed-standard-wins",true)
        assertEquals("GUILD",load())
        cfg.set("schedule.blitz.rounds",1)
        assertThrows(IllegalArgumentException::class.java) { load() }
        cfg.set("schedule.blitz.rounds",4)
        cfg.set("arenas.plain.ignore-factions",true)
        assertThrows(IllegalArgumentException::class.java) { load() }
        cfg.set("schedule.weekly.blitz-pioneer-mode","SOLO")
        assertThrows(IllegalArgumentException::class.java) { load() }
        cfg.set("schedule.blitz.arenas",listOf("fast"))
        assertEquals("SOLO",load())
        cfg.set("reward-protection.require-opposition",false)
        assertThrows(IllegalArgumentException::class.java) { load() }
        cfg.set("schedule.weekly.blitz-pioneer-mode","OFF")
        assertNull(load())
    }
}
