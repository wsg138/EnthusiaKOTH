package net.badgersmc.ek.domain

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class MatchResolutionTest {
    private val a = TeamId(TeamMode.GUILD, UUID(0, 9))
    private val b = TeamId(TeamMode.GUILD, UUID(0, 1))
    private val c = TeamId(TeamMode.GUILD, UUID(0, 5))
    private val origin = Instant.parse("2026-12-12T20:00:00Z")
    private val ledger = MatchResolution()
    private fun see(second: Long, vararg teams: TeamId, controlled: TeamId? = null) =
        ledger.observe(origin.plusSeconds(second), teams.associateWith { setOf(it.id) }, controlled)
    private val tie = mapOf(b to 2.0, a to 2.0)

    @Test fun `no ghosts and no UUID winner for identical evidence`() {
        assertNull(ledger.resolve(emptyMap()).winner)
        see(0, b, a)
        see(1, a, b)
        assertEquals(FinishReason.INDISTINGUISHABLE, ledger.resolve(emptyMap()).reason)
        assertNull(ledger.resolve(emptyMap()).winner)
    }

    @Test fun `first physical entry only counts after validation even for equal-time observations`() {
        ledger.crossing(c.id, true) // absent from objective scan
        ledger.crossing(a.id, true)
        ledger.crossing(b.id, true)
        see(0, b, a)
        see(1, b, a)
        assertEquals(FinishDecision(a, FinishReason.FIRST_ENTRY), ledger.resolve(emptyMap()))
    }

    @Test fun `pre-observation exit invalidates a pending crossing`() {
        ledger.crossing(a.id, true)
        ledger.crossing(a.id, false)
        ledger.crossing(b.id, true)
        ledger.crossing(a.id, true)
        see(0, a, b)
        see(1, a, b)
        assertEquals(b, ledger.resolve(emptyMap()).winner)
    }

    @Test fun `one provisional entry cannot outrank a simultaneous arrival of unknown order`() {
        ledger.crossing(a.id, true)
        see(0, a, b)
        see(1, b, a)
        assertNull(ledger.resolve(emptyMap()).winner)
    }

    @Test fun `actual control outranks mere presence and eliminates nonleader`() {
        see(0, b, controlled = b)
        see(1, a, b)
        see(2, a, b)
        see(3, a, controlled = a)
        see(4, a, controlled = a)
        repeat(5) { see(5L + it, c, controlled = c) }
        assertEquals(FinishDecision(a, FinishReason.CONTROL), ledger.resolve(tie + (c to 1.0)))
        assertEquals(c, ledger.resolve(emptyMap()).winner) // the old capture score was reset
        assertEquals(b, ledger.resolve(mapOf(b to 3.0, a to 2.0)).winner)
    }

    @Test fun `earliest scored objective breaks equal participation and control`() {
        see(0, a, controlled = a)
        see(1, b, controlled = b)
        see(2, b, a)
        see(3, a, controlled = a)
        see(4, b, controlled = b)
        assertEquals(FinishDecision(a, FinishReason.FIRST_CONTROL), ledger.resolve(tie))
    }

    @Test fun `one appearance and a long gap never create objective seconds`() {
        see(0, a)
        see(0, a)
        see(80, a)
        assertEquals(FinishReason.NO_PLAY, ledger.resolve(emptyMap()).reason)
        see(81, a)
        assertEquals(a, ledger.resolve(emptyMap()).winner)
    }

    @Test fun `more time on objective outranks first action without rewarding greater numbers`() {
        ledger.observe(origin, mapOf(b to setOf(b.id, c.id)), null)
        see(1, b, a)
        see(2, b, a)
        see(3, a)
        see(4, a)
        assertEquals(FinishDecision(a, FinishReason.PRESENCE), ledger.resolve(emptyMap()))
    }

    @Test fun `earliest confirmed side can break otherwise equal objective participation`() {
        see(0, a)
        see(1, a, b)
        see(2, b)
        assertEquals(FinishDecision(a, FinishReason.FIRST_PRESENCE), ledger.resolve(emptyMap()))
    }
}
