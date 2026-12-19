package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.badgersmc.ek.application.ProgressionClaim
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.PluginManager
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class ProgressionPackagePagingTest {
    @Test fun `claims reach every package through real callbacks without bypassing confirmation`() {
        mockkStatic(Bukkit::class)
        mockkObject(MenuStyle)
        try {
            val player = mockk<Player>(relaxed = true)
            val id = UUID.randomUUID()
            every { player.uniqueId } returns id
            val store = mockk<SqlProgressionStore>(relaxed = true)
            val claim = ProgressionClaim("claim", id, "CHOICE", "", 0, "PENDING", "")
            every { store.playerClaims(id) } returns listOf(claim)
            every { store.options("claim", id) } returns (0..22).map { "package$it" }
            val plugins = mockk<PluginManager>(relaxed = true)
            every { Bukkit.getPluginManager() } returns plugins
            every { plugins.getPlugin("EnthusiaTags") } returns null
            val held = slot<InventoryHolder>()
            every { Bukkit.createInventory(capture(held), any<Int>(), any<Component>()) } answers { mockk<Inventory>(relaxed = true) }
            every { MenuStyle.item(any<Material>(), any(), any(), any()) } returns mockk<ItemStack>(relaxed = true)
            every { MenuStyle.fill(any()) } just Runs
            val ui = ProgressionController(store, mockk(), mockk(), mockk(),
                { error("unused") }, { error("unused") }, mockk(), mockk(), mockk<JavaPlugin>(relaxed = true))
            fun menu() = held.captured as ProgressionMenu
            fun click(slot: Int) = menu().actions.getValue(slot).invoke()

            ui.command(player, arrayOf("claims"))
            assertEquals(setOf(19, 45, 53), menu().actions.keys)
            click(19)
            assertNotNull(menu().actions[51])
            click(51)
            assertEquals(setOf(19, 20, 45, 47, 53), menu().actions.keys)
            click(20)
            assertEquals(setOf(11, 15), menu().actions.keys)
            click(15)
            assertNotNull(menu().actions[47], "Go back should retain the second page")
            click(47)
            click(51)
            click(20)
            verify(exactly = 0) { store.choose(any(), any(), any()) }
            click(11)
            verify(exactly = 1) { store.choose("claim", id, "package22") }
            assertEquals(setOf(19, 45, 53), menu().actions.keys)
        } finally {
            unmockkAll()
        }
    }
}
