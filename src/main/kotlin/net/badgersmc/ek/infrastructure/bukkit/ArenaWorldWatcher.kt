package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.config.ArenaConfig
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.server.ServerLoadEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.plugin.java.JavaPlugin

/**
 * Picks up arenas whose world was not loaded yet when KOTH enabled. World plugins such as Multiverse can load their
 * worlds after KOTH, which used to leave those arenas missing until someone ran /ekoth reload.
 */
class ArenaWorldWatcher(
    private val plugin: JavaPlugin,
    private val configured: () -> Map<String, ArenaConfig>,
    private val loaded: () -> Set<String>,
    private val addArenas: () -> Set<String>,
) : Listener {
    private var pending = false

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldLoad(event: WorldLoadEvent) {
        if (waitingFor(event.world.name, configured(), loaded()).isNotEmpty()) later()
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onServerLoad(@Suppress("UNUSED_PARAMETER") event: ServerLoadEvent) {
        if (waiting(configured(), loaded()).isNotEmpty()) later()
    }

    /** One tick later, so several worlds loading together lead to one refresh. */
    private fun later() {
        if (pending) return
        pending = true
        plugin.server.scheduler.runTask(plugin, Runnable {
            pending = false
            val added = addArenas()
            if (added.isNotEmpty()) plugin.logger.info("Loaded arena(s) ${added.sorted().joinToString()} now that their world has loaded")
        })
    }

    companion object {
        /** Enabled arenas that are not loaded yet. */
        fun waiting(configured: Map<String, ArenaConfig>, loaded: Set<String>): Set<String> =
            configured.filter { (id, arena) -> arena.enabled && id !in loaded }.keys

        /** Enabled arenas not loaded yet that live in [world]. */
        fun waitingFor(world: String, configured: Map<String, ArenaConfig>, loaded: Set<String>): Set<String> =
            waiting(configured, loaded).filterTo(mutableSetOf()) { configured.getValue(it).world == world }
    }
}
