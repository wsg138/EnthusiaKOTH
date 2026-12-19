package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.badgersmc.ek.application.StartService
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.TeamMode
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ArenaStartAccessTest {
    private val plugin = mockk<JavaPlugin>(relaxed = true)
    private val starts = mockk<StartService>()
    private val cfg = mockk<EnthusiaKothConfig>(relaxed=true)
    private val arena = mockk<KothArena>(relaxed = true)
    private val cmd = KothCommand(plugin, { cfg }, mockk(relaxed=true), mockk(), mockk(), mockk(), mockk(), starts,
        mockk(relaxed=true), { mapOf("capture" to arena) }, {}, {}, { _,_,_ -> "" }, { _,_ -> "" }, { _,_ -> "" }, { emptyList() })

    @Test fun `the koth home restores the original seven slots and gates the arena route`() {
        mockkStatic(Bukkit::class)
        mockkObject(MenuStyle)
        try {
            val top = mockk<Inventory>(relaxed=true)
            val held = slot<InventoryHolder>()
            every { Bukkit.createInventory(capture(held), any<Int>(), any<Component>()) } returns top
            every { Bukkit.getPluginManager() } returns mockk(relaxed=true) { every { getPlugin("EnthusiaTags") } returns null }
            val icons = mutableMapOf<Int,Material>()
            every { MenuStyle.item(any(),any(),any(),any()) } answers {
                val material = firstArg<Material>()
                mockk<ItemStack> { every { type } returns material }
            }
            every { MenuStyle.fill(any()) } just Runs
            every { top.setItem(any(), any()) } answers { icons[firstArg()] = secondArg<ItemStack>().type }
            val ui = ProgressionController(mockk(relaxed=true),mockk(),mockk(),mockk(),{cfg},{emptyMap()},mockk(),mockk(),plugin)
            val routed = KothCommand(plugin, {cfg}, mockk(),mockk(),mockk(),mockk(),mockk(),starts,mockk(relaxed=true),
                {emptyMap()}, {}, {}, { _,_,_ -> "" }, { _,_ -> "" }, { _,_ -> "" }, { emptyList() }, progression=ui)
            val p = mockk<Player>(relaxed=true)
            every { p.hasPermission("enthusiakoth.command") } returns true
            every { cfg.manualStart.enabled } returns true
            val command = mockk<Command>()
            for ((tier, enabled, retainTier) in listOf(Triple(false,true,false), Triple(true,true,true), Triple(true,false,true),
                Triple(true,true,false), Triple(false,true,true))) {
                clearMocks(p, answers=false, recordedCalls=true)
                every { p.hasPermission("enthusiakoth.start.basic") } returns tier
                every { cfg.manualStart.enabled } returns enabled
                icons.clear()
                routed.onCommand(p,command,"koth",emptyArray())
                val menu = held.captured as ProgressionMenu
                assertEquals(mapOf(10 to Material.DIAMOND_SWORD, 11 to Material.CHEST, 12 to Material.BOOK,
                    13 to Material.OAK_SIGN, 14 to Material.BEACON, 15 to Material.CLOCK,
                    16 to Material.GOLD_INGOT, 22 to Material.BARRIER), icons)
                every { p.hasPermission("enthusiakoth.start.basic") } returns retainTier
                menu.actions.getValue(14).invoke()
                val expected = if (tier && enabled && retainTier) "ekoth gui" else "ekoth gui view"
                verify(exactly=1) { p.performCommand(expected) }
                verify(exactly=1) { p.performCommand(any()) }
            }
        } finally { unmockkObject(MenuStyle); unmockkStatic(Bukkit::class) }
    }
    @Test fun `start command denies both an ordinary player and a non-console sender lacking a grant`() {
        val command = mockk<Command>()
        for (sender in listOf(mockk<Player>(relaxed=true), mockk<CommandSender>(relaxed=true))) {
            cmd.onCommand(sender, command, "koth", arrayOf("start", "capture"))
        }
        verify(exactly=0) { starts.start(any()) }
    }

    @Test fun `role-specific layouts keep rows compact and route only the displayed arena IDs`() {
        val ids = (1..59).map { "arena-%02d".format(it) }
        val reader = ArenaMenuLayout.create(ids.take(3), 0, false)
        assertEquals(mapOf(3 to ids[0], 4 to ids[1], 5 to ids[2]), reader.arenasBySlot)
        assertEquals(9, reader.size)
        assertNull(reader.modeSlot)
        val staff = ArenaMenuLayout.create(ids.take(3), 0, true)
        assertEquals(reader.arenasBySlot, staff.arenasBySlot)
        assertEquals(13, staff.modeSlot)
        for (allow in listOf(false,true)) {
            val first = ArenaMenuLayout.create(ids, 0, allow)
            val last = ArenaMenuLayout.create(ids, 50, allow)
            assertEquals(ids, (first.arenasBySlot.values + last.arenasBySlot.values))
            assertNotNull(first.nextSlot); assertNull(first.previousSlot)
            assertNull(last.nextSlot); assertNotNull(last.previousSlot)
            for (page in listOf(first,last)) {
                val occupied = page.arenasBySlot.keys + listOfNotNull(page.modeSlot,page.previousSlot,page.nextSlot)
                assertEquals(page.arenasBySlot.size + listOfNotNull(page.modeSlot,page.previousSlot,page.nextSlot).size, occupied.size)
                assertTrue(occupied.all { it in 0 until page.size }); assertTrue(page.size <= 54)
                assertEquals(allow, page.modeSlot != null)
            }
        }
        assertEquals(listOf(10,11,12,13,14,15,16), centeredMenuSlots(7,7,1))
        assertEquals(listOf(11,12,13,14,20,21,22,23), centeredMenuSlots(8,7,1))
    }

    @Test fun `a read-only arena card cannot turn into a start button on a stale view`() {
        val player = mockk<Player>(relaxed=true)
        every { player.hasPermission(any<String>()) } returns true
        every { cfg.manualStart.enabled } returns true
        val layout = ArenaMenuLayout.create(listOf("capture"),0,false)
        cmd.handleGuiClick(player, layout.arenasBySlot.keys.single(), KothGuiHolder(layout,false))
        verify(exactly=0) { plugin.server.scheduler.runTask(plugin,any<Runnable>()) }
    }

    @Test fun `revoking a tier between confirmation and the next tick prevents the start`() {
        val player = mockk<Player>(relaxed=true)
        val holder = KothStartConfirmHolder("capture",TeamMode.SOLO)
        every { cfg.manualStart.enabled } returns true
        every { player.hasPermission("enthusiakoth.start.basic") } returns true
        every { player.openInventory.topInventory.holder } returns holder
        every { player.isOnline } returns true
        val task = slot<Runnable>()
        every { plugin.server.scheduler.runTask(plugin,capture(task)) } returns mockk()
        cmd.handleConfirmClick(player,KothStartConfirmHolder.START_SLOT,holder)
        every { player.hasPermission("enthusiakoth.start.basic") } returns false
        task.captured.run()
        verify(exactly=0) { starts.start(any()) }
        verify(exactly=1) { player.closeInventory() }
    }
}
