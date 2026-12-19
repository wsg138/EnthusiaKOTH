package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.CosmeticTrack
import java.util.UUID
import javax.sql.DataSource

/** Only KOTH's typed award AND its owner's matching claim count. Never infer from selected cosmetics. */
internal class KothCosmeticReceipts(private val source: DataSource) {
    private var atRevision = Long.MIN_VALUE
    private var any: Boolean? = null
    private val entries = object : LinkedHashMap<UUID, Map<String, Boolean>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<UUID, Map<String, Boolean>>?) = size > 512
    }

    @Synchronized fun invalidate(player: UUID) { entries.remove(player) }

    private fun refresh(revision: Long) {
        if (revision == atRevision) return
        atRevision = revision
        entries.clear()
        any = null
    }

    /** After a pause, prior recipients can still see/redeem their earned collection. */
    @Synchronized fun hasHistory(revision: Long): Boolean {
        refresh(revision)
        return any ?: source.connection.use { c ->
            c.prepareStatement("SELECT 1 FROM koth_claims WHERE kind=? LIMIT 1").use { query ->
                query.setString(1, CosmeticTrack.CLAIM_KIND)
                query.executeQuery().use { it.next() }
            }
        }.also { any = it }
    }

    /** Map by challenge ID. Presence = earned; true = the tag provider also confirmed delivery. */
    @Synchronized fun read(player: UUID, revision: Long): Map<String, Boolean> {
        refresh(revision)
        return entries.getOrPut(player) {
            source.connection.use { c ->
                // Indexed lookups by the three durable claim IDs, independent of menu history limits.
                c.prepareStatement(
                    """SELECT a.challenge, claim.value, claim.status FROM koth_challenge_awards a
                       JOIN koth_claims claim ON claim.player=a.player
                           AND claim.id='challenge:'||a.challenge||':'||a.player||':tag'
                       JOIN koth_match_decisions d ON d.event=a.event AND d.status='APPROVED'
                       JOIN koth_matches m ON m.id=a.event
                       JOIN koth_match_players p ON p.event=m.id AND p.player=a.player AND p.eligible=1 AND p.guild=m.winner
                       JOIN koth_reward_audit r ON r.event_id=m.id AND r.arena=m.arena AND r.accepted=1
                       WHERE a.player=? AND claim.kind=? AND claim.amount=1
                         AND claim.status IN ('PENDING','SENDING','GRANTED')
                         AND m.origin IN ('SCHEDULED','PLAYER_COMMAND','GUI','FLARE')""",
                ).use { q ->
                    q.setString(1, player.toString())
                    q.setString(2, CosmeticTrack.CLAIM_KIND)
                    q.executeQuery().use { rows ->
                        buildMap {
                            while (rows.next()) {
                                val id = rows.getString(1)
                                val bundle = CosmeticTrack.describes(rows.getString(2) ?: continue)
                                if (bundle?.rule?.id == id) put(id, rows.getString(3) == "GRANTED")
                            }
                        }
                    }
                }
            }
        }
    }
}
