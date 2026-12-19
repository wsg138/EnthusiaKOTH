package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.BlitzPioneer
import net.badgersmc.ek.application.OfficialBlitzRound
import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * Optional recognition ledger in the existing server database. Registration precedes objective play;
 * settlement follows ordinary win + protection commits so a broken optional ledger cannot undo a prize.
 * An unresolved LIVE row blocks subsequent claims, including across restart, until reconciled.
 */
internal class BlitzPioneerLedger(private val source: DataSource) {
    @Volatile var title: BlitzPioneer? = null
        private set

    fun init() = source.connection.use { c ->
        c.createStatement().use { s ->
            s.executeUpdate(
                """CREATE TABLE IF NOT EXISTS koth_blitz_pioneer (
                    singleton INTEGER PRIMARY KEY CHECK(singleton=1),
                    launch INTEGER NOT NULL, armed INTEGER NOT NULL CHECK(armed < launch),
                    champion_series INTEGER UNIQUE, champion_event TEXT REFERENCES koth_win_history(event_id),
                    CHECK((champion_series IS NULL) = (champion_event IS NULL))
                )""")
            s.executeUpdate(
                """CREATE TABLE IF NOT EXISTS koth_blitz_rounds (
                    event_id TEXT PRIMARY KEY NOT NULL, occurrence TEXT UNIQUE NOT NULL,
                    series INTEGER NOT NULL, ordinal INTEGER NOT NULL, rounds INTEGER NOT NULL,
                    mode TEXT NOT NULL CHECK(mode IN ('SOLO','GUILD')), plan TEXT NOT NULL,
                    slot INTEGER UNIQUE NOT NULL, started INTEGER NOT NULL, arena TEXT NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('LIVE','VOID','RANKED')),
                    entity_key TEXT, won_at INTEGER, name_at_win TEXT,
                    UNIQUE(series, ordinal), CHECK(ordinal BETWEEN 1 AND rounds AND rounds BETWEEN 2 AND 48)
                )""")
            s.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS koth_blitz_one_live ON koth_blitz_rounds(status) WHERE status='LIVE'")
        }
        title = c.createStatement().use { s ->
            s.executeQuery("SELECT champion_series, champion_event FROM koth_blitz_pioneer WHERE champion_series IS NOT NULL").use { r ->
                if (!r.next()) null else {
                    val result = checkNotNull(decide(c, r.getLong(1))) { "Blitz Pioneer evidence missing; reconcile the original series" }
                    check(result.champion.eventId.toString() == r.getString(2)) { "Blitz Pioneer champion mismatch" }
                    result
                }
            }
        }
    }

    /** No late enable, guessed history, second cutoff or automatic overwrite. */
    fun arm(launch: Instant, now: Instant): Boolean = source.connection.use { c ->
        if (now < launch) c.prepareStatement(
            """INSERT INTO koth_blitz_pioneer(singleton,launch,armed)
               SELECT 1,?,? WHERE NOT EXISTS (SELECT 1 FROM koth_win_history WHERE won_at >= ?)
               AND NOT EXISTS (SELECT 1 FROM koth_blitz_rounds)
               ON CONFLICT(singleton) DO NOTHING""").use { s ->
            s.setLong(1, launch.toEpochMilli()); s.setLong(2, now.toEpochMilli()); s.setLong(3, launch.toEpochMilli())
            s.executeUpdate()
        }
        c.prepareStatement("SELECT 1 FROM koth_blitz_pioneer WHERE singleton=1 AND launch=?").use { s ->
            s.setLong(1, launch.toEpochMilli())
            s.executeQuery().use { it.next() }
        }
    }

