package net.badgersmc.ek.infrastructure.bukkit

import org.bukkit.command.CommandSender

internal fun CommandSender.hasStartTier() =
    hasPermission("enthusiakoth.start.basic") || hasPermission("enthusiakoth.start.advanced")

/** Balanced contiguous rows; the physical slots are used for both rendering and routing clicks. */
internal fun centeredMenuSlots(count: Int, rowWidth: Int = 9, firstRow: Int = 0): List<Int> {
    if (count == 0) return emptyList()
    val rows = (count + rowWidth - 1) / rowWidth
    return buildList {
        for (row in 0 until rows) {
            val n = count / rows + if (row < count % rows) 1 else 0
            val start = (firstRow + row) * 9 + (9 - n) / 2
            addAll(start until start + n)
        }
    }
}

internal data class ArenaMenuLayout(
    val size: Int, val page: Int, val arenasBySlot: Map<Int, String>,
    val modeSlot: Int?, val previousSlot: Int?, val nextSlot: Int?,
) {
    companion object {
        fun create(sortedArenaIds: List<String>, requestedPage: Int, allowStart: Boolean): ArenaMenuLayout {
            val last = (sortedArenaIds.size - 1).coerceAtLeast(0) / 45
            val page = requestedPage.coerceIn(0, last)
            val shown = sortedArenaIds.drop(page * 45).take(45)
            val footer = ((shown.size + 8) / 9).coerceAtLeast(1) * 9
            return ArenaMenuLayout(footer + if (allowStart || last > 0) 9 else 0, page,
                centeredMenuSlots(shown.size).zip(shown).toMap(),
                (footer + 4).takeIf { allowStart }, footer.takeIf { page > 0 }, (footer + 8).takeIf { page < last })
        }
    }
}
