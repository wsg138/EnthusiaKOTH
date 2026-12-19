package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.badgersmc.ek.application.*
import net.badgersmc.ek.config.ArenaConfig
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ItemMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.*
import java.util.UUID

class ArenaSetupControllerTest {
    private val plugin = mockk<JavaPlugin>(relaxed = true)
    private val player = mockk<Player>(relaxed = true)
    private val service = mockk<ArenaSetupService>(relaxed = true)
    private val lang = mockk<LangService>(relaxed = true)
    private val id = UUID.randomUUID()
    private val key = NamespacedKey("enthusiakoth", "arena-setup-wand")
    private lateinit var ui: ArenaSetupController
    @BeforeEach fun setup() {
        every { plugin.name } returns "EnthusiaKOTH"
        every { plugin.namespace() } returns "enthusiakoth"
        every { player.uniqueId } returns id
        every { player.hasPermission("enthusiakoth.admin") } returns false
        every { lang.msg(any(), *anyVararg()) } answers { Component.text(firstArg<String>()) }
        ui = ArenaSetupController(plugin, service, { error("unauthorized storage read") }, {}, lang)
    }
    @AfterEach fun cleanup() = unmockkAll()
    private fun tagged(): ItemStack {
        val item = mockk<ItemStack>(); val meta = mockk<ItemMeta>(relaxed = true)
        every { item.itemMeta } returns meta
        every { meta.persistentDataContainer.get(key, PersistentDataType.STRING) } returns id.toString()
        every { meta.persistentDataContainer.has(key, PersistentDataType.STRING) } returns true
        return item
    }
    @Test fun `nonstaff cannot open create or receive wand`() {
        ui.open(player); ui.create(player, "hill"); ui.giveWand(player)
        verify(exactly = 0) { service.begin(any(), any(), any(), any()) }
        verify(exactly = 0) { player.openInventory(any<Inventory>()) }
    }
    @Test fun `all inventory clicks including bottom shift clicks cancelled`() {
        val event = mockk<InventoryClickEvent>(relaxed = true)
        every { event.view.topInventory.holder } returns ArenaSetupHolder(id, null)
        every { event.whoClicked } returns player
        ui.click(event)
        verify { event.isCancelled = true }; verify(exactly = 0) { plugin.server.scheduler.runTask(plugin, any<Runnable>()) }
    }
    @Test fun `menu ownership checked before scheduling action`() {
        every { player.hasPermission("enthusiakoth.admin") } returns true
        val event = mockk<InventoryClickEvent>(relaxed = true)
        every { event.view.topInventory.holder } returns ArenaSetupHolder(UUID.randomUUID(), null)
        every { event.whoClicked } returns player
        ui.click(event); verify(exactly = 0) { plugin.server.scheduler.runTask(plugin, any<Runnable>()) }
    }
    @Test fun `permission revoked between click and next tick prevents actions`() {
        var permitted = true
        every { player.hasPermission("enthusiakoth.admin") } answers { permitted }
        every { player.isOnline } returns true
        val event = mockk<InventoryClickEvent>(relaxed = true)
        val top = mockk<Inventory>(relaxed = true); val holder = ArenaSetupHolder(id, null, listOf("hill"))
        every { top.holder } returns holder
        every { event.view.topInventory } returns top
        every { player.openInventory.topInventory } returns top
        every { event.clickedInventory } returns top
        every { event.whoClicked } returns player
        every { event.rawSlot } returns 0
        val task = slot<Runnable>()
        every { plugin.server.scheduler.runTask(plugin, capture(task)) } returns mockk(relaxed = true)
        ui.click(event); permitted = false; task.captured.run()
        verify(exactly = 0) { service.begin(any(), any(), any(), any()) }
    }
    @Test fun `dragging into editor cannot move items`() {
        val event = mockk<InventoryDragEvent>(relaxed = true)
        every { event.view.topInventory.holder } returns ArenaSetupHolder(id, null)
        ui.drag(event); verify { event.isCancelled = true }
    }
    @Test fun `tagged tool cannot interact after losing permission`() {
        val event = mockk<PlayerInteractEvent>(relaxed = true)
        every { event.item } returns tagged(); every { event.player } returns player
        ui.interact(event); verify { event.isCancelled = true }
        verify(exactly = 0) { service.selectBoundary(any(), any(), any(), any()) }
    }
    @Test fun `ordinary tool is untouched`() {
        val event = mockk<PlayerInteractEvent>(relaxed = true)
        val item = mockk<ItemStack>(); every { item.itemMeta } returns null; every { event.item } returns item
        ui.interact(event); verify(exactly = 0) { event.isCancelled = any() }
    }
    @Test fun `tagged setup tool cannot break blocks or be dropped`() {
        every { player.inventory.itemInMainHand } returns tagged()
        val breaking = mockk<BlockBreakEvent>(relaxed = true); every { breaking.player } returns player
        ui.breakBlock(breaking); verify { breaking.isCancelled = true }
        val dropping = mockk<PlayerDropItemEvent>(relaxed = true); every { dropping.itemDrop.itemStack } returns tagged()
        ui.drop(dropping); verify { dropping.isCancelled = true }
    }
    @Test fun `hidden timing and review controls cannot mutate retained drafts`() {
        every { player.hasPermission("enthusiakoth.admin") } returns true
        every { player.isOnline } returns true
        val draft = ArenaSetupDraft("hill", "revision", false, ArenaConfig(durationSeconds = 300), true)
        val field = ArenaSetupController::class.java.getDeclaredField("drafts").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val retained = field.get(ui) as MutableMap<UUID, ArenaSetupDraft>
        retained[id] = draft
        val before = draft.arena
        // Each slot is a control on another page (or Mode, which only a new arena may change), so it must do nothing here.
        for ((page, hidden) in listOf(ArenaSetupPage.AREA to 25, ArenaSetupPage.REVIEW to 25, ArenaSetupPage.RULES to 26, ArenaSetupPage.REVIEW to 8, ArenaSetupPage.RULES to 8, ArenaSetupPage.REVIEW to 19)) {
            val holder = ArenaSetupHolder(id, draft, editorPage = page)
            val top = mockk<Inventory>(relaxed = true)
            val event = mockk<InventoryClickEvent>(relaxed = true)
            every { top.holder } returns holder
            every { player.openInventory.topInventory } returns top
            every { event.view.topInventory } returns top
            every { event.clickedInventory } returns top
            every { event.whoClicked } returns player
            every { event.rawSlot } returns hidden
            every { plugin.server.scheduler.runTask(plugin, any<Runnable>()) } answers { secondArg<Runnable>().run(); mockk(relaxed = true) }
            ui.click(event)
            Assertions.assertEquals(before, draft.arena)
        }
        verify(exactly = 0) { service.save(any()) }
        verify(exactly = 0) { player.openInventory(any<Inventory>()) }
    }

