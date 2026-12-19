package net.badgersmc.ek.domain

import kotlin.math.floor

/** A bounded solid mask of whole Minecraft block columns and their exposed edges. */
class CaptureFootprint private constructor(
    private val cells: Set<Cell>,
    internal val outline: List<Pair<Double, Double>>,
) {
    private data class Cell(val x: Int, val z: Int) {
        fun neighbors() = listOf(Cell(x, z - 1), Cell(x + 1, z), Cell(x, z + 1), Cell(x - 1, z))
    }

    fun covers(x: Double, z: Double): Boolean = x.isFinite() && z.isFinite() &&
        Cell(floor(x).toInt(), floor(z).toInt()) in cells

    companion object {
        /**
         * Z increases with each row and X with each character. The middle cell sits at the arena centre.
         * Each row/column must be a solid run: prevents holes and stray islands in the intended ring.
         */
        fun parse(rows: List<*>, centerX: Double, centerZ: Double, radius: Double): CaptureFootprint? {
            if (rows.size !in 1..31 || rows.size % 2 != 1 ||
                !centerX.isFinite() || !centerZ.isFinite() || !radius.isFinite() || radius <= 0.0) return null
            if (centerX != floor(centerX) + 0.5 || centerZ != floor(centerZ) + 0.5) return null
            val pattern = rows.map { it as? String ?: return null }
            val width = pattern.first().length
            if (width !in 1..31 || width % 2 != 1 ||
                pattern.any { it.length != width || !it.matches(Regex("\\.*#+\\.*")) }) return null
            if (pattern[pattern.size / 2][width / 2] != '#') return null
            if ((0 until width).any { col -> !pattern.joinToString("") { it[col].toString() }.matches(Regex("\\.*#+\\.*")) }) return null
            if (pattern.zipWithNext().any { (a,b) -> a.indices.none { a[it] == '#' && b[it] == '#' } }) return null
            val originX = floor(centerX).toInt() - width / 2
            val originZ = floor(centerZ).toInt() - pattern.size / 2
            val cells = buildSet {
                pattern.forEachIndexed { z, row ->
                    row.forEachIndexed { x, mark -> if (mark == '#') add(Cell(originX + x, originZ + z)) }
                }
            }
            if (cells.any { cell -> cell.x < centerX - radius || cell.x + 1 > centerX + radius ||
                cell.z < centerZ - radius || cell.z + 1 > centerZ + radius }) return null
            val outline = buildSet {
                cells.forEach { cell ->
                    val x = cell.x.toDouble()
                    val z = cell.z.toDouble()
                    val adjacent = cell.neighbors()
                    if (adjacent[0] !in cells) { add(x to z); add(x + 0.5 to z); add(x + 1.0 to z) }
                    if (adjacent[1] !in cells) { add(x + 1.0 to z); add(x + 1.0 to z + 0.5); add(x + 1.0 to z + 1.0) }
                    if (adjacent[2] !in cells) { add(x to z + 1.0); add(x + 0.5 to z + 1.0); add(x + 1.0 to z + 1.0) }
                    if (adjacent[3] !in cells) { add(x to z); add(x to z + 0.5); add(x to z + 1.0) }
                }
            }
            // Refuse masks whose exact half-block trace would exceed the particle ceiling.
            if (outline.size > 160) return null
            return CaptureFootprint(cells, outline.toList())
        }
    }
}
