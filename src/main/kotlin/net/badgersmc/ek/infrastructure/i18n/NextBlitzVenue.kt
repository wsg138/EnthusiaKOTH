package net.badgersmc.ek.infrastructure.i18n

import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.ArenaName
import net.badgersmc.ek.domain.KothArena
import net.kyori.adventure.text.Component
import kotlin.math.floor

/** Use the existing <next> placeholder; no new language keys or implicit teleport. */
internal fun nextBlitzVenue(id: String, loaded: KothArena?, cfg: EnthusiaKothConfig): Component {
    if (cfg.schedule.weekly == null) return (loaded?.name ?: id).arenaComponent()
    val saved = cfg.arenas[id]
    val label = (loaded?.name ?: ArenaName.resolve(id, saved?.displayName)).arenaComponent()
    val world = loaded?.zone?.worldName ?: saved?.world ?: return label
    val center = loaded?.zone?.let { listOf(it.centerX, it.objectiveY, it.centerZ) }
        ?: saved?.center?.let { listOf(it.x, it.y, it.z) } ?: return label
    val xyz = center.joinToString(", ") { floor(it).toInt().toString() }
    return label.append(Component.text(" ($world: $xyz)"))
}
