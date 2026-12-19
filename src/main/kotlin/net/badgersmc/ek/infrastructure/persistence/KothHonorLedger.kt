package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.BlitzPioneer
import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.domain.TeamMode
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

/** Null means no title. An empty set means a guild won but no individual credit is proven. */
internal data class KothHonors(
    val firstStandard: Set<UUID>? = null,
    val firstVictor: UUID? = null,
    val blitzPioneer: Set<UUID>? = null,
)

/**
 * No roster lookups. A later recruit, rename or guild disband must not move personal credit.
 * The ordinary server-first and Pioneer journals remain the only authorities for each title.
 */
internal class KothHonorLedger(private val source: DataSource) {
    private data class Records(val guild: ServerFirst?, val solo: ServerFirst?, val blitz: BlitzPioneer?)
    private var cached: Pair<Records, KothHonors>? = null

    fun init(c: Connection) {
        cached = null
        c.createStatement().use { statement ->
            statement.executeUpdate(
                """CREATE TABLE IF NOT EXISTS koth_honor_contributors (
                    event_id TEXT NOT NULL REFERENCES koth_win_history(event_id),
                    guild_key TEXT NOT NULL, player_id TEXT NOT NULL,
                    PRIMARY KEY(event_id, player_id)
                )""",
            )
        }
    }

    /** Only invoked on a *new* winning history insert. Never populate a missing row on replay. */
    fun capture(c: Connection, event: UUID, guildKey: String, players: Set<UUID>) {
        if (players.isEmpty() || !guildKey.startsWith("guild:")) return
        require(players.size <= 2048)
        val savepoint = c.setSavepoint()
        try {
            c.prepareStatement(
                """INSERT INTO koth_honor_contributors(event_id,guild_key,player_id)
                   SELECT h.event_id,h.entity_key,? FROM koth_win_history h
                   JOIN koth_reward_audit a ON a.event_id=h.event_id AND a.arena=h.arena AND a.accepted=1
                   WHERE h.event_id=? AND h.entity_key=?
                   AND (EXISTS (SELECT 1 FROM koth_server_firsts f WHERE f.event_id=h.event_id AND f.mode='GUILD')
                        OR EXISTS (SELECT 1 FROM koth_blitz_rounds b WHERE b.event_id=h.event_id
                            AND b.arena=h.arena AND b.mode='GUILD' AND b.status='LIVE'))
                   AND EXISTS (SELECT 1 FROM koth_reward_opponents o WHERE o.event_id=h.event_id
                       AND o.winner=h.entity_key AND o.opponent<>h.entity_key)""",
            ).use { statement ->
                for (player in players) {
                    statement.setString(1, player.toString())
                    statement.setString(2, event.toString())
                    statement.setString(3, guildKey)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        } catch (failure: Exception) {
            c.rollback(savepoint)
            throw failure
        } finally {
            c.releaseSavepoint(savepoint)
        }
    }

    /** At most one lookup when a lifetime slot changes, never one query per player or per tick. */
    @Synchronized
    fun snapshot(guild: ServerFirst?, solo: ServerFirst?, blitz: BlitzPioneer?): KothHonors {
        val records = Records(guild, solo, blitz)
        cached?.takeIf { it.first == records }?.let { return it.second }
        val value = KothHonors(
            guild?.let { members(it, series = false) },
            solo?.winner?.id,
            blitz?.champion?.let {
                if (it.winner.mode == TeamMode.SOLO) setOf(it.winner.id) else members(it, series = true)
            },
        )
        cached = records to value
        return value
    }

    private fun members(result: ServerFirst, series: Boolean): Set<UUID> = source.connection.use { c ->
        // Count the champion's winning rounds across the actual first full series. The final
        // round may have been won by another guild. Void and unrelated series never count.
        val condition = if (series) {
            """EXISTS (SELECT 1 FROM koth_blitz_rounds b JOIN koth_blitz_pioneer p
                  ON p.champion_series=b.series AND p.singleton=1
                  WHERE p.champion_event=? AND b.event_id=h.event_id AND b.entity_key=h.entity_key
                  AND b.mode='GUILD' AND b.status='RANKED')"""
        } else {
            "h.event_id=?"
        }
        c.prepareStatement(
            """SELECT DISTINCT w.player_id FROM koth_honor_contributors w
               JOIN koth_win_history h ON h.event_id=w.event_id AND h.entity_key=w.guild_key
               WHERE w.guild_key=? AND $condition""",
        ).use { statement ->
            statement.setString(1, result.winner.storageKey())
            statement.setString(2, result.eventId.toString())
            statement.executeQuery().use { rows ->
                buildSet { while (rows.next()) add(UUID.fromString(rows.getString(1))) }
            }
        }
    }
}
