package net.badgersmc.ek.domain

import io.mockk.mockk
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class ConquestOvertimeTest {
    private val zero = Instant.parse("2026-12-12T20:15:00Z")
    private val a = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val b = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val c = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private fun event(family: String = "conquest", enabled: Boolean = true, privateTest: Boolean = false) =
        KothEvent(UUID.randomUUID(), KothArena("hill", family, mockk(), durationSeconds = 900, captureSeconds = 60),
            zero.minusSeconds(900), zero, teamMode = TeamMode.GUILD, isPrivateTest = privateTest).apply {
            overtimeEnabled = enabled
        }

    @Test fun `presence ranks three and opens overtime only for tied positive leaders`() {
        val e = event("capture").apply { presenceScoring = true }
        assertNull(ConquestOvertime.open(e, zero))
        e.setScore(a, 30.0)
        e.setScore(b, 29.0)
        e.setScore(c, 12.0)
        e.setScore(TeamId(TeamMode.GUILD, UUID.randomUUID()), 5.0)
        assertEquals(listOf(a to 30, b to 29, c to 12), e.standings())
        assertNull(ConquestOvertime.open(e, zero))
        e.setScore(b, 30.0)
        val overtime = checkNotNull(ConquestOvertime.open(e, zero))
        assertTrue(overtime.eligible(a) && overtime.eligible(b))
        assertFalse(overtime.eligible(c))
    }
    @Test fun `outright win, private matches, other modes and default off never enter sudden death`() {
        val result = event().apply { setScore(a, 5.5); setScore(b, 5.49) }
        assertNull(ConquestOvertime.open(result, zero))
        assertNull(ConquestOvertime.open(event(enabled = false), zero))
        assertNull(ConquestOvertime.open(event(privateTest = true), zero))
        for (family in listOf("capture", "score", "moving", "unknown"))
            assertNull(ConquestOvertime.open(event(family), zero))
        assertNull(ConquestOvertime.open(event(), zero.minusMillis(1)))
        assertNull(ConquestOvertime.open(event(), zero.plusSeconds(81)))
        assertNull(ConquestOvertime.open(event(), zero.plusSeconds(100_000)))
    }

    @Test fun `tied leaders freeze and no new deadline can be minted`() {
        val event = event().apply { setScore(a, 5.5); setScore(b, 5.5); setScore(c, 2.0) }
        val overtime = checkNotNull(ConquestOvertime.open(event, zero.plusSeconds(7)))
        event.overtime = overtime
        event.setScore(c, 99.0)
        assertEquals(zero, event.endsAt)
        assertEquals(zero.plusSeconds(90), event.effectiveEndsAt)
        assertEquals(83L, overtime.remaining(zero.plusMillis(7400)))
        assertNull(ConquestOvertime.open(event, zero.plusSeconds(10)))
        assertFalse(overtime.openRace)
        assertTrue(overtime.eligible(a) && overtime.eligible(b))
        assertFalse(overtime.eligible(c))
        for (second in 7L..18L) assertFalse(overtime.sample(zero.plusSeconds(second), listOf(c)))
        assertNull(overtime.holder)
        assertNull(overtime.winner)
    }

    @Test fun `empty, contested and change of control each discard the hold`() {
        val overtime = checkNotNull(ConquestOvertime.open(event().apply { setScore(a, 1.0); setScore(b, 1.0) }, zero))
        for (second in 0L..9L) overtime.sample(zero.plusSeconds(second), listOf(a))
        assertEquals(9, overtime.heldSeconds)
        assertFalse(overtime.sample(zero.plusSeconds(10), listOf(a, c)))
        assertEquals(0, overtime.heldSeconds)
        assertNull(overtime.holder)
        for (second in 11L..15L) overtime.sample(zero.plusSeconds(second), listOf(a))
        assertFalse(overtime.sample(zero.plusSeconds(16), emptyList()))
        assertNull(overtime.holder)
        for (second in 17L..26L) overtime.sample(zero.plusSeconds(second), listOf(a))
        assertFalse(overtime.sample(zero.plusSeconds(27), listOf(b)))
        assertEquals(0, overtime.heldSeconds)
        assertEquals(b, overtime.holder)
        for (second in 28L..36L) assertTrue(overtime.sample(zero.plusSeconds(second), listOf(b)))
        assertNull(overtime.winner)
        assertTrue(overtime.sample(zero.plusSeconds(37), listOf(b)))
        assertEquals(b, overtime.winner)
        assertFalse(overtime.sample(zero.plusSeconds(38), listOf(a)))
        assertEquals(b, overtime.winner)
    }

    @Test fun `zero race needs real observations, not repeated ticks, reversed time or server pauses`() {
        val overtime = checkNotNull(ConquestOvertime.open(event().apply { setScore(a, 0.0) }, zero))
        assertTrue(overtime.openRace && overtime.eligible(c))
        val occupants = listOf(c)
        repeat(50) { assertFalse(overtime.sample(zero, occupants)) }
        assertFalse(overtime.sample(zero.plusMillis(949), occupants))
        assertTrue(overtime.sample(zero.plusMillis(999), occupants))
        assertFalse(overtime.sample(zero.plusSeconds(1), occupants))
        assertFalse(overtime.sample(zero, occupants))
        assertEquals(0, overtime.heldSeconds)
        for (second in 1L..9L) overtime.sample(zero.plusSeconds(second), occupants)
        assertFalse(overtime.sample(zero.plusSeconds(40), occupants))
        assertEquals(0, overtime.heldSeconds)
        assertNull(overtime.winner)
        assertFalse(overtime.sample(zero.plusSeconds(120), occupants))
        assertNull(overtime.winner)
    }

    @Test fun `one server tick of jitter does not stall the first second or compound over a hold`() {
        val overtime = checkNotNull(ConquestOvertime.open(event(), zero))
        val offsets = listOf(0L, 999, 2002, 2997, 4000, 4999, 5999, 7005, 7998, 8999, 9998)
        offsets.forEachIndexed { index, ms ->
            val now = zero.plusMillis(ms)
            assertEquals(index in 1..9, overtime.sample(now, listOf(a)))
            assertFalse(overtime.sample(now, listOf(a)))
            assertEquals(index.coerceAtMost(9), overtime.heldSeconds)
            assertNull(overtime.winner)
        }
        assertEquals(zero.plusSeconds(10), overtime.requestFinalRecheck(zero.plusMillis(9998)))
        assertNull(overtime.requestFinalRecheck(zero.plusMillis(9999)))
        assertTrue(overtime.sample(zero.plusMillis(10048), listOf(a)))
        assertEquals(a, overtime.winner)
        val early = checkNotNull(ConquestOvertime.open(event(), zero))
        // Ten accelerated observations must not buy ten separate tolerances.
        for (step in 0L..10L) early.sample(zero.plusMillis(950 * step), listOf(a))
        assertNull(early.winner)
        assertEquals(9, early.heldSeconds)
    }

    @Test fun `last observed second at deadline counts but not one millisecond later`() {
        for (late in listOf(false, true)) {
            val overtime = checkNotNull(ConquestOvertime.open(event(), zero.plusSeconds(80)))
            for (second in 80L..89L) overtime.sample(zero.plusSeconds(second), listOf(a))
            assertNull(overtime.winner)
            overtime.sample(overtime.deadline.plusMillis(if (late) 1 else 0), listOf(a))
            assertEquals(if (late) null else a, overtime.winner)
        }
    }
}
