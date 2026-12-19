package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.domain.EventKind
import net.badgersmc.ek.domain.EventState
import net.badgersmc.ek.domain.KothEvent
import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * A read-only handoff, not a payout. Without a durable, accepted manual origin,
 * a matching committed guild win and an unambiguous event UUID there is no proof.
 * This is not a First Standard check. Honor settings and earlier winners are irrelevant.
 * Neither a public notice, a display name, nor the current guild roster qualifies.
 */
internal object WinterFellOpeningProof {
    private val open = Instant.parse("2026-12-12T20:00:00Z")
    private val zero = UUID(0, 0)
    private const val HILL = "koth2"
    private const val PREFIX = "winterfell-20261212-admin-v1:"
    private val header = Regex("^$PREFIX([0-9a-f-]{36}):([0-9a-f-]{36}):([0-9]{13}):(ordinary|audited)$")

    /** Only the credited winner after match/fairness checks can mark a completed opening. */
    fun marker(event: KothEvent, winner: TeamId, audited: Boolean): String {
        if (event.state != EventState.COMPLETED || event.id == zero || winner.id == zero || event.isPrivateTest || event.source != EventKind.ADMIN ||
            event.teamMode != TeamMode.GUILD || winner.mode != TeamMode.GUILD || event.occurrenceId != null ||
            event.arena.id != HILL || !event.arena.family.equals("conquest", ignoreCase = true) ||
            event.arena.alliesHelp || event.arena.ignoreFactions || event.arena.durationSeconds != 900 ||
            event.startsAt < open || event.startsAt >= open.plusSeconds(900) ||
            event.liveAt < event.startsAt || event.liveAt > event.startsAt.plusSeconds(120) ||
            Duration.between(event.liveAt, event.endsAt) != Duration.ofMinutes(15)
        ) return ""
        return "$PREFIX${event.id}:${winner.id}:${event.startsAt.toEpochMilli()}:${if (audited) "audited" else "ordinary"}"
    }

    /** Only stamp a planned, unmodified match row, never a held/failed item or a synthetic protection decision. */
    fun seal(source: DataSource, event: KothEvent, winner: TeamId, audited: Boolean) {
        val id = marker(event, winner, audited).ifEmpty { return }
        source.connection.use { c ->
            c.prepareStatement("""
                UPDATE koth_legacy_payouts SET note=?
                WHERE event=? AND arena='koth2' AND slot=-1 AND state='PLANNED' AND kind='MATCH'
                  AND target=? AND note=''
            """).use { s ->
                s.setString(1, id)
                s.setString(2, event.id.toString())
                s.setString(3, winner.storageKey())
                check(s.executeUpdate() == 1) { "No unambiguous WinterFell payout plan" }
            }
        }
    }

    private const val SQL = """
        SELECT h.event_id, h.entity_key, h.won_at, p.at_ms, p.note, a.accepted, a.arena AS audit_arena
        FROM koth_win_history h
        JOIN koth_legacy_payouts p ON p.event=h.event_id AND p.arena=h.arena AND p.target=h.entity_key
        LEFT JOIN koth_reward_audit a ON a.event_id=h.event_id
        WHERE h.arena='koth2' AND p.kind='MATCH' AND p.state='PLANNED' AND p.slot=-1
            AND p.at_ms BETWEEN ? AND ? AND p.note LIKE 'winterfell-20261212-admin-v1:%'
        LIMIT 2
    """

    fun read(source: DataSource): Map<String, String>? = source.connection.use { c ->
        c.prepareStatement(SQL).use { s ->
            s.setLong(1, open.toEpochMilli())
            s.setLong(2, open.plusSeconds(2100).toEpochMilli())
            s.executeQuery().use { rows ->
                if (!rows.next()) return null
                val (event, guild, start, policy) = header.matchEntire(rows.getString("note"))?.destructured ?: return null
                val accepted = rows.getString("accepted")
                if (policy == "audited") {
                    if (accepted != "1" || rows.getString("audit_arena") != HILL) return null
                } else if (accepted != null) return null
                val started = start.toLong()
                val reserved = rows.getLong("at_ms")
                val won = rows.getLong("won_at")
                if (rows.getString("event_id") != event || rows.getString("entity_key") != "guild:$guild" ||
                    UUID.fromString(event) == zero || UUID.fromString(guild) == zero ||
                    started !in open.toEpochMilli() until open.plusSeconds(900).toEpochMilli() ||
                    reserved !in (started + 900_000L)..(started + 1_200_000L) ||
                    won !in reserved..(reserved + 60_000L) || rows.next()
                ) return null
                mapOf("event" to event, "guild" to guild, "started" to start,
                    "reserved" to reserved.toString(), "won" to won.toString())
            }
        }
    }
}
