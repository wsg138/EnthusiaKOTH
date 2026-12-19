package net.badgersmc.ek.application

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.badgersmc.ek.config.*
import net.badgersmc.ek.domain.CaptureZone
import net.badgersmc.ek.domain.EventKind
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.TeamMode
import net.badgersmc.ek.infrastructure.persistence.InMemoryScheduleStateStore
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import net.badgersmc.ek.infrastructure.i18n.nextBlitzVenue
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import java.time.*
import java.time.DayOfWeek.*

class WeeklyCalendarTest {
    private val zone = ZoneId.of("America/New_York")
    private val normal = Instant.parse("2026-12-13T18:00:00Z")
    private val change = Instant.parse("2026-12-18T18:00:00Z")
    private val weekly = WeeklySchedule(normal, change, listOf(5, 13, 21).map { LocalTime.of(it, 0) }, listOf("plain"))
    private val blitz = BlitzConfig(enabled = true, days = setOf(FRIDAY, SATURDAY, SUNDAY),
        startTimes = listOf("18:00"), rounds = 4, arenas = listOf("fast"))
    private val base = EnthusiaKothConfig(
        schedule = ScheduleConfig(true, zone, 300, listOf("13:00", "16:00"), blitz, weekly),
        arenas = mapOf("plain" to ArenaConfig(family = "conquest", schedule = listOf("13:00")),
            "fast" to ArenaConfig(ignoreFactions = true), "hidden" to ArenaConfig(family = "moving", schedule = listOf("13:00"))),
    )
    private fun rows(day: String, cfg: EnthusiaKothConfig = base) = WeeklyCalendar.occurrences(cfg, LocalDate.parse(day))
    private fun isSeries(o: ScheduledOccurrence) = BlitzRound.parse(o.id) != null
    private fun opener(o: ScheduledOccurrence) = BlitzRound.parse(o.id)?.isFirst != false
    private val loaded by lazy {
        base.arenas.mapValues { (id, a) -> KothArena(id = id, family = a.family, durationSeconds = 900,
            captureSeconds = 120, zone = mockk<CaptureZone>(relaxed = true), ignoreFactions = a.ignoreFactions, schedule = a.schedule) }
    }
    private fun service(
        at: Instant, state: InMemoryScheduleStateStore = InMemoryScheduleStateStore(),
        koth: KothService = mockk(relaxed = true), warnings: MutableList<String> = mutableListOf(),
        cfg: EnthusiaKothConfig = base, candidates: () -> Map<String, KothArena> = { loaded },
    ) = ScheduleService({ cfg }, koth, candidates, state, Clock.fixed(at, zone),
        { id, _ -> warnings.add(id) }, {}, { 10 }, { id, _ -> warnings.add("discord:$id") })

    @Test fun regularWinterfellSlotsAlternateWithoutChangingBlitzOrSeededDraws() {
        val schedule = base.schedule.copy(weekly=weekly.copy(times=listOf(LocalTime.of(13,0),LocalTime.of(15,0))))
        val cfg = base.copy(schedule=schedule,teamObjectives=true)
        val normalDay=rows("2026-12-15",cfg)
        assertEquals(listOf(TeamMode.SOLO,TeamMode.GUILD),normalDay.map { it.teamMode })
        assertEquals(rows("2026-12-19",cfg.copy(teamObjectives=false)),rows("2026-12-19",cfg))
        val seeded=base.copy(schedule=base.schedule.copy(weekly=weekly.copy(normalModeSeed=42L)))
        assertEquals(rows("2026-12-15",seeded),rows("2026-12-15",seeded.copy(teamObjectives=true)))
    }

