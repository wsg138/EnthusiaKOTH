package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.badgersmc.ek.application.BuildBlock
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.util.BoundingBox
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ArenaBuildSafetyTest {
    @Test fun `straddling both edges and jumping covers the third vertical cell`() {
        val cells = occupiedCells(BoundingBox(-0.2, 64.6, 0.8, 0.4, 66.4, 1.4))
        assertTrue(Cell(-1, 66, 1) in cells)
        assertTrue(Cell(0, 64, 0) in cells)
        assertFalse(Cell(1, 64, 0) in cells)
    }

    @Test fun `include tall fence beneath feet but exclude flush side contact`() {
        val cells = occupiedCells(BoundingBox(0.4, 64.0, 0.4, 1.0, 65.8, 1.0))
        assertTrue(Cell(0, 63, 0) in cells)
        assertFalse(Cell(1, 64, 0) in cells)
    }

    @Test fun `prefer a clear lift but move sideways when a column is blocked`() {
        val start = Cell(5, 64, -8)
        val side = Cell(4, 64, -8)
        val up = Cell(5, 66, -8)
        assertEquals(up, landing(start) { it == side || it == up })
        assertEquals(side, landing(start) { it == side })
    }

    @Test fun `no unchecked destination at the height limit`() {
        assertNull(landing(Cell(0, 64, 0)) { false })
    }

    @Test fun `cancelled lift restores only occupied cell until player moves`() = checkLift(false)

    @Test fun `edge overlap lifts to a centered safe spot and clears fall distance`() = checkLift(true)

    private fun checkLift(allowed: Boolean) {
        val world = mockk<World>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        val stone = mockk<Block>(relaxed = true)
        val air = mockk<Block>(relaxed = true)
        val caught = BuildBlock(0, 64, 0, "stone", "air")
        val other = caught.copy(x = 4)
        every { world.players } returns listOf(player)
        every { player.world } returns world
        every { player.gameMode } returns GameMode.SURVIVAL
        every { player.location } returns Location(world, 1.1, 64.0, 0.5, 90f, -10f)
        every { world.maxHeight } returns 320
        every { world.isChunkLoaded(0, 0) } returns true
        every { world.worldBorder.isInside(any()) } returns true
        every { world.getBlockAt(any<Int>(), any(), any()) } returns air
        every { world.getBlockAt(0, 64, 0) } returns stone
        every { stone.type } returns Material.STONE
        every { stone.blockData.isFaceSturdy(any(), any()) } returns true
        every { stone.boundingBox } returns BoundingBox(0.0, 64.0, 0.0, 1.0, 65.0, 1.0)
        every { air.isPassable } returns true
        every { air.type } returns Material.AIR
        var moved = false
        every { player.boundingBox } answers {
            val y = if (moved) 65.0 else 64.0
            BoundingBox(0.8, y, 0.2, 1.4, y + 1.8, 0.8)
        }
        every { player.teleport(any<Location>()) } answers {
            moved = allowed
            allowed
        }
        val snapshot = stone.state
        val written = mutableListOf<BuildBlock>()
        val deferred = placeSafely(world, listOf(caught, other)) { written.add(it) }
        if (allowed) {
            assertTrue(deferred.isEmpty())
            verify { player.teleport(match<Location> {
                it.x == 0.5 && it.y == 65.0 && it.z == 0.5 && it.yaw == 90f && it.pitch == -10f
            }) }
            verify { player.fallDistance = 0f }
            verify(exactly = 0) { snapshot.update(true, false) }
            return
        }
        assertEquals(listOf(caught), deferred)
        verify(exactly = 1) { snapshot.update(true, false) }
        assertEquals(deferred, placeSafely(world, deferred, retry = true) { fail<Unit>("still occupied") })
        verify(exactly = 1) { player.teleport(match<Location> { it.y == 65.0 }) }
        every { world.players } returns emptyList()
        assertTrue(placeSafely(world, deferred, retry = true) { written.add(it) }.isEmpty())
        assertEquals(listOf(caught, other, caught), written)
    }
}