    private fun retain(draft: ArenaSetupDraft) {
        val field = ArenaSetupController::class.java.getDeclaredField("drafts").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(ui) as MutableMap<UUID, ArenaSetupDraft>)[id] = draft
    }
    private fun request(draft: ArenaSetupDraft) {
        every { player.hasPermission("enthusiakoth.admin") } returns true
        every { player.isOnline } returns true
        retain(draft)
        val top = mockk<Inventory>(relaxed = true)
        val holder = ArenaSetupHolder(id, draft)
        every { top.holder } returns holder
        every { player.openInventory.topInventory } returns top
        val click = mockk<InventoryClickEvent>(relaxed = true)
        every { click.view.topInventory } returns top
        every { click.clickedInventory } returns top
        every { click.whoClicked } returns player
        every { click.rawSlot } returns 8
        every { plugin.server.scheduler.runTask(plugin, any<Runnable>()) } answers { secondArg<Runnable>().run(); mockk(relaxed = true) }
        ui.click(click)
        verify { player.closeInventory() }
        verify { lang.msg("setup.display-name-prompt", *anyVararg()) }
    }
    private fun reply(): io.papermc.paper.event.player.AsyncChatEvent = mockk<io.papermc.paper.event.player.AsyncChatEvent>(relaxed = true).also {
        every { it.player } returns player
        every { it.message() } returns Component.text("Crimson Summit")
    }
    @Test fun `private name reply cannot mutate a replaced draft`() {
        val original = ArenaSetupDraft("hill", "revision", false, ArenaConfig(), true)
        request(original)
        retain(original.copy(id = "other"))
        val chat = reply(); ui.chat(chat)
        verify { chat.isCancelled = true }
        verify(exactly = 0) { service.setName(any(), any()) }
    }
    @Test fun `revoked permission blocks queued private name reply`() {
        request(ArenaSetupDraft("hill", "revision", false, ArenaConfig(), true))
        val task = slot<Runnable>()
        every { plugin.server.scheduler.runTask(plugin, capture(task)) } returns mockk(relaxed = true)
        val chat = reply(); ui.chat(chat)
        every { player.hasPermission("enthusiakoth.admin") } returns false
        task.captured.run()
        verify { chat.isCancelled = true }
        verify(exactly = 0) { service.setName(any(), any()) }
    }
    @Test fun `expired private name prompt restores normal chat without applying reply`() {
        val timeout = slot<Runnable>()
        every { plugin.server.scheduler.runTaskLater(plugin, capture(timeout), 1200L) } returns mockk(relaxed = true)
        request(ArenaSetupDraft("hill", "revision", false, ArenaConfig(), true))
        timeout.captured.run()
        val chat = reply(); ui.chat(chat)
        verify(exactly = 0) { chat.isCancelled = any() }
        verify(exactly = 0) { service.setName(any(), any()) }
    }
    @Test fun `private name reply edits only its draft and returns to the editor without saving`() {
        val draft = ArenaSetupDraft("hill", "revision", false, ArenaConfig(), true)
        ui = spyk(ui, recordPrivateCalls = true)
        every { ui["editor"](player, draft, ArenaSetupPage.AREA) } returns Unit
        every { service.setName(draft, any()) } answers { draft.arena = draft.arena.copy(displayName = secondArg()) }
        request(draft)
        val chat = reply(); ui.chat(chat)
        verify { chat.isCancelled = true }
        verify { service.setName(draft, "Crimson Summit") }
        verify { ui["editor"](player, draft, ArenaSetupPage.AREA) }
        Assertions.assertEquals("Crimson Summit", draft.arena.displayName)
        verify(exactly = 0) { service.save(any()) }
    }
    @Test fun `cancel clear and invalid replies retain explicit save semantics`() {
        val draft = ArenaSetupDraft("hill", "revision", false, ArenaConfig(displayName = "Summit"), true)
        ui = spyk(ui, recordPrivateCalls = true)
        every { ui["editor"](player, draft, ArenaSetupPage.AREA) } returns Unit
        request(draft)
        val cancel = reply(); every { cancel.message() } returns Component.text("cancel")
        ui.chat(cancel)
        verify(exactly = 0) { service.setName(any(), any()) }
        Assertions.assertEquals("Summit", draft.arena.displayName)
        request(draft)
        val clear = reply(); every { clear.message() } returns Component.text("-")
        ui.chat(clear)
        verify { service.setName(draft, null) }
        request(draft)
        every { service.setName(draft, "<red>Bad") } throws SetupException(SetupIssue.NAME)
        val invalid = reply(); every { invalid.message() } returns Component.text("<red>Bad")
        ui.chat(invalid)
        verify { lang.msg("setup.error.name", *anyVararg()) }
        verify(exactly = 3) { ui["editor"](player, draft, ArenaSetupPage.AREA) }
        verify(exactly = 0) { service.save(any()) }
    }
}