    @Test fun seededModesMatchForwardReplayAcrossWeekendsAndRestarts() {
        val seed = 94173021L
        val calendar = weekly.copy(normalModeSeed = seed)
        val cfg = base.copy(schedule = base.schedule.copy(weekly = calendar))
        val history = mutableListOf<TeamMode>()
        val days = (0L..365L).map { LocalDate.of(2026, 12, 13).plusDays(it) }
        val reversed = days.reversed().associateWith { WeeklyCalendar.occurrences(cfg, it) }
        for (day in days) {
            val events = reversed.getValue(day)
            assertEquals(WeeklyCalendar.occurrences(base, day).filter(::isSeries), events.filter(::isSeries))
            for (event in events.filterNot(::isSeries)) {
                val coin = java.util.SplittableRandom(seed xor event.instant.epochSecond).nextBoolean()
                val expected = when (history.takeLast(2)) {
                    listOf(TeamMode.SOLO, TeamMode.SOLO) -> TeamMode.GUILD
                    listOf(TeamMode.GUILD, TeamMode.GUILD) -> TeamMode.SOLO
                    else -> if (coin) TeamMode.SOLO else TeamMode.GUILD
                }
                assertEquals(expected, event.teamMode, event.instant.toString())
                history.add(expected)
            }
        }
        val first = service(normal.minusSeconds(1), cfg = cfg).previewUpcoming(cfg, loaded, 12)
        assertEquals(setOf(TeamMode.SOLO, TeamMode.GUILD), first.map { it.teamMode }.toSet())
        for (event in first.distinctBy { it.teamMode }) {
            val koth = mockk<KothService>(relaxed = true) {
                every { queueStart(any(), any(), any(), any(), any()) } returns true
            }
            val store = InMemoryScheduleStateStore()
            repeat(2) { service(event.instant, store, koth, cfg = cfg).tick() }
            verify(exactly = 1) { koth.queueStart(loaded.getValue("plain"), EventKind.SCHEDULED, event.instant, event.teamMode, event.id) }
        }
    }

    @Test fun firstWeekendDoesNotArmSaturdayOrSundayMorningOrUseDailyTimes() {
        val api = service(Instant.parse("2026-12-12T20:00:00Z"))
        assertTrue(api.occurrencesForDate(LocalDate.parse("2026-12-12")).isEmpty())
        assertEquals(normal, api.nextScheduledStart())
        assertEquals(normal, api.nextStartFor("plain")?.instant)
        assertNull(api.nextStartFor("hidden"))
        assertEquals(change, api.nextBlitz().first().instant)
        assertEquals(listOf(normal, normal.plusSeconds(28800)), api.occurrencesForDate(LocalDate.parse("2026-12-13")).map { it.instant })
        assertEquals(api.occurrencesForDate(LocalDate.parse("2026-12-18")), rows("2026-12-18"))
        val expected = api.occurrencesBetween(normal.minusSeconds(86400), Instant.parse("2026-12-21T10:00:00Z"))
        assertEquals(expected.size, expected.map { it.id }.distinct().size)
        assertEquals(expected.size, expected.map { it.instant }.distinct().size)
        assertEquals(15, expected.count { it.instant < change && !isSeries(it) })
        assertEquals(8, expected.count { isSeries(it) && opener(it) })
        assertEquals(32, expected.count(::isSeries))
        assertTrue(expected.filter(::isSeries).all { it.teamMode == TeamMode.SOLO && it.arenaId == "fast" && it.instant >= change })
        assertTrue(expected.filterNot(::isSeries).all { it.teamMode == TeamMode.GUILD && it.arenaId == "plain" })
        assertEquals(Instant.parse("2026-12-18T10:00:00Z"), rows("2026-12-18").first().instant)
        assertEquals(listOf(change, change.plusSeconds(360), change.plusSeconds(720), change.plusSeconds(1080)),
            api.blitzRounds(BlitzRound.parse(rows("2026-12-18")[1].id)!!).map { it.instant })
        assertEquals(Instant.parse("2026-12-21T10:00:00Z"), expected.last().instant)
        assertFalse(isSeries(expected.last()))
        assertEquals(expected.take(18), api.previewUpcoming(base, loaded, 18))
    }

