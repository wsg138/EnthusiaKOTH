package net.badgersmc.ek.domain

import io.mockk.every
import io.mockk.mockk
import net.badgersmc.ek.config.ArenaConfig
import net.badgersmc.ek.config.PositionConfig
import net.badgersmc.ek.infrastructure.display.ZoneBorderService
import org.bukkit.Location
import org.bukkit.World
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WinterFellFootprintTest {
    private val rows = listOf(
        "....###....", "..#######..", ".#########.", ".#########.", "###########",
        "###########", "###########", ".#########.", ".#########.", "..#######..", "....###....",
    )
    private val world = mockk<World>().also { every { it.name } returns "world" }
    private val footprint = requireNotNull(CaptureFootprint.parse(rows, 10.5, -10.5, 7.0))
    private val zone = CaptureZone(
        "winterfell", "world", Location(world, 3.5, 93.0, -17.5),
        Location(world, 17.5, 107.0, -3.5), 7.0, CaptureShape.CIRCLE, footprint,
    )

    @Test fun `only snow columns inside WinterFell's actual grate loop score`() {
        val floor = listOf(
            "....GGGGG....", "..GGGSSSGGG..", ".GGSSSSSSSGG.", ".GSSSSSSSSSG.",
            "GGSSSSSSSSSGG", "GSSSSSSSSSSSG", "GSSSSSSSSSSSG", "GSSSSSSSSSSSG",
            "GGSSSSSSSSSGG", ".GSSSSSSSSSG.", ".GGSSSSSSSGG.", "..GGGSSSGGG..", "....GGGGG....",
        )
        val points = ZoneBorderService.outlinePoints(zone, 100.1)
        var snow = 0
        var copper = 0
        var edges = 0
        fun on(x: Double, z: Double, y: Double = 100.0) = zone.contains(Location(world, x, y, z))
        floor.forEachIndexed { iz, row -> row.forEachIndexed { ix, type ->
            val x = 4.0 + ix
            val z = -17.0 + iz
            if (type == 'S') snow++
            if (type == 'G') copper++
            for (ox in listOf(.001, .5, .999)) for (oz in listOf(.001, .5, .999)) {
                assertEquals(type == 'S', on(x + ox, z + oz), "Floor cell at ${x + ox}, ${z + oz}")
            }
            if (type == 'S') for ((dx, dz) in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
                if (floor[iz + dz][ix + dx] == 'G') {
                    edges++
                    assertTrue(Triple(x + .5 + dx * .5, 100.1, z + .5 + dz * .5) in points)
                }
            }
        } }
        assertEquals(89, snow)
        assertEquals(48, copper)
        assertEquals(44, edges)
        assertEquals(88, points.size)
        assertFalse(on(10.5, -10.5, 107.001))
        assertFalse(on(10.5, -10.5, 92.999))
        assertFalse(zone.contains(Location(null, 10.5, 100.0, -10.5)))
    }

    @Test fun `staff preview traces the same footprint and never falls back on invalid geometry`() {
        val arena = ArenaConfig(center = PositionConfig(10.5, 100.0, -10.5), radius = 7.0,
            captureShape = "circle", captureFootprint = rows)
        assertEquals(ZoneBorderService.outlinePoints(zone, 100.1), ZoneBorderService.previewPoints(arena))
        assertTrue(ZoneBorderService.previewPoints(arena.copy(radius = 5.0)).isEmpty())
        assertTrue(ZoneBorderService.previewPoints(arena.copy(family = "moving")).isEmpty())
        assertEquals(ZoneBorderService.outlinePoints(CaptureShape.CIRCLE, 10.5, -10.5, 7.0, 100.1),
            ZoneBorderService.previewPoints(arena.copy(captureFootprint = null)))
    }

    @Test fun `malformed masks are rejected instead of falling back to a circle`() {
        assertNull(CaptureFootprint.parse(rows.drop(1), 10.5, -10.5, 7.0))
        assertNull(CaptureFootprint.parse(rows, 10.0, -10.5, 7.0))
        assertNull(CaptureFootprint.parse(rows, 10.5, -10.5, 5.0))
        assertNull(CaptureFootprint.parse(listOf("###", "#.#", "###"), 10.5, -10.5, 7.0))
        assertNull(CaptureFootprint.parse(listOf(true), 10.5, -10.5, 7.0))
    }
}