    /** The database serializes writers. Never fill a gap backwards or accept an activation twice. */
    fun open(r: OfficialBlitzRound): Boolean = source.connection.use { c ->
        c.prepareStatement(
            """INSERT INTO koth_blitz_rounds(event_id,occurrence,series,ordinal,rounds,mode,plan,slot,started,arena,status)
               SELECT ?,?,?,?,?,?,?,?,?,?,'LIVE' FROM koth_blitz_pioneer
               WHERE singleton=1 AND launch=? AND champion_series IS NULL
                 AND NOT EXISTS (SELECT 1 FROM koth_blitz_rounds WHERE slot >= ? OR status='LIVE')
                 AND NOT EXISTS (SELECT 1 FROM koth_win_history WHERE event_id=?)
                 AND NOT EXISTS (SELECT 1 FROM koth_reward_audit WHERE event_id=?)
               ON CONFLICT DO NOTHING""").use { s ->
            s.setString(1, r.eventId.toString()); s.setString(2, r.slot.id)
            s.setLong(3, r.seriesStart.toEpochMilli()); s.setInt(4, r.number); s.setInt(5, r.total)
            s.setString(6, r.slot.teamMode.name); s.setString(7, r.plan)
            s.setLong(8, r.slot.instant.toEpochMilli()); s.setLong(9, r.started.toEpochMilli())
            s.setString(10, r.slot.arenaId); s.setLong(11, r.launch.toEpochMilli())
            s.setLong(12, r.slot.instant.toEpochMilli()); s.setString(13, r.eventId.toString()); s.setString(14, r.eventId.toString())
            s.executeUpdate() == 1
        }
    }

    /** A normal cancellation/no-winner may close its own row, never an ambiguous credited result. */
    fun cancel(eventId: UUID): Boolean = source.connection.use { c ->
        c.prepareStatement(
            """UPDATE koth_blitz_rounds SET status='VOID' WHERE event_id=? AND status='LIVE'
               AND NOT EXISTS (SELECT 1 FROM koth_win_history WHERE event_id=?)
               AND NOT EXISTS (SELECT 1 FROM koth_reward_audit WHERE event_id=? AND accepted=1)""").use { s ->
            for (i in 1..3) s.setString(i, eventId.toString())
            s.executeUpdate() == 1
        }
    }

    /** A credited ordinary win with no recorded qualifying rival is terminal only for Pioneer. */
    fun excludeUnopposedWin(round: OfficialBlitzRound, winner: TeamId, wonAt: Instant): Boolean {
        require(winner.mode == round.slot.teamMode && winner.id != UUID(0, 0))
        require(wonAt >= round.started && wonAt <= round.ends.plusSeconds(2))
        return source.connection.use { c ->
            c.prepareStatement(
                """UPDATE koth_blitz_rounds SET status='VOID'
                   WHERE event_id=? AND occurrence=? AND status='LIVE' AND plan=?
                     AND EXISTS (SELECT 1 FROM koth_win_history h JOIN koth_reward_audit a ON h.event_id=a.event_id
                       WHERE h.event_id=koth_blitz_rounds.event_id AND h.arena=koth_blitz_rounds.arena
                         AND h.entity_key=? AND h.won_at=? AND a.accepted=1 AND a.arena=h.arena
                         AND a.at BETWEEN koth_blitz_rounds.started AND h.won_at
                         AND NOT EXISTS (SELECT 1 FROM koth_reward_opponents o WHERE o.event_id=h.event_id))""").use { s ->
                s.setString(1, round.eventId.toString()); s.setString(2, round.slot.id); s.setString(3, round.plan)
                s.setString(4, winner.storageKey()); s.setLong(5, wonAt.toEpochMilli())
                s.executeUpdate() == 1
            }
        }
    }