    @Test fun subsequentFullWeekHasTwelveNormalSlotsAndNineBlitzSeries() {
        val monday = LocalDate.parse("2026-12-21")
        val week = (0L..6L).flatMap { WeeklyCalendar.occurrences(base, monday.plusDays(it)) }.filter(::opener)
        assertEquals(12, week.count { !isSeries(it) })
        assertEquals(9, week.count(::isSeries))
        assertEquals(Instant.parse("2026-12-25T10:00:00Z"), week.first(::isSeries).instant)
        assertTrue(week.zipWithNext().all { (a,b) -> Duration.between(a.instant, b.instant).toHours() == 8L })
    }

    @Test fun dstWallHoursStayFixedAndAmbiguousHourNeverDuplicates() {
        for ((date,hours) in listOf("2027-03-14" to 7L, "2027-11-07" to 9L)) {
            val day = LocalDate.parse(date)
            val before = WeeklyCalendar.occurrences(base, day.minusDays(1)).last(::opener)
            val today = rows(date).filter(::opener)
            assertEquals(listOf(5,13,21), today.map { it.instant.atZone(zone).hour })
            assertEquals(hours, Duration.between(before.instant, today.first().instant).toHours())
            assertTrue(today.all(::isSeries))
        }
        val extra = base.copy(schedule = base.schedule.copy(weekly = weekly.copy(times = listOf(1,2,5,13,21).map { LocalTime.of(it, 0) })))
        assertEquals(listOf(1,5,13,21), rows("2027-03-14", extra).filter(::opener).map { it.instant.atZone(zone).hour })
        assertEquals(listOf(1,2,5,13,21), rows("2027-11-07", extra).filter(::opener).map { it.instant.atZone(zone).hour })
    }

    @Test fun emptyUnknownDisabledOrMovingRosterNeverFallsBack() {
        for (ids in listOf(emptyList(), listOf("hidden"), listOf("missing"))) {
            val cfg = base.copy(schedule = base.schedule.copy(weekly = weekly.copy(normalArenas = ids), blitz = blitz.copy(arenas = ids)))
            assertTrue(rows("2026-12-18", cfg).isEmpty())
        }
        val disabled = base.copy(arenas = base.arenas.mapValues { it.value.copy(enabled = false) })
        assertTrue(rows("2026-12-18", disabled).isEmpty())
        assertTrue(rows("2026-12-18", base.copy(schedule = base.schedule.copy(enabled = false))).isEmpty())
    }

    @Test fun cutoverWarningCatchupAndReplayFenceOldWorldWaitAndPendingClaim() {
        val store = InMemoryScheduleStateStore().apply {
            setLastEvaluation(change.minusSeconds(601))
            claim("start:legacy:normal", change, "plain", TeamMode.GUILD)
            claim("wait-world:arena:old", change, "hidden", TeamMode.GUILD)
        }
        val koth = mockk<KothService>(relaxed = true) { every { queueStart(any(), any(), any(), any(), any()) } returns true }
        val warned = mutableListOf<String>()
        val fire = service(change, store, koth, warned)
        for (delta in listOf(-600L,-300L,0L,0L,5L)) fire.tickAt(change.plusSeconds(delta))
        service(change.plusSeconds(20), store, koth, warned).tick()
        assertEquals(listOf("discord:fast","fast"), warned)
        verify(exactly = 1) { koth.queueStart(any(), EventKind.SCHEDULED, change, TeamMode.SOLO, match { it.startsWith("weekly:blitz:") }) }
        verify(exactly = 1) { koth.queueStart(any(), any(), any(), any(), any()) }
    }

    @Test fun lateTickDuringRoundTwoSkipsFirstRoundEvenAcrossRestart() {
        val store = InMemoryScheduleStateStore().apply { setLastEvaluation(change.minusSeconds(1)) }
        val koth = mockk<KothService>(relaxed = true) { every { queueStart(any(), any(), any(), any(), any()) } returns true }
        repeat(2) { service(change.plusSeconds(370),store,koth).tick() }
        verify(exactly = 1) { koth.queueStart(any(), any(), change.plusSeconds(360), any(), any()) }
        verify(exactly = 1) { koth.queueStart(any(), any(), any(), any(), any()) }
    }

