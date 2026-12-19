package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.BuildBlock
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.BlockState
import org.bukkit.block.BlockFace
import org.bukkit.block.BlockSupport
import org.bukkit.entity.Player
import org.bukkit.util.BoundingBox
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal data class Cell(val x: Int, val y: Int, val z: Int)

internal fun occupiedCells(box: BoundingBox): Set<Cell> = buildSet {
    // A fence or wall can extend above its own block. Exact contact is checked after placement.
    for (x in floor(box.minX).toInt() until ceil(box.maxX).toInt())
        for (z in floor(box.minZ).toInt() until ceil(box.maxZ).toInt())
            for (y in floor(box.minY).toInt() - 1 until ceil(box.maxY).toInt())
                add(Cell(x, y, z))
}

internal fun landing(start: Cell, safe: (Cell) -> Boolean): Cell? {
    for (radius in 0..3) for (dy in 0..12) {
        for (dx in -radius..radius) for (dz in -radius..radius) {
            if (maxOf(abs(dx), abs(dz)) != radius) continue
            val cell = Cell(start.x + dx, start.y + dy, start.z + dz)
            if (safe(cell)) return cell
        }
    }
    return null
}

private val unsafe = setOf(
    Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CACTUS,
    Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.POWDER_SNOW, Material.SWEET_BERRY_BUSH,
    Material.WATER, Material.WITHER_ROSE, Material.POINTED_DRIPSTONE,
)

private fun relocate(player: Player, world: World) {
    val from = player.location
    val box = player.boundingBox
    val width = maxOf(0.3, box.widthX / 2, box.widthZ / 2)
    val height = maxOf(1.8, box.height)
    fun target(c: Cell) = Location(world, c.x + 0.5, c.y.toDouble(), c.z + 0.5, from.yaw, from.pitch)
    val destination = landing(Cell(from.blockX, from.blockY, from.blockZ)) { c ->
        if (c.y <= world.minHeight || c.y + height > world.maxHeight ||
            !world.isChunkLoaded(c.x shr 4, c.z shr 4)) return@landing false
        val floor = world.getBlockAt(c.x, c.y - 1, c.z)
        if (floor.type in unsafe || floor.isPassable ||
            !floor.blockData.isFaceSturdy(BlockFace.UP, BlockSupport.CENTER) ||
            floor.boundingBox.maxY != c.y.toDouble()) return@landing false
        val at = target(c)
        if (!world.worldBorder.isInside(at)) return@landing false
        for (y in c.y until ceil(c.y + height).toInt()) {
            val block = world.getBlockAt(c.x, y, c.z)
            if (!block.isPassable || block.type in unsafe) return@landing false
        }
        !player.wouldCollideUsing(BoundingBox(at.x - width, at.y, at.z - width, at.x + width, at.y + height, at.z + width))
    } ?: return
    if (player.teleport(target(destination))) player.fallDistance = 0f
}

/** Apply one synchronous batch. Only snapshot blocks within reach of a body, even for a full restore. */
internal fun placeSafely(
    world: World,
    batch: List<BuildBlock>,
    retry: Boolean = false,
    place: (BuildBlock) -> Unit,
): List<BuildBlock> {
    if (batch.isEmpty()) return emptyList()
    val players = world.players.filter { !it.isDead && it.gameMode != GameMode.SPECTATOR }
    val occupied = players.flatMapTo(hashSetOf()) { occupiedCells(it.boundingBox) }
    if (occupied.isEmpty()) {
        batch.forEach(place)
        return emptyList()
    }
    val before = mutableMapOf<Cell, Pair<BuildBlock, BlockState>>()
    val deferred = mutableListOf<BuildBlock>()
    for (block in batch) {
        val cell = Cell(block.x, block.y, block.z)
        if (cell in occupied) {
            // Never repeatedly fire teleport events against a veto.
            if (retry) {
                deferred += block
                continue
            }
            before[cell] = block to world.getBlockAt(cell.x, cell.y, cell.z).state
        }
        place(block)
    }
    if (before.isEmpty()) return deferred

    fun collisions(player: Player): List<Cell> {
        if (player.world != world) return emptyList()
        val body = player.boundingBox
        return occupiedCells(body).filter { cell ->
            if (cell !in before) return@filter false
            val block = world.getBlockAt(cell.x, cell.y, cell.z)
            !block.isPassable && block.boundingBox.overlaps(body)
        }
    }
    for (player in players) {
        if (collisions(player).isEmpty()) continue
        relocate(player, world)
        // A listener can cancel or redirect the teleport. Verify the actual position.
        for (cell in collisions(player)) {
            val (block, snapshot) = before.remove(cell) ?: continue
            snapshot.update(true, false)
            deferred += block
        }
    }
    return deferred
}
