package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.config.ArenaConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArenaWorldWatcherTest {
    private val configured = mapOf(
        "capture" to ArenaConfig(world = "world"),
        "koth1" to ArenaConfig(world = "Builders_Hub"),
        "koth2" to ArenaConfig(world = "Builders_Hub"),
        "old" to ArenaConfig(enabled = false, world = "Builders_Hub"),
    )

    @Test
    fun `arenas in a world that loaded late are waiting`() {
        assertEquals(setOf("koth1", "koth2"), ArenaWorldWatcher.waiting(configured, setOf("capture")))
        assertEquals(setOf("koth1", "koth2"), ArenaWorldWatcher.waitingFor("Builders_Hub", configured, setOf("capture")))
    }

    @Test
    fun `a world nobody waits for changes nothing`() {
        assertEquals(emptySet<String>(), ArenaWorldWatcher.waitingFor("mapart_museum", configured, setOf("capture")))
        assertEquals(emptySet<String>(), ArenaWorldWatcher.waitingFor("Builders_Hub", configured, setOf("capture", "koth1", "koth2")))
    }

    @Test
    fun `disabled arenas never wait`() {
        assertEquals(emptySet<String>(), ArenaWorldWatcher.waiting(configured, setOf("capture", "koth1", "koth2")))
    }
}