    @Test fun validPendingNormalAtFiveAmSurvivesOptInAndSuppressesNewAliasEvenAfterRestart() {
        val morning = change.minusSeconds(8 * 3600L)
        val oldId = "arena:plain:2:2026-12-18:05:00:${morning.toEpochMilli()}"
        val store = InMemoryScheduleStateStore().apply {
            setLastEvaluation(morning.minusSeconds(1))
            claim("start:$oldId", morning, "plain", TeamMode.GUILD)
        }
        val koth = mockk<KothService>(relaxed = true) { every { queueStart(any(), any(), any(), any(), any()) } returns true }
        repeat(2) {
            store.setLastEvaluation(morning.minusSeconds(1))
            service(morning.plusSeconds(15), store, koth).tick()
        }
        verify(exactly = 1) { koth.queueStart(any(), EventKind.SCHEDULED, morning, TeamMode.GUILD, oldId) }
        verify(exactly = 1) { koth.queueStart(any(), any(), any(), any(), any()) }
    }

    @Test fun everyRoundUsesItsOwnOptedInIdWorldAndCaptureBlock() {
        val venues = listOf("blue","green","red","gold")
        val worlds = listOf("overworld","overworld","west","west")
        val actual = venues.mapIndexed { i, id ->
            val x = (i % 2) * 100 + 0.5
            id to KothArena(id = id, family = "score", durationSeconds = 900, captureSeconds = 90,
                zone = CaptureZone(id, worlds[i], Location(null, x - 5, 75.0, -21.5), Location(null, x + 5, 85.0, -11.5)))
        }.toMap()
        val planned = venues.mapIndexed { i,id -> id to ArenaConfig(world = worlds[i], family = "score",
            center = PositionConfig((i % 2) * 100 + 0.5, 80.0, -16.5)) }.toMap()
        val cfg = base.copy(schedule = base.schedule.copy(blitz = blitz.copy(arenas = venues)), arenas = base.arenas + planned)
        val mock = mockk<KothService>(relaxed = true) { every { queueStart(any(), any(), any(), any(), any()) } returns true }
        val state = InMemoryScheduleStateStore().apply { setLastEvaluation(change.minusSeconds(1)) }
        val schedule = service(change, state, mock, cfg = cfg, candidates = { actual })
        val series = schedule.nextBlitz()
        assertEquals(4, series.size)
        assertEquals(venues.toSet(), series.map { it.arenaId }.toSet())
        val lines = series.map { occurrence ->
            val arena = actual.getValue(occurrence.arenaId)
            val serialized = PlainTextComponentSerializer.plainText()
            val announcement = serialized.serialize(nextBlitzVenue(arena.id, arena, cfg))
            val i = venues.indexOf(arena.id)
            assertTrue(announcement.endsWith("(${worlds[i]}: ${(i%2)*100}, 80, -17)"), announcement)
            assertEquals(announcement, serialized.serialize(nextBlitzVenue(arena.id, null, cfg)))
            schedule.tickAt(occurrence.instant)
            verify(exactly = 1) { mock.queueStart(arena, EventKind.SCHEDULED, occurrence.instant, occurrence.teamMode, occurrence.id) }
            announcement.substringAfter("(")
        }
        assertEquals(4,lines.toSet().size)
        assertFalse(PlainTextComponentSerializer.plainText().serialize(nextBlitzVenue("blue",actual["blue"],
            cfg.copy(schedule = cfg.schedule.copy(weekly = null)))).contains("overworld"))
    }

    @Test fun lateWorldDuringBreakCannotStartExpiredRound() {
        val store = InMemoryScheduleStateStore().apply { setLastEvaluation(change.minusSeconds(1)) }
        val koth = mockk<KothService>(relaxed = true) { every { queueStart(any(), any(), any(), any(), any()) } returns true }
        service(change, store, koth, candidates = { emptyMap() }).tick()
        assertEquals(1, store.pendingClaims("wait-world:").size)
        service(change.plusSeconds(301), store, koth).onArenasLoaded(setOf("fast"))
        assertTrue(store.pendingClaims("wait-world:").isEmpty())
        verify(exactly = 0) { koth.queueStart(any(), any(), any(), any(), any()) }
    }
}
