package net.badgersmc.ek.infrastructure.persistence

import io.mockk.mockk
import net.badgersmc.ek.application.*
import net.badgersmc.ek.config.*
import net.badgersmc.ek.domain.*
import net.badgersmc.ek.infrastructure.bukkit.TextWidth
import net.badgersmc.ek.infrastructure.i18n.pioneerAnnouncement
import net.badgersmc.ek.infrastructure.i18n.pioneerLine
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.sql.SQLException
import java.time.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BlitzPioneerLedgerTest {
    @TempDir lateinit var dir: File
    private val ds by lazy { SQLiteDataSource().apply { url = "jdbc:sqlite:" + dir.resolve("koth.db") } }
    private val protection by lazy { SqlRewardProtectionStore(ds).also { it.init() } }
    private val stats by lazy { SqlStatsRepository(ds).also { it.init(); protection.init() } }
    private val ledger get() = stats.blitzPioneer
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.parse("2026-12-18")
    private val launch = Instant.parse("2026-12-18T18:00:00Z")
    private val guild = TeamMode.GUILD
    private val solo = TeamMode.SOLO
    private val names = listOf("Evergreen", "Vale", "Cedar")
    private val ids = names.map { UUID.randomUUID() }
    private val area = mockk<CaptureZone>(relaxed = true)
    private val base = EnthusiaKothConfig(
        matchResolution = true, rewardProtection = RewardProtectionConfig(enabled = true),
        schedule = ScheduleConfig(true, zone, blitz = BlitzConfig(true, days = setOf(DayOfWeek.FRIDAY),
            arenas = listOf("koth2")), weekly = WeeklySchedule(launch.minusSeconds(86400), launch,
            listOf(5, 13, 21).map { LocalTime.of(it, 0) }, listOf("koth2"), pioneerMode = guild)),
        arenas = mapOf("koth2" to ArenaConfig(family = "conquest"), "oak" to ArenaConfig(family = "score"),
            "vale" to ArenaConfig(family = "capture", center = PositionConfig(x = 40.0))),
    )
    private val rotating = base.copy(schedule = base.schedule.copy(
        weekly = base.schedule.weekly!!.copy(pioneerMode = solo),
        blitz = base.schedule.blitz.copy(arenas = listOf("oak","vale"))))
    private fun event(n: Int, cfg: EnthusiaKothConfig = base, slot: Int = 0): KothEvent {
        val row = WeeklyCalendar.occurrences(cfg, day).filter { BlitzRound.parse(it.id) != null }[4 * slot + n - 1]
        val a = cfg.arenas.getValue(row.arenaId)
        val rule = BlitzRound.parse(row.id)?.rule(cfg.schedule.weekly)
        val arena = KothArena(row.arenaId, a.family, area, durationSeconds = 300,
            captureSeconds = 60, ignoreFactions = a.ignoreFactions)
        return KothEvent(UUID.randomUUID(), rule?.let { BlitzRound.objective(arena, it) } ?: arena,
            row.instant, row.instant.plusSeconds(300), EventState.ACTIVE,
            teamMode = row.teamMode, source = EventKind.SCHEDULED, occurrenceId = row.id).also {
            it.blitzRule = rule
            it.presenceScoring = rule?.presence == true
        }
    }
    private fun official(n: Int, cfg: EnthusiaKothConfig = base, slot: Int = 0) =
        checkNotNull(OfficialBlitzRound.from(cfg, event(n, cfg, slot), ScheduleClaimStatus.COMMITTED))
    private fun prepare(r: OfficialBlitzRound, side: Int, scorers: Set<UUID> = emptySet()): ServerFirst {
        assertTrue(ledger.open(r))
        val result = ServerFirst(r.eventId, TeamId(r.slot.teamMode, ids[side]), r.slot.arenaId, r.ends, names[side])
        val target = TeamId(r.slot.teamMode, UUID.randomUUID()).storageKey()
        assertTrue(protection.reserve(r.eventId, r.slot.arenaId, setOf(result.winner.storageKey()), setOf(target),
            r.ends, base.rewardProtection, "isolated"))
        if (scorers.isEmpty()) stats.recordWin(r.eventId, result.winner.storageKey(), r.slot.arenaId, r.ends)
        else assertFalse(stats.recordRecognition(result, false, scorers))
        return result
    }
    private fun play(n: Int, side: Int, cfg: EnthusiaKothConfig = base, slot: Int = 0): BlitzPioneer? {
        val r = official(n, cfg, slot)
        return ledger.finish(r, prepare(r,side))
    }
    private fun arm() = assertTrue(ledger.arm(launch,launch.minusSeconds(60)))
    private fun restart() = BlitzPioneerLedger(ds).also { it.init() }
    private fun sql(q: String) = ds.connection.use { it.createStatement().use { s -> s.execute(q) } }

    @Test fun explicitUniformPioneerSeriesCanAwardButMixedModesOrObjectivesCannot() {
        fun profile(rules: List<BlitzRule>) = base.copy(schedule = base.schedule.copy(weekly =
            base.schedule.weekly!!.copy(blitzRotationFrom = day, blitzRotation = mapOf(day.dayOfWeek to rules))))
        val mixed = listOf(BlitzRule.GUILD_CONTROL, BlitzRule.SOLO_HOLD, BlitzRule.GUILD_PRESENCE, BlitzRule.SOLO_PRESENCE)
        for (rules in listOf(mixed, listOf(BlitzRule.GUILD_CONTROL, BlitzRule.GUILD_PRESENCE,
                BlitzRule.GUILD_CONTROL, BlitzRule.GUILD_PRESENCE))) {
            val cfg = profile(rules)
            assertNull(OfficialBlitzRound.from(cfg, event(1, cfg), ScheduleClaimStatus.COMMITTED))
        }
        val cfg = profile(List(4) { BlitzRule.GUILD_CONTROL })
        assertNotEquals(official(1, base).plan, official(1, cfg).plan)
        assertEquals(official(1, cfg).plan, official(4, cfg).plan)
        arm()
        repeat(3) { assertNull(play(it + 1, it % 2, cfg)) }
        assertNotNull(play(4, 0, cfg))
    }

    @Test fun advancementFollowsTheEntireSeriesNotTheLastRoundOrWholeGuild() {
        arm()
        val players = List(4) { UUID.randomUUID() }
        listOf(0,1,0,2).forEachIndexed { index, side ->
            val r = official(index + 1)
            val result = prepare(r, side, setOf(players[index]))
            assertNull(stats.advancementHonors().blitzPioneer)
            ledger.finish(r, result)
            if (index < 3) assertNull(stats.advancementHonors().blitzPioneer)
        }
        val expected = KothHonors(blitzPioneer = setOf(players[0],players[2]))
        assertEquals(expected, stats.advancementHonors())
        assertEquals(expected, SqlStatsRepository(ds).apply { init() }.advancementHonors())
        assertEquals(4, stats.allWins().values.sum())
    }

    @Test fun soloBlitzAdvancementBelongsToTheSingleChampion() {
        arm()
        assertNull(play(1,0,rotating)); assertNull(play(2,1,rotating)); assertNull(play(3,0,rotating))
        assertNull(stats.advancementHonors().blitzPioneer)
        assertNotNull(play(4,1,rotating))
        assertEquals(KothHonors(blitzPioneer = setOf(ids[1])), stats.advancementHonors())
        assertEquals(stats.advancementHonors(), SqlStatsRepository(ds).apply { init() }.advancementHonors())
    }

    @Test fun oneWinterFellRosterOneGlobalTitleAndOrdinaryWinsOnly() {
        arm()
        assertNull(play(1,0)); assertNull(play(2,1)); assertNull(play(3,0))
        assertNull(restart().title)
        val r = official(4)
        val final = prepare(r,2)
        val won = checkNotNull(restart().finish(r,final))
        assertEquals(ids[0], won.champion.winner.id)
        assertNotEquals(final.eventId, won.champion.eventId)
        assertEquals(final.eventId, won.finalEvent)
        assertFalse(won.tieBroken)
        assertEquals(2, won.wins)
        assertEquals(won, restart().title)
        assertNull(restart().finish(r,final))
        assertFalse(restart().open(official(1,rotating,1)))
        assertEquals(4, stats.allWins().values.sum())
        assertNull(stats.serverFirst(guild))
        val plain = PlainTextComponentSerializer.plainText()
        assertTrue(plain.serialize(won.pioneerAnnouncement()).contains("Evergreen"))
        assertEquals("Blitz Pioneer  |  Renamed",plain.serialize(won.pioneerLine("Renamed",zone)))
        assertTrue(TextWidth.of(won.pioneerLine("W".repeat(64),zone)) <= 232)
    }

    @Test fun rotatingSoloSeriesWithTieAwardsLatestWinExactlyOnceAcrossTwoWriters() {
        arm()
        val other = restart()
        assertEquals(2, (1..4).map { official(it,rotating).slot.arenaId }.distinct().size)
        assertNull(play(1,0,rotating)); assertNull(play(2,1,rotating)); assertNull(play(3,0,rotating))
        val r = official(4,rotating)
        val result = prepare(r,1)
        val barrier = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val finishes = listOf(ledger,other).map { writer ->
                pool.submit<BlitzPioneer?> { barrier.await(); writer.finish(r,result) }
            }
            barrier.countDown()
            val title = finishes.mapNotNull { it.get(10,TimeUnit.SECONDS) }.single()
            assertEquals(TeamId(solo,ids[1]),title.champion.winner)
            assertTrue(title.tieBroken)
            assertEquals(title,restart().title)
        } finally { pool.shutdownNow() }
    }

    @Test fun tiedLeadersExcludeLastPlaceFinisherAndMixedIdentities() {
        val rows = listOf(0,1,0,1,2).mapIndexed { index, side ->
            ServerFirst(UUID.randomUUID(),TeamId(guild,ids[side]),"arena",launch.plusSeconds(index.toLong()),names[side])
        }
        assertEquals(rows[3],BlitzPioneer.decide(rows).champion)
        val mixed = rows.dropLast(1) + rows.last().copy(winner = TeamId(solo,ids[0]))
        assertThrows(IllegalArgumentException::class.java) { BlitzPioneer.decide(mixed) }
        assertThrows(IllegalArgumentException::class.java) { BlitzPioneer.decide(rows.take(1)) }
        assertThrows(IllegalArgumentException::class.java) { BlitzPioneer.decide(rows + rows[0]) }
    }

    @Test fun staleOutOfOrderAndSkippedRoundsCannotBackfillButNextFullSeriesCanEarn() {
        arm()
        assertNull(play(1,0)); assertNull(play(3,1)); assertNull(play(4,0))
        assertFalse(ledger.open(official(2)))
        assertFalse(ledger.open(official(4)))
        assertNull(restart().title)
        for (n in 1..3) assertNull(play(n,1,slot = 1))
        assertEquals(ids[1],play(4,0,slot = 1)?.champion?.winner?.id)
    }

    @Test fun changingRulesOrModesDuringASeriesCannotSpliceTwoPlans() {
        arm()
        assertNull(play(1,0)); assertNull(play(2,1))
        val different = base.copy(fairness = base.fairness.copy(minimumParticipatingTeams = 2))
        assertNull(play(3,1,different)); assertNull(play(4,1))
        assertNull(play(1,0,rotating,1)); assertNull(play(2,0,base,1))
        assertNull(play(3,1,rotating,1)); assertNull(play(4,1,rotating,1))
        assertNull(restart().title)
    }

    @Test fun changedCaptureFloorCannotCombineRankedRoundsIntoOneTitle() {
        arm()
        fun withFloor(rows: List<String>) = base.copy(arenas = base.arenas + ("koth2" to
            base.arenas.getValue("koth2").copy(center = PositionConfig(.5, 80.0, .5), captureFootprint = rows)))
        val cross = withFloor(listOf(".#.", "###", ".#."))
        val solid = withFloor(listOf("###", "###", "###"))
        assertNull(play(1, 0, cross)); assertNull(play(2, 0, cross))
        assertNull(play(3, 0, solid)); assertNull(play(4, 0, cross))
        assertNull(restart().title)
    }

    @Test fun noPracticeNoForgedIdNoUnprotectedOrUncommittedStart() {
        val e = event(1)
        fun checkNo(candidate: KothEvent = e, cfg: EnthusiaKothConfig = base, claim: ScheduleClaimStatus? = ScheduleClaimStatus.COMMITTED) =
            assertNull(OfficialBlitzRound.from(cfg,candidate,claim))
        checkNo(e.copy(source = EventKind.ADMIN)); checkNo(e.copy(source = EventKind.PRIVATE_TEST))
        checkNo(e.copy(isPrivateTest = true)); checkNo(e.copy(state = EventState.CANCELLED))
        checkNo(e.copy(teamMode = solo)); checkNo(e.copy(occurrenceId = e.occurrenceId!!.removePrefix("weekly:")))
        checkNo(e.copy(occurrenceId = e.occurrenceId + "1")); checkNo(e.copy(startsAt = e.endsAt))
        checkNo(e.copy(arena = e.arena.copy(id = "fake")))
        checkNo(cfg = base.copy(matchResolution = false))
        checkNo(cfg = base.copy(rewardProtection = RewardProtectionConfig(enabled = false)))
        checkNo(cfg = base.copy(rewardProtection = RewardProtectionConfig(enabled = true,requireOpposition = false)))
        checkNo(cfg = base.copy(schedule = base.schedule.copy(weekly = base.schedule.weekly!!.copy(pioneerMode = null))))
        checkNo(claim = null); checkNo(claim = ScheduleClaimStatus.PENDING)
    }

    @Test fun unrankedOrCancelledRoundsInvalidateOnlyThatSeries() {
        arm()
        assertNull(play(1,0))
        val r = official(2)
        assertTrue(ledger.open(r))
        protection.reject(r.eventId,r.slot.arenaId,r.ends,"REPEATED_OPPONENT")
        assertTrue(ledger.cancel(r.eventId))
        assertFalse(ledger.cancel(r.eventId))
        assertNull(play(3,0)); assertNull(play(4,0))
        assertNull(restart().title)
        for (n in 1..3) assertNull(play(n,0,slot = 1))
        assertNotNull(play(4,0,slot = 1))
    }

    @Test fun noLateArmOrResetAndNoPromotionOfPlainHistory() {
        assertFalse(ledger.arm(launch,launch))
        assertFalse(ledger.arm(launch,launch.plusSeconds(5)))
        assertFalse(ledger.open(official(1)))
        arm()
        assertFalse(ledger.arm(launch.plusSeconds(3600),launch.plusSeconds(60)))
        val r = official(1)
        assertTrue(ledger.open(r))
        val result = ServerFirst(r.eventId,TeamId(guild,ids[0]),r.slot.arenaId,r.ends,names[0])
        stats.recordWin(r.eventId,result.winner.storageKey(),result.arenaId,result.wonAt)
        assertThrows(IllegalStateException::class.java) { ledger.finish(r,result) }
        assertFalse(ledger.cancel(r.eventId))
        assertFalse(restart().open(official(1,slot = 1)))
        assertEquals(1,stats.totalWins(result.winner.storageKey()))
    }

    @Test fun interruptedClaimCannotPromoteLaterSeriesOrRollbackOrdinaryPrizes() {
        arm()
        for (n in 1..3) assertNull(play(n,0))
        val r = official(4)
        val final = prepare(r,1)
        sql("CREATE TRIGGER fail_pioneer BEFORE UPDATE ON koth_blitz_pioneer BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        assertThrows(SQLException::class.java) { ledger.finish(r,final) }
        assertNull(restart().title)
        assertEquals(4,stats.allWins().values.sum())
        assertFalse(restart().open(official(1,slot = 1)))
        sql("DROP TRIGGER fail_pioneer")
        assertNotNull(restart().finish(r,final))
        assertNull(restart().finish(r,final))
    }

    @Test fun missingEarlierEvidenceAtTheBellHoldsTheClaimRatherThanSkippingTheWinner() {
        arm()
        for (n in 1..3) assertNull(play(n,0))
        val r = official(4)
        val final = prepare(r,1)
        sql("DELETE FROM koth_reward_opponents WHERE event_id IN (SELECT event_id FROM koth_blitz_rounds WHERE ordinal=2)")
        assertThrows(IllegalStateException::class.java) { ledger.finish(r,final) }
        assertFalse(restart().open(official(1,slot = 1)))
        assertNull(restart().title)
        assertEquals(4,stats.allWins().values.sum())
    }

    @Test fun committedClaimMustRetainTheWholeImmutableBindingAfterRestart() {
        val r = official(1).slot
        val key = "start:${r.id}"
        fun file() = FileOperationalStateStore(dir.resolve("schedule"),dir.resolve("queue"),{ msg,e -> throw AssertionError(msg,e) })
        val state = file()
        assertTrue(state.claim(key,r.instant,r.arenaId,r.teamMode))
        assertFalse(state.officialStart(r))
        assertTrue(state.commit(key))
        val restored = file()
        assertTrue(restored.officialStart(r))
        assertFalse(restored.officialStart(r.copy(teamMode = solo)))
        assertFalse(restored.officialStart(r.copy(instant = r.instant.plusSeconds(1))))
        assertFalse(restored.officialStart(r.copy(arenaId = "other")))
        val legacy = InMemoryScheduleStateStore()
        assertTrue(legacy.claim(key,r.instant))
        assertTrue(legacy.commit(key))
        assertFalse(legacy.officialStart(r))
    }
}
