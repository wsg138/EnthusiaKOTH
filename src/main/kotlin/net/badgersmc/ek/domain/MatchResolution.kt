package net.badgersmc.ek.domain

import java.time.Duration
import java.time.Instant
import java.util.UUID

internal enum class FinishReason {
    SCORE, CONTROL, PRESENCE, FIRST_CONTROL, FIRST_PRESENCE, FIRST_ENTRY,
    NO_PLAY, INDISTINGUISHABLE, INVALID_EVIDENCE,
}

internal data class FinishDecision(val winner: TeamId?, val reason: FinishReason)

/**
 * Per-match, server-thread evidence, separate from points, contributors and reward eligibility.
 * A physical crossing is only a hint until the next live objective scan confirms that account.
 * Simultaneous observations share a stamp: map/online ordering cannot break a tie.
 */
internal class MatchResolution {
    private class Play(val first: Instant, val entry: Long?) {
        var last: Instant = first
        var presence = 0
        var control = 0
        var firstControl: Instant? = null
        val actors = mutableSetOf<UUID>()
    }

    private val play = mutableMapOf<TeamId, Play>()
    private val arrivals = mutableMapOf<UUID, Long>()
    private val names = mutableMapOf<UUID, String>()
    private var sequence = 0L
    private var previous: Instant? = null
    private var previousSides: Set<TeamId> = emptySet()

    fun crossing(player: UUID, entering: Boolean) {
        if (entering) arrivals.putIfAbsent(player, ++sequence) else arrivals.remove(player)
    }

    fun rememberSolo(id: UUID, name: String) { names[id] = name }
    fun soloName(id: UUID): String? = names[id]

    fun observe(now: Instant, sides: Map<TeamId, Set<UUID>>, controlled: TeamId?) {
        val last = previous
        if (last != null && now <= last) return
        val here = mutableSetOf<TeamId>()
        for ((team, players) in sides) {
            // A helper can keep the incumbent's control alive, not create an entrant for an absent side.
            if (players.isEmpty() && team !in play) continue
            val row = play.getOrPut(team) { Play(now, players.mapNotNull(arrivals::get).minOrNull()) }
            row.actors.addAll(players)
            here += team
            if (team in previousSides) {
                val elapsed = Duration.between(row.last, now).toMillis()
                if (elapsed in 950L..1500L) row.presence++
                if (elapsed >= 950L) row.last = now
            } else row.last = now
            if (team == controlled && sides.size == 1) {
                row.control++
                if (row.firstControl == null) row.firstControl = now
            }
        }
        arrivals.clear()
        previous = now
        previousSides = here
    }

    fun hasEligibleActor(team: TeamId, eligible: (UUID) -> Boolean = { true }): Boolean =
        play[team]?.actors?.any(eligible) == true

    /** Scores are read, never synthesized. Eliminated sides cannot win even after a long overtime. */
    fun resolve(scores: Map<TeamId, Double>): FinishDecision {
        if (scores.values.any { !it.isFinite() || it < 0.0 }) return FinishDecision(null, FinishReason.INVALID_EVIDENCE)
        val high = scores.values.maxOrNull() ?: 0.0
        val finalists = if (high > 0.0) scores.filterValues { it == high }.keys else emptySet()
        if (finalists.any { !hasEligibleActor(it) }) return FinishDecision(null, FinishReason.INVALID_EVIDENCE)
        if (finalists.size == 1) return FinishDecision(finalists.single(), FinishReason.SCORE)
        var field = play.filter { (side, row) ->
            if (finalists.isEmpty()) row.control > 0 || row.presence > 0 else side in finalists
        }
        if (field.isEmpty()) return FinishDecision(null, FinishReason.NO_PLAY)
        fun narrow(reason: FinishReason, choose: (Play) -> Boolean): FinishDecision? {
            field = field.filterValues(choose)
            return field.keys.singleOrNull()?.let { FinishDecision(it, reason) }
        }
        val control = field.values.maxOf { it.control }
        if (control > 0) narrow(FinishReason.CONTROL) { it.control == control }?.let { return it }
        val presence = field.values.maxOf { it.presence }
        narrow(FinishReason.PRESENCE) { it.presence == presence }?.let { return it }
        if (control > 0) {
            val first = field.values.minOf { checkNotNull(it.firstControl) }
            narrow(FinishReason.FIRST_CONTROL) { it.firstControl == first }?.let { return it }
        }
        val first = field.values.minOf { it.first }
        narrow(FinishReason.FIRST_PRESENCE) { it.first == first }?.let { return it }
        if (field.values.all { it.entry != null }) {
            val entry = field.values.minOf { checkNotNull(it.entry) }
            narrow(FinishReason.FIRST_ENTRY) { it.entry == entry }?.let { return it }
        }
        return FinishDecision(null, FinishReason.INDISTINGUISHABLE)
    }
}
