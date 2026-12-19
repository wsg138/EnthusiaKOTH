package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** One immutable lifetime slot per mode, for the whole server using this same stats database. */
internal object ServerFirstLedger {
    fun load(c: Connection): Map<TeamMode, ServerFirst> = c.createStatement().use { s ->
        s.executeUpdate(
            """CREATE TABLE IF NOT EXISTS koth_server_firsts (
                 mode TEXT PRIMARY KEY NOT NULL CHECK(mode IN ('GUILD', 'SOLO')),
                 event_id TEXT UNIQUE NOT NULL REFERENCES koth_win_history(event_id),
                 name_at_win TEXT
               )""",
        )
        s.executeQuery(
            """SELECT f.mode, f.event_id, f.name_at_win, h.entity_key, h.arena, h.won_at
               FROM koth_server_firsts f JOIN koth_win_history h ON f.event_id = h.event_id""",
        ).use { rows ->
            buildMap {
                while (rows.next()) {
                    val mode = TeamMode.valueOf(rows.getString("mode"))
                    val key = rows.getString("entity_key")
                    val winner = TeamId(mode, UUID.fromString(key.substringAfter(':')))
                    check(key == winner.storageKey()) { "KOTH server-first mode/identity mismatch" }
                    put(mode, ServerFirst(UUID.fromString(rows.getString("event_id")), winner, rows.getString("arena"),
                        Instant.ofEpochMilli(rows.getLong("won_at")), rows.getString("name_at_win")))
                }
            }
        }
    }

    /**
     * The caller just inserted history, acquiring SQLite's writer lock. Check all older evidence before
     * incrementing the counters. A late rollout never promotes the next winner or guesses from old totals.
     */
    fun claim(c: Connection, candidate: ServerFirst, migration: LegacyMigrationOutcome): Boolean {
        when (migration) {
            is LegacyMigrationOutcome.Failed -> return false
            is LegacyMigrationOutcome.Success -> if (migration.report.rejected > 0) return false
            is LegacyMigrationOutcome.AlreadyMigrated -> if (migration.report.rejected > 0) return false
            LegacyMigrationOutcome.NotNeeded -> Unit
        }
        val prefix = candidate.winner.mode.name.lowercase() + ":%"
        return c.prepareStatement(
            """INSERT INTO koth_server_firsts(mode, event_id, name_at_win)
               SELECT ?, ?, ?
               WHERE NOT EXISTS (SELECT 1 FROM koth_win_history WHERE entity_key LIKE ? AND event_id <> ?)
                 AND NOT EXISTS (SELECT 1 FROM koth_totals WHERE entity_key LIKE ? AND wins > 0)
                 AND NOT EXISTS (SELECT 1 FROM koth_stats WHERE entity_key LIKE ? AND wins > 0)
                 AND NOT EXISTS (SELECT 1 FROM koth_family_stats WHERE entity_key LIKE ? AND wins > 0)
                 AND NOT EXISTS (SELECT 1 FROM koth_legacy_family_baselines WHERE entity_key LIKE ? AND wins > 0)
                 AND NOT EXISTS (SELECT 1 FROM koth_legacy_arena_offsets WHERE entity_key LIKE ? AND wins > 0)
               ON CONFLICT(mode) DO NOTHING""",
        ).use { s ->
            s.setString(1, candidate.winner.mode.name)
            s.setString(2, candidate.eventId.toString())
            s.setString(3, candidate.nameAtWin)
            s.setString(4, prefix)
            s.setString(5, candidate.eventId.toString())
            for (index in 6..10) s.setString(index, prefix)
            s.executeUpdate() == 1
        }
    }
}
