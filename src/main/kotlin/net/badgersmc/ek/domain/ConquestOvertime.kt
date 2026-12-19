package net.badgersmc.ek.domain

import java.time.Duration
import java.time.Instant

/**
 * A separate hold clock, never a second event. Regulation points and the set of leaders freeze at
 * zero; outsiders can still contest, but cannot win a positive tie by arriving late.
 */
internal class ConquestOvertime private constructor(
    val deadline: Instant,
    private val leaders: Set<TeamId>,
) {
    companion object {
        const val WINDOW_SECONDS = 90L
        const val HOLD_SECONDS = 10
        private val MAX_SAMPLE_GAP = Duration.ofMillis(1500)
        // Absorb a tick of scheduler jitter on the progress display, never on the winning sample.
        private const val TICK_MILLIS = 50L

        fun open(event: KothEvent, now: Instant): ConquestOvertime? {
            if (!event.overtimeEnabled || event.overtime != null || (event.isPrivateTest && !event.presenceScoring) ||
                (!event.presenceScoring && event.resolution == null && !event.arena.family.equals("conquest", true)) || now < event.endsAt) return null
            val deadline = event.endsAt.plusSeconds(WINDOW_SECONDS)
            // A server stall cannot mint a fresh window, or announce a hold that cannot finish.
            if (now.plusSeconds(HOLD_SECONDS.toLong()) > deadline) return null
            val best = event.scores.values.maxOrNull() ?: 0.0
            if (!best.isFinite() || best < 0.0) return null
            val leaders = if (best > 0.0) event.scores.filterValues { it == best }.keys.toSet() else emptySet()
            if (leaders.size == 1 || (event.presenceScoring && leaders.isEmpty())) return null
            return ConquestOvertime(deadline, leaders)
        }
    }

    val openRace: Boolean get() = leaders.isEmpty()
    fun eligible(team: TeamId): Boolean = openRace || team in leaders

    private var since: Instant? = null
    private var lastSample: Instant? = null
    private var recheckRequested = false
    var holder: TeamId? = null
        private set
    @Volatile var heldSeconds: Int = 0
        private set
    val winner: TeamId? get() = holder?.takeIf { heldSeconds == HOLD_SECONDS }

    /** One observation per server second. Neither a duplicate tick nor a lag spike grants free time. */
    fun sample(now: Instant, sides: Collection<TeamId>): Boolean {
        if (winner != null || now > deadline) return false
        val side = sides.singleOrNull()?.takeIf(::eligible)
        val previous = lastSample
        lastSample = now
        if (side == null || side != holder || previous == null || now < previous ||
            Duration.between(previous, now) > MAX_SAMPLE_GAP) {
            holder = side
            since = now
            heldSeconds = 0
            recheckRequested = false
            return false
        }
        val elapsed = Duration.between(checkNotNull(since), now)
        if (now == previous || elapsed.plusMillis(TICK_MILLIS).seconds <= heldSeconds) return false
        if (heldSeconds == HOLD_SECONDS - 1 && elapsed.seconds < HOLD_SECONDS) return false
        heldSeconds++
        return true
    }

    /** A slightly early tenth observation must not cost the player another full server second. */
    fun requestFinalRecheck(now: Instant): Instant? {
        if (recheckRequested || holder == null || heldSeconds != HOLD_SECONDS - 1) return null
        val due = checkNotNull(since).plusSeconds(HOLD_SECONDS.toLong())
        if (due > deadline || now >= due || now < due.minusMillis(TICK_MILLIS)) return null
        recheckRequested = true
        return due
    }

    fun awaitingRecheck(due: Instant): Boolean =
        recheckRequested && heldSeconds == HOLD_SECONDS - 1 && since?.plusSeconds(HOLD_SECONDS.toLong()) == due

    fun remaining(now: Instant): Long =
        deadline.countdownSeconds(now)
}
