package net.badgersmc.ek.domain

import io.mockk.every
import io.mockk.mockk
import net.badgersmc.ek.application.KothService
import net.badgersmc.ek.application.ObjectiveMarkerService
import net.badgersmc.ek.infrastructure.display.ZoneBorderService
import org.bukkit.Location
import org.bukkit.World
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.hypot

class CaptureShapeTest {
    private val world = mockk<World>().also { every { it.name } returns "world" }
    private fun zone(shape: CaptureShape) = CaptureZone("hill", "world", Location(world, -5.0, 60.0, -5.0), Location(world, 5.0, 70.0, 5.0), 5.0, shape)
    private fun at(x: Double, z: Double, y: Double = 65.0) = Location(world, x, y, z)

    @Test fun `a square takes its corners and a circle does not`() {
        assertTrue(zone(CaptureShape.SQUARE).contains(at(4.5, 4.5)))
        assertFalse(zone(CaptureShape.CIRCLE).contains(at(4.5, 4.5)))
        assertTrue(zone(CaptureShape.CIRCLE).contains(at(3.0, 4.0)))
        assertTrue(zone(CaptureShape.CIRCLE).contains(at(0.0, -5.0)))
        assertFalse(zone(CaptureShape.CIRCLE).contains(at(0.0, 5.01)))
        assertFalse(zone(CaptureShape.CIRCLE).contains(at(0.0, 0.0, y = 71.0)))
    }

    @Test fun `the moving point follows the arena's shape`() {
        assertTrue(KothService.isMovingCaptureEligible(zone(CaptureShape.SQUARE), 4.5, 65.0, 4.5, 0.0, 0.0))
        assertFalse(KothService.isMovingCaptureEligible(zone(CaptureShape.CIRCLE), 4.5, 65.0, 4.5, 0.0, 0.0))
        assertTrue(KothService.isMovingCaptureEligible(zone(CaptureShape.CIRCLE), 3.0, 65.0, 4.0, 0.0, 0.0))
    }

    @Test fun `the circle outline runs along the capture edge`() {
        val points = ZoneBorderService.outlinePoints(CaptureShape.CIRCLE, 10.0, -3.0, 6.0, 64.0)
        assertTrue(points.size in 8..ZoneBorderService.MAX_POINTS)
        points.forEach { (x, y, z) -> assertEquals(6.0, hypot(x - 10.0, z + 3.0), 1e-9); assertEquals(64.0, y) }
    }

    @Test fun `the circle floor ring is the edge blocks inside the circle`() {
        val cells = ObjectiveMarkerService.movingFloorCells(0.0, 65.0, 0.0, 4.0, CaptureShape.CIRCLE)
        assertTrue(cells.isNotEmpty())
        cells.forEach { assertTrue(hypot(it.x + 0.5, it.z + 0.5) <= 4.0); assertEquals(64, it.y) }
        // The middle of the circle is not part of the ring, and no square corner is.
        assertFalse(FloorCellAt(0, 0) in cells.map { FloorCellAt(it.x, it.z) })
        assertFalse(FloorCellAt(3, 3) in cells.map { FloorCellAt(it.x, it.z) })
    }

    @Test fun `shape names parse loosely and reject anything else`() {
        assertEquals(CaptureShape.CIRCLE, CaptureShape.parse(" Circle "))
        assertEquals(CaptureShape.SQUARE, CaptureShape.parse("square"))
        assertNull(CaptureShape.parse("hexagon"))
    }

    private data class FloorCellAt(val x: Int, val z: Int)
}
