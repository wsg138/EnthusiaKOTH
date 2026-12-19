package net.badgersmc.ek.application

import org.bukkit.GameMode
import org.bukkit.entity.Player

internal fun Player.subjectToHillVisibility() =
    (gameMode == GameMode.SURVIVAL || gameMode == GameMode.ADVENTURE) &&
        getMetadata("vanished").none { it.asBoolean() }

/** One effect per player across overlapping hills. Server ticks match potion time, including lag. */
internal class HillInvisibility<T> {
    private data class Saved<T>(val effect: T, val duration: Int, val start: Int)
    private val held = mutableMapOf<java.util.UUID, Saved<T>>()

    fun players() = held.keys.toList()

    fun save(id: java.util.UUID, effect: T, duration: Int, now: Int) {
        held[id] = Saved(effect, duration, now)
    }

    fun discard(id: java.util.UUID) { held.remove(id) }

    fun take(id: java.util.UUID, now: Int): Pair<T, Int>? {
        val saved = held.remove(id) ?: return null
        if (saved.duration == -1) return saved.effect to -1
        val elapsed = now - saved.start
        if (elapsed !in 0 until saved.duration) return null
        return saved.effect to (saved.duration - elapsed)
    }
}

internal fun Player.hasInvisibility() = activePotionEffects.any { it.type.key.key == "invisibility" }

internal fun Player.removeHillInvisibility(): org.bukkit.potion.PotionEffect? {
    val effect = activePotionEffects.firstOrNull { it.type.key.key == "invisibility" } ?: return null
    removePotionEffect(effect.type)
    // Another plugin can cancel removal. Never grant a second copy on exit.
    return effect.takeUnless { hasPotionEffect(it.type) }
}
