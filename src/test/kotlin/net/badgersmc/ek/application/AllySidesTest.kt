package net.badgersmc.ek.application

import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

class AllySidesTest {
    private fun guild() = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val a = guild(); private val b = guild(); private val c = guild(); private val d = guild()
    private val alliances = setOf(setOf(a, b), setOf(b, c))
    private fun allied(x: TeamId, y: TeamId) = setOf(x, y) in alliances

    @Test fun `the holder leads and its allies stand with it`() {
        assertEquals(mapOf(b to b, a to b, c to b, d to d), KothService.allySides(listOf(a, c, d, b), b, ::allied))
    }

    @Test fun `only direct allies of a side's leader join it`() {
        // a holds; c is allied to b but not to a, so it leads its own side and still contests a.
        assertEquals(mapOf(a to a, c to c, b to a), KothService.allySides(listOf(c, b, a), a, ::allied))
    }

    @Test fun `with nobody holding the first guild on the point leads`() {
        assertEquals(mapOf(a to a, b to a, d to d), KothService.allySides(listOf(a, b, d), null, ::allied))
    }

    @Test fun `absent holder leads direct allies only and is not a point occupant`() {
        assertEquals(mapOf(b to a), KothService.allySides(listOf(b), a, ::allied))
        // c is allied to b but not to the incumbent a; the order of arrival cannot merge c into a.
        listOf(listOf(b, c), listOf(c, b)).forEach { present ->
            assertEquals(mapOf(b to a, c to c), KothService.allySides(present, a, ::allied))
        }
        assertEquals(mapOf(a to b, c to b), KothService.allySides(listOf(a, c), b, ::allied))
        assertEquals(mapOf(d to d), KothService.allySides(listOf(d), a, ::allied))
        assertEquals(emptyMap<TeamId, TeamId>(), KothService.allySides(emptyList(), a, ::allied))
    }

    @Test fun `solo players never merge`() {
        val p = TeamId(TeamMode.SOLO, UUID.randomUUID()); val q = TeamId(TeamMode.SOLO, UUID.randomUUID())
        assertEquals(mapOf(p to p, q to q), KothService.allySides(listOf(p, q), null) { _, _ -> true })
    }
}
