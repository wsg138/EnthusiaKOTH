package net.badgersmc.ek.infrastructure.bukkit

/** Presentation only. Callbacks still point to the provider-owned record, not a client-supplied index. */
internal object ProgressionLayout {
    val slots = (2..4).flatMap { row -> (1..7).map { column -> row * 9 + column } }

    fun pages(count: Int): Int = if (count <= 0) 1 else 1 + (count - 1) / slots.size

    fun page(requested: Int, count: Int): Int = requested.coerceIn(0, pages(count) - 1)

    fun <T : Any> actions(all: Map<Int, T>, requested: Int, count: Int): Map<Int, T> {
        val start = page(requested, count) * slots.size
        return slots.take((count - start).coerceAtLeast(0)).mapIndexedNotNull { offset, slot ->
            all[start + offset]?.let { slot to it }
        }.toMap()
    }
}
