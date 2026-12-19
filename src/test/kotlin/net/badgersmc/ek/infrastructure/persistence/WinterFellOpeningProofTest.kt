package net.badgersmc.ek.infrastructure.persistence

import io.mockk.mockk
import net.badgersmc.ek.application.RewardProtectionConfig
import net.badgersmc.ek.domain.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.time.Instant
import java.util.UUID

class WinterFellOpeningProofTest {
    @TempDir lateinit var dir: File
    private val ds by lazy { SQLiteDataSource().apply { url = "jdbc:sqlite:" + dir.resolve("opener.db") } }
    private val audit by lazy { SqlRewardProtectionStore(ds).apply { init() } }
    private val journal by lazy { SqlLegacyRewardJournal(ds).apply { init() } }
    private val stats by lazy { SqlStatsRepository(ds).apply { init() } }
    private val start = Instant.parse("2026-12-12T20:00:00Z")
    private val arena = KothArena("koth2", "conquest", mockk(), durationSeconds = 900, captureSeconds = 120)
    private val guild = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private fun event(shift: Long = 0) = KothEvent(UUID.randomUUID(), arena, start.plusSeconds(shift),
        start.plusSeconds(shift + 900), teamMode = TeamMode.GUILD, source = EventKind.ADMIN, state = EventState.COMPLETED)
    private fun reserve(e: KothEvent, team: TeamId = guild, audited: Boolean = false, seal: Boolean = true): Boolean {
        val protection = audit
        if (!journal.begin(e.id, e.arena.id, team.storageKey(), e.endsAt)) return false
        if (audited) assertTrue(protection.reserve(e.id, e.arena.id, setOf(team.storageKey()),
            setOf("guild:" + UUID.randomUUID()), e.endsAt, RewardProtectionConfig(enabled = true), "ordinary audit"))
        assertTrue(journal.plan(e.id, emptyList()))
        if (seal) stats.sealWinterFellOpening(e, team, audited)
        return true
    }
    private fun win(e: KothEvent, team: TeamId = guild) =
        stats.recordWin(e.id, team.storageKey(), e.arena.id, e.endsAt.plusSeconds(1))

    @Test fun ordinaryOpenerWithProtectionAndFirstsOffNeedsWinAndSurvivesRestart() {
        val e = event(385)
        assertTrue(reserve(e))
        assertNull(stats.winterFellOpeningProof())
        win(e)
        assertNull(stats.serverFirst(TeamMode.GUILD))
        val receipt = checkNotNull(stats.winterFellOpeningProof())
        assertEquals(e.id.toString(), receipt["event"])
        assertEquals(guild.id.toString(), receipt["guild"])
        assertEquals(e.startsAt.toEpochMilli().toString(), receipt["started"])
        assertEquals(e.endsAt.toEpochMilli().toString(), receipt["reserved"])
        assertEquals(e.endsAt.plusSeconds(1).toEpochMilli().toString(), receipt["won"])
        assertFalse(reserve(e))
        win(e, TeamId(TeamMode.GUILD, UUID.randomUUID()))
        assertEquals(receipt, SqlStatsRepository(ds).apply { init() }.winterFellOpeningProof())
        val duplicate = event(520)
        assertTrue(reserve(duplicate))
        win(duplicate)
        assertNull(stats.winterFellOpeningProof())
    }

    @Test fun historyDoesNotBlockTheActualOpenerButNoMatchCanBorrowItsEvidence() {
        val former = ServerFirst(UUID.randomUUID(), guild, "old", start.minusSeconds(86400), "Earlier")
        assertTrue(stats.recordCandidate(former))
        val old = event()
        assertTrue(reserve(old, seal = false))
        win(old)
        assertNull(stats.winterFellOpeningProof())
        val e = event(899)
        assertTrue(reserve(e, audited = true))
        win(e)
        assertEquals(e.id.toString(), stats.winterFellOpeningProof()?.get("event"))
        assertEquals(former.eventId, stats.serverFirst(TeamMode.GUILD)?.eventId)
    }

    @Test fun wrongWinnerAndRejectedResultsCannotPay() {
        val rejected = event()
        assertTrue(reserve(rejected))
        audit.reject(rejected.id, arena.id, rejected.endsAt, "REPEATED_OPPONENT")
        win(rejected)
        assertNull(stats.winterFellOpeningProof())
        val e = event()
        assertTrue(reserve(e))
        win(e, TeamId(TeamMode.GUILD, UUID.randomUUID()))
        assertNull(stats.winterFellOpeningProof())
    }

    @Test fun withheldOrUnverifiedPlannedMatchCannotPretendProtectionWasDisabled() {
        val e = event()
        assertTrue(reserve(e, seal = false))
        win(e)
        stats.sealWinterFellOpening(e, guild, true)
        assertNull(stats.winterFellOpeningProof())
        val held = event(90)
        assertTrue(journal.begin(held.id, arena.id, guild.storageKey(), held.endsAt))
        journal.withhold(held.id)
        win(held)
        assertThrows(IllegalStateException::class.java) { stats.sealWinterFellOpening(held, guild, false) }
        assertNull(stats.winterFellOpeningProof())
    }

    @Test fun onlyPublicManualWinterFellGuildConquestInsideTheOpenerWindowIsMarked() {
        val e = event()
        assertTrue(WinterFellOpeningProof.marker(e, guild, false).isNotEmpty())
        assertEquals("", WinterFellOpeningProof.marker(e, TeamId(TeamMode.SOLO, guild.id), false))
        val bad = listOf(e.copy(state=EventState.ACTIVE), event(-1), event(900), event(86400), e.copy(isPrivateTest=true),
            e.copy(teamMode=TeamMode.SOLO), e.copy(occurrenceId="blitz:1"), e.copy(endsAt=e.endsAt.minusSeconds(1)),
            e.copy(arena=arena.copy(alliesHelp=true)), e.copy(arena=arena.copy(id="another")),
            e.copy(arena=arena.copy(family="capture")), e.copy(arena=arena.copy(ignoreFactions=true))) +
            EventKind.entries.filterNot { it == EventKind.ADMIN }.map { e.copy(source=it) }
        bad.forEach { assertEquals("", WinterFellOpeningProof.marker(it, guild, false)) }
    }
}
