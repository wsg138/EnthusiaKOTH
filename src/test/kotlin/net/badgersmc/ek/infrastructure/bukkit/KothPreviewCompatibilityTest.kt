package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.ServicesManager
import org.enthusia.tags.TagService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KothPreviewCompatibilityTest {
    @Test fun `standalone KOTH retains guild samples when Tags classes are missing`() {
        // A null service alone cannot detect Kotlin linking a missing class at lambda construction.
        val type = KothPreview::class.java
        val isolated = object : ClassLoader(type.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith("org.enthusia.tags.")) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }

            fun loadPreview(): Class<*> {
                val bytes = type.getResourceAsStream("KothPreview.class")!!.use { it.readBytes() }
                return defineClass(type.name, bytes, 0, bytes.size)
            }
        }.loadPreview()
        val preview = isolated.getField("INSTANCE").get(null)
        val methods = isolated.methods.associateBy { it.name }
        val player = mockk<Player>(relaxed = true)
        val shown = mutableListOf<String>()
        val resume: () -> Unit = { error("Tags cannot schedule a return when absent") }
        val sample: (String) -> Unit = { shown.add(it) }
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getServicesManager() } returns mockk<ServicesManager>()
            methods.getValue("guild").invoke(preview, player, "united", resume, sample)
            methods.getValue("tag").invoke(preview, player, "koth_contender", resume)
            methods.getValue("cosmetic").invoke(preview, player, "koth_contender", 0, resume)
            assertEquals(listOf("united"), shown)
            verify(exactly = 1) { player.closeInventory() }
            verify(exactly = 2) { player.sendMessage(any<Component>()) }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }

    @Test fun `older Tags provider plays once without scheduling or retrying a started sample`() {
        val player = mockk<Player>(relaxed = true)
        val service = mockk<TagService>()
        val manager = mockk<ServicesManager>()
        val resume: () -> Unit = { error("No return on older Tags") }
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getServicesManager() } returns manager
            every { manager.load(TagService::class.java) } returns service
            every { service.previewKothCosmetic(player, "koth_contender", 0) } returns true
            every { service.previewMenu(player, any(), any(), any()) } throws NoSuchMethodError("previewMenu")
            KothPreview.cosmetic(player, "koth_contender", 0, resume)
            verify(exactly = 1) { service.previewKothCosmetic(player, "koth_contender", 0) }
            verify(exactly = 0) { player.sendMessage(any<Component>()) }

            every { service.previewMenu(player, any(), any(), any()) } answers {
                thirdArg<Runnable>().run()
                throw NoSuchMethodError("inside sample")
            }
            KothPreview.cosmetic(player, "koth_contender", 0, resume)
            verify(exactly = 2) { service.previewKothCosmetic(player, "koth_contender", 0) }
            verify(exactly = 1) { player.sendMessage(any<Component>()) }
        } finally {
            unmockkStatic(Bukkit::class)
        }
    }
}