    /** Only a newly committed singleton transition grants an announcement. A replay returns null. */
    fun finish(round: OfficialBlitzRound, result: ServerFirst): BlitzPioneer? {
        require(result.eventId == round.eventId && result.arenaId == round.slot.arenaId &&
            result.winner.mode == round.slot.teamMode && result.winner.id != UUID(0, 0))
        require(result.wonAt >= round.started && result.wonAt <= round.ends.plusSeconds(2)) {
            "Stale Blitz result; reconcile the live round before further recognition"
        }
        val created = source.connection.use { c ->
            c.autoCommit = false
            try {
                val updated = c.prepareStatement(
                    """UPDATE koth_blitz_rounds SET status='RANKED', entity_key=?, won_at=?, name_at_win=?
                       WHERE event_id=? AND occurrence=? AND status='LIVE' AND plan=?
                         AND EXISTS (SELECT 1 FROM koth_win_history h JOIN koth_reward_audit a ON h.event_id=a.event_id
                           WHERE h.event_id=koth_blitz_rounds.event_id AND h.arena=koth_blitz_rounds.arena
                             AND h.entity_key=? AND h.won_at=? AND a.accepted=1 AND a.arena=h.arena
                             AND a.at BETWEEN koth_blitz_rounds.started AND h.won_at
                             AND EXISTS (SELECT 1 FROM koth_reward_opponents o WHERE o.event_id=h.event_id
                               AND o.winner=h.entity_key AND o.winner<>o.opponent))""").use { s ->
                    s.setString(1, result.winner.storageKey()); s.setLong(2, result.wonAt.toEpochMilli()); s.setString(3, result.nameAtWin)
                    s.setString(4, round.eventId.toString()); s.setString(5, round.slot.id); s.setString(6, round.plan)
                    s.setString(7, result.winner.storageKey()); s.setLong(8, result.wonAt.toEpochMilli())
                    s.executeUpdate() == 1
                }
                if (!updated) {
                    val needsReview = c.prepareStatement("SELECT status FROM koth_blitz_rounds WHERE event_id=?").use { s ->
                        s.setString(1, round.eventId.toString())
                        s.executeQuery().use { rows -> rows.next() && rows.getString(1) == "LIVE" }
                    }
                    check(!needsReview) { "Missing or inconsistent ranked Blitz evidence for ${round.eventId}" }
                    c.rollback()
                    return null
                }
                val series = round.seriesStart.toEpochMilli()
                val outcome = if (round.number == round.total) decide(c, series) else null
                val award = outcome?.takeIf {
                    c.prepareStatement(
                        """UPDATE koth_blitz_pioneer SET champion_series=?, champion_event=?
                           WHERE singleton=1 AND launch=? AND champion_series IS NULL""").use { s ->
                        s.setLong(1, series); s.setString(2, it.champion.eventId.toString()); s.setLong(3, round.launch.toEpochMilli())
                        s.executeUpdate() == 1
                    }
                }
                c.commit()
                award
            } catch (e: Exception) {
                c.rollback()
                throw e
            }
        }
        if (created != null) title = created
        return created
    }

    /** Every expected ordinal must have an independent ranked history row for this exact plan. */
    private fun decide(c: Connection, series: Long): BlitzPioneer? {
        val results = mutableListOf<ServerFirst>()
        var expected = 0
        var plan: String? = null
        var previousSlot = Long.MIN_VALUE
        c.prepareStatement(
            """SELECT b.*, h.entity_key AS credited, h.arena AS venue, h.won_at AS credited_at,
                      CASE WHEN a.accepted=1 AND a.arena=h.arena AND a.at BETWEEN b.started AND h.won_at
                        AND EXISTS (SELECT 1 FROM koth_reward_opponents o WHERE o.event_id=b.event_id
                          AND o.winner=h.entity_key AND o.winner<>o.opponent) THEN 1 ELSE 0 END AS accepted
               FROM koth_blitz_rounds b LEFT JOIN koth_win_history h ON h.event_id=b.event_id
               LEFT JOIN koth_reward_audit a ON a.event_id=b.event_id
               WHERE b.series=? ORDER BY b.ordinal""").use { s ->
            s.setLong(1, series)
            s.executeQuery().use { rows ->
                while (rows.next()) {
                    if (results.isEmpty()) {
                        expected = rows.getInt("rounds")
                        plan = rows.getString("plan")
                        if (rows.getLong("slot") != series) return null
                    }
                    val slot = rows.getLong("slot")
                    if (rows.getInt("ordinal") != results.size + 1 || rows.getInt("rounds") != expected ||
                        rows.getString("plan") != plan || rows.getString("status") != "RANKED" || slot <= previousSlot) return null
                    check(rows.getInt("accepted") == 1 && rows.getString("arena") == rows.getString("venue") &&
                        rows.getString("entity_key") == rows.getString("credited") &&
                        rows.getLong("won_at") == rows.getLong("credited_at")) { "Blitz audit mismatch in series $series" }
                    val key = rows.getString("entity_key")
                    val winner = TeamId(TeamMode.valueOf(rows.getString("mode")), UUID.fromString(key.substringAfter(':')))
                    if (winner.storageKey() != key || (results.isNotEmpty() && results.first().winner.mode != winner.mode)) return null
                    results += ServerFirst(UUID.fromString(rows.getString("event_id")), winner, rows.getString("arena"),
                        Instant.ofEpochMilli(rows.getLong("won_at")), rows.getString("name_at_win"))
                    previousSlot = slot
                }
            }
        }
        return if (expected in 2..48 && results.size == expected) BlitzPioneer.decide(results) else null
    }
}
