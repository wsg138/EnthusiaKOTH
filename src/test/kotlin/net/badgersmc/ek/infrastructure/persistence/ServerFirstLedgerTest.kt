package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.ProtectedMatch
import net.badgersmc.ek.application.ProtectionRoster
import net.badgersmc.ek.application.RewardProtectionConfig
import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ServerFirstLedgerTest {
    @TempDir lateinit var directory: File
    private val data by lazy { SQLiteDataSource().apply { url = "jdbc:sqlite:" + directory.resolve("history.db") } }
    private fun stats() = SqlStatsRepository(data).apply { init() }
    private fun candidate(mode: TeamMode) = ServerFirst(
        UUID.randomUUID(), TeamId(mode, UUID.randomUUID()), "koth2", Instant.parse("2026-12-12T20:15:00Z"),
        if (mode == TeamMode.GUILD) "Evergreen" else "Vale",
    )

    private fun sql(statement: String) = data.connection.use { it.createStatement().use { s -> s.execute(statement) } }

    @Test fun strictContributorEvidenceSurvivesRestartWithoutRosterOrRewardReplay() {
        val repo = stats()
        val guild = candidate(TeamMode.GUILD)
        val solo = candidate(TeamMode.SOLO)
        val protection = SqlRewardProtectionStore(data).apply { init() }
        val cfg = RewardProtectionConfig(enabled = true)
        assertTrue(protection.reserve(guild.eventId, guild.arenaId, setOf(guild.winner.storageKey()),
            setOf("guild:" + UUID.randomUUID()), guild.wonAt, cfg, "isolated"))
        val members = List(5) { UUID.randomUUID() }
        val ally = UUID.randomUUID()
        val roster = ProtectionRoster(mapOf(guild.winner.id to setOf(ally)),
            members.associateWith { if (it == members[3]) setOf(ally) else setOf(guild.winner.id) })
        val match = ProtectedMatch(cfg, TeamMode.GUILD, roster)
        match.invalidPlayers += members[1]
        match.ineligibleAccounts += members[2]
        // #3 is an ally, #4 never scored. Neither should get personal credit.
        val eligible = match.honorContributors(guild.winner, members.take(4).toSet() + UUID.randomUUID())
        assertEquals(setOf(members[0]), eligible)
        assertTrue(match.honorContributors(solo.winner, members.toSet()).isEmpty())
        assertTrue(ProtectedMatch(cfg, TeamMode.GUILD, null).honorContributors(guild.winner, members.toSet()).isEmpty())
        assertEquals(KothHonors(), repo.advancementHonors())
        assertTrue(repo.recordRecognition(guild, true, eligible))
        assertFalse(repo.recordRecognition(guild, true, setOf(members[4])))
        assertTrue(repo.recordCandidate(solo))
        val expected = KothHonors(eligible, solo.winner.id)
        assertEquals(expected, repo.advancementHonors())
        val fresh = stats()
        assertEquals(expected, fresh.advancementHonors())
        assertFalse(fresh.recordRecognition(guild, true, setOf(members[4])))
        assertEquals(expected, stats().advancementHonors())
        assertEquals(2, fresh.allWins().values.sum())
    }

    @Test fun blockedLifetimeSlotDoesNotCausePermanentScorerTracking() {
        val guild = candidate(TeamMode.GUILD)
        val repo = stats()
        sql("INSERT INTO koth_totals VALUES('guild:legacy', 1)")
        SqlRewardProtectionStore(data).apply { init() }.reserve(guild.eventId, guild.arenaId,
            setOf(guild.winner.storageKey()), setOf("guild:other"), guild.wonAt, RewardProtectionConfig(), "protected")
        assertFalse(repo.recordRecognition(guild, true, setOf(UUID.randomUUID())))
        assertNull(repo.advancementHonors().firstStandard)
        data.connection.use { c -> c.createStatement().use { s ->
            s.executeQuery("SELECT count(*) FROM koth_honor_contributors").use { rs ->
                assertTrue(rs.next()); assertEquals(0, rs.getInt(1))
            }
        } }
    }

    @Test fun failedContributorWriteDoesNotCancelWinnerOrReplayOptionalProof() {
        val guild = candidate(TeamMode.GUILD)
        val repo = stats()
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        SqlRewardProtectionStore(data).apply { init() }.reserve(guild.eventId, guild.arenaId,
            setOf(guild.winner.storageKey()), setOf("guild:other"), guild.wonAt, RewardProtectionConfig(), "protected")
        sql("CREATE TRIGGER fail_roster BEFORE INSERT ON koth_honor_contributors WHEN NEW.player_id='$second' " +
            "BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        assertTrue(repo.recordRecognition(guild, true, linkedSetOf(first, second)))
        assertEquals(1, repo.totalWins(guild.winner.storageKey()))
        assertEquals(emptySet<UUID>(), repo.advancementHonors().firstStandard)
        sql("DROP TRIGGER fail_roster")
        assertFalse(repo.recordRecognition(guild, true, setOf(first, second)))
        val restart = stats()
        assertEquals(1, restart.totalWins(guild.winner.storageKey()))
        assertEquals(guild, restart.serverFirst(TeamMode.GUILD))
        assertEquals(emptySet<UUID>(), restart.advancementHonors().firstStandard)
    }

    @Test fun historicalGuildTitleCannotBeBackfilledFromTodaysMembers() {
        val old = candidate(TeamMode.GUILD)
        assertTrue(stats().recordCandidate(old))
        val reopened = stats()
        assertFalse(reopened.recordRecognition(old, true, setOf(UUID.randomUUID())))
        assertEquals(KothHonors(firstStandard = emptySet()), reopened.advancementHonors())
        assertEquals(old, reopened.serverFirst(TeamMode.GUILD))
    }

    @Test fun missingIndependentEvidencePreservesWinButGivesNoPersonalAward() {
        val guild = candidate(TeamMode.GUILD)
        val repo = stats()
        SqlRewardProtectionStore(data).apply { init() }.reject(guild.eventId, guild.arenaId, guild.wonAt, "rejected")
        assertTrue(repo.recordRecognition(guild, true, setOf(UUID.randomUUID())))
        assertEquals(emptySet<UUID>(), repo.advancementHonors().firstStandard)
        assertEquals(1, repo.totalWins(guild.winner.storageKey()))
    }

    @Test fun `independent slots survive restart replay and arena changes`() {
        val original = stats()
        val guild = candidate(TeamMode.GUILD)
        val solo = candidate(TeamMode.SOLO).copy(winner = guild.winner.copy(mode = TeamMode.SOLO))
        assertTrue(original.recordCandidate(guild))
        assertFalse(original.recordCandidate(guild))
        assertFalse(original.recordCandidate(solo.copy(eventId = guild.eventId)))
        assertTrue(original.recordCandidate(solo))
        val restarted = stats()
        assertEquals(guild, restarted.serverFirst(TeamMode.GUILD))
        assertEquals(solo, restarted.serverFirst(TeamMode.SOLO))
        assertFalse(restarted.recordCandidate(guild))
        val next = candidate(TeamMode.GUILD).copy(arenaId = "other", wonAt = Instant.EPOCH)
        assertFalse(restarted.recordCandidate(next))
        assertEquals(1, restarted.totalWins(guild.winner.storageKey()))
        assertEquals(1, restarted.totalWins(solo.winner.storageKey()))
        assertEquals(1, restarted.totalWins(next.winner.storageKey()))
        assertEquals(guild, stats().serverFirst(TeamMode.GUILD))
    }

    @Test fun `two writers with identical completion times create one announceable guild win`() {
        val connections = listOf(stats(), stats())
        val candidates = listOf(candidate(TeamMode.GUILD), candidate(TeamMode.GUILD))
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val tasks = connections.mapIndexed { index, repo ->
                pool.submit<Boolean> { go.await(); repo.recordCandidate(candidates[index]) }
            }
            go.countDown()
            val receipts = tasks.map { it.get(10, TimeUnit.SECONDS) }
            val after = stats()
            assertEquals(1, receipts.count { it })
            assertEquals(candidates[receipts.indexOf(true)], after.serverFirst(TeamMode.GUILD))
            assertEquals(2, after.allWins().values.sum())
        } finally { pool.shutdownNow() }
    }

    @Test fun `pre-feature history blocks only its mode and is never backfilled`() {
        val repo = stats()
        val old = candidate(TeamMode.SOLO)
        repo.recordWin(old.eventId, old.winner.storageKey(), old.arenaId, old.wonAt)
        val next = stats()
        assertNull(next.serverFirst(TeamMode.SOLO))
        assertFalse(next.recordCandidate(old))
        assertFalse(next.recordCandidate(candidate(TeamMode.SOLO)))
        assertNull(stats().serverFirst(TeamMode.SOLO))
        assertTrue(next.recordCandidate(candidate(TeamMode.GUILD)))
    }

    @Test fun `an undated legacy guild total blocks future firsts in that mode`() {
        val repo = stats()
        sql("INSERT INTO koth_totals VALUES('guild:legacy', 1)")
        assertFalse(repo.recordCandidate(candidate(TeamMode.GUILD)))
        assertTrue(repo.recordCandidate(candidate(TeamMode.SOLO)))
        assertNull(stats().serverFirst(TeamMode.GUILD))
    }

    @Test fun `ambiguous legacy import suppresses recognition without losing the ordinary win`() {
        val file = directory.resolve("stats.yml").apply { writeText("guilds:\n  bad-id:\n    all: 7\n") }
        val repo = SqlStatsRepository(data, legacyStatsFile = file).apply { init() }
        val guild = candidate(TeamMode.GUILD)
        assertFalse(repo.recordCandidate(guild))
        assertEquals(1, repo.totalWins(guild.winner.storageKey()))
        assertFalse(SqlStatsRepository(data, legacyStatsFile = file).apply { init() }.recordCandidate(candidate(TeamMode.SOLO)))
    }

    @Test fun `counter rollback also reverts recognition and replay cannot duplicate`() {
        val repo = stats()
        val guild = candidate(TeamMode.GUILD)
        sql("CREATE TRIGGER fail_total BEFORE INSERT ON koth_totals BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        assertThrows(SQLException::class.java) { repo.recordCandidate(guild) }
        assertNull(repo.serverFirst(TeamMode.GUILD))
        assertNull(stats().serverFirst(TeamMode.GUILD))
        sql("DROP TRIGGER fail_total")
        assertTrue(repo.recordCandidate(guild))
        assertFalse(stats().recordCandidate(guild))
        assertEquals(1, stats().totalWins(guild.winner.storageKey()))
    }
}
