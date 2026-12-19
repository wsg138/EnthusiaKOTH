package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.badgersmc.ek.application.CosmeticTrack
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.logging.Logger

class CosmeticTrackSettingsTest {
    @TempDir lateinit var folder: File

    @Test fun sharedNeedsAnExplicitOptInAndMisspellingsNeverLowerRequirements() {
        val plugin = mockk<JavaPlugin>()
        every { plugin.dataFolder } returns folder
        every { plugin.logger } returns Logger.getAnonymousLogger()
        val file = folder.resolve("progression.yml")
        val config = checkNotNull(javaClass.getResourceAsStream("/progression.yml")).bufferedReader().use { it.readText() }
        fun read(scope: String?, on: Boolean = true) = config
            .replace("cosmetic-track: false", "cosmetic-track: $on")
            .replace("cosmetic-arena-scope: DISTINCT", scope?.let { "cosmetic-arena-scope: $it" }.orEmpty())
            .let { file.writeText(it); ProgressionSettings(plugin).policy() }
        assertEquals(listOf(1, 2, 3), read(null).releaseChallenges.map { it.arenas })
        assertEquals(listOf(1, 2, 3), read("DISTINCT").releaseChallenges.map { it.arenas })
        assertEquals(listOf(1, 1, 1), read("shared").releaseChallenges.map { it.arenas })
        assertFalse(read("SHARED", false).enabled)
        assertFalse(read("SHARE").enabled)
        assertFalse(read("true").enabled)
    }

    @Test fun defaultsAreOffAndOptInDoesNotRewriteOrReplaceTheOriginalMode() {
        val plugin=mockk<JavaPlugin>()
        every { plugin.dataFolder } returns folder
        every { plugin.logger } returns Logger.getAnonymousLogger()
        val file=folder.resolve("progression.yml")
        val original=checkNotNull(javaClass.getResourceAsStream("/progression.yml")).bufferedReader().use { it.readText() }
        file.writeText(original)
        val settings=ProgressionSettings(plugin)
        val initial=settings.policy()
        assertFalse(initial.enabled)
        assertFalse(initial.cosmeticTrack)
        val companion=original.replace("cosmetic-track: false","cosmetic-track: true")
        file.writeText(companion)
        settings.reload()
        assertEquals(CosmeticTrack.optIn(initial),settings.policy())
        assertEquals(companion,file.readText())
        file.writeText(companion.replaceFirst("enabled: false","enabled: true").replace("pool-cents: 0","pool-cents: 111"))
        settings.reload()
        assertTrue(settings.policy().enabled)
        assertFalse(settings.policy().cosmeticTrack)
        assertEquals(111L,settings.policy().poolCents)
        file.writeText(original)
        settings.reload()
        assertEquals(initial,settings.policy())
    }
}
