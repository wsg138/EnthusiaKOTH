package net.badgersmc.ek.infrastructure.protection

import io.mockk.every
import io.mockk.mockk
import net.badgersmc.ek.domain.CaptureFootprint
import net.badgersmc.ek.domain.CaptureShape
import net.badgersmc.ek.domain.CaptureZone
import net.badgersmc.ek.domain.KothArena
import org.bukkit.Location
import org.bukkit.World
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NewbieCapturePointsTest {
    private val world = mockk<World> { every { name } returns "smp" }
    private fun at(x: Double, y: Double, z: Double) = Location(world, x, y, z)
    private val capture = CaptureZone("hill","smp", at(7.5, 90.0, 7.5), at(13.5, 96.0, 13.5), 3.0, CaptureShape.CIRCLE)
    private val perimeter = CaptureZone("hill-arena","smp", at(0.0, 85.0, 0.0), at(20.0, 105.0, 20.0))
    private val arena = KothArena("hill","conquest",capture,protectedRegion=perimeter,durationSeconds=900,captureSeconds=30)

    @Test fun `arena build protection does not expand the entry gate`() {
        val gate = NewbieCapturePoints({ listOf(arena.copy(worldGuardRegion = "outer")) }, { emptyList() })
        assertTrue(gate.contains(at(10.5,93.0,10.5)))
        val outerWalkway = at(5.0,93.0,10.5)
        assertTrue(perimeter.contains(outerWalkway))
        assertFalse(gate.contains(outerWalkway))
        assertFalse(gate.contains(at(13.4,93.0,13.4)), "square corner outside the circle")
        assertFalse(gate.contains(at(10.5,96.01,10.5)), "above capture height")
    }

    @Test fun `grate mask is used instead of the surrounding radius`() {
        val mask = requireNotNull(CaptureFootprint.parse(listOf(".#.","###",".#."),10.5,10.5,3.0))
        val gate = NewbieCapturePoints({ listOf(arena.copy(zone=capture.copy(footprint=mask))) }, { emptyList() })
        assertTrue(gate.contains(at(10.5,93.0,9.5)))
        assertFalse(gate.contains(at(9.5,93.0,9.5)))
        assertFalse(gate.contains(at(12.0,93.0,10.5)))
    }

    @Test fun `idle moving family does not block an invisible fixed zone`() {
        val gate = NewbieCapturePoints({ listOf(arena.copy(family="moving")) }, { emptyList() })
        assertFalse(gate.contains(at(10.5,93.0,10.5)))
    }
}
