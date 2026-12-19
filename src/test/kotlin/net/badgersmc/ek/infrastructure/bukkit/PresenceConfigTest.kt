package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.every
import io.mockk.mockk
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PresenceConfigTest {
    @Test fun `bundled defaults do not silently migrate an existing server`() {
        val config = YamlConfiguration()
        config.set("config-version", 8)
        config.addDefault("presence-scoring.enabled", true)
        val plugin = mockk<JavaPlugin>(relaxed = true)
        every { plugin.config } returns config
        val loader = ConfigLoader(plugin)
        assertFalse(loader.load().presenceScoring)
        config.set("presence-scoring.enabled", true)
        assertTrue(loader.load().presenceScoring)
        config.set("presence-scoring.enabled", false)
        assertFalse(loader.load().presenceScoring)
    }
}
