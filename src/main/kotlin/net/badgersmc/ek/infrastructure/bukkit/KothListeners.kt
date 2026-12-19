package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.FireworkCelebrationService
import net.badgersmc.ek.application.FlareService
import net.badgersmc.ek.application.KothService
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.KothArena
import org.bukkit.Material
import org.bukkit.entity.Firework
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.player.PlayerInteractEvent

class KothListeners(
    private val cfgLoader: () -> EnthusiaKothConfig,
    private val kothService: KothService,
    private val flareService: FlareService,
    private val arenas: () -> Map<String, KothArena>,
    private val command: KothCommand,
    private val lang: net.badgersmc.nexus.i18n.LangService,
) : Listener {
    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    fun onObjectiveMove(event: org.bukkit.event.player.PlayerMoveEvent) {
        if (event.isCancelled) return
        val to = event.to ?: return
        val from = event.from
        if (from.x == to.x && from.z == to.z && from.y == to.y && from.world === to.world) return
        kothService.objectiveCrossing(event.player.uniqueId, from, to)
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    fun onObjectiveTeleport(event: org.bukkit.event.player.PlayerTeleportEvent) = onObjectiveMove(event)

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    fun onContestDamage(event: EntityDamageByEntityEvent) {
        if (event.isCancelled || !event.finalDamage.isFinite() || event.finalDamage <= 0.0) return
        val victim = event.entity as? org.bukkit.entity.Player ?: return
        val attacker = event.damager as? org.bukkit.entity.Player
            ?: ((event.damager as? org.bukkit.entity.Projectile)?.shooter as? org.bukkit.entity.Player) ?: return
        kothService.recordCombat(attacker, victim)
    }
    @EventHandler
    fun onFlareUse(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_BLOCK && event.action != Action.RIGHT_CLICK_AIR) return
        val item = event.item ?: return
        if (item.type == Material.AIR) return
        if (flareService.handleFlareUse(event.player, item, event.hand == org.bukkit.inventory.EquipmentSlot.OFF_HAND)) {
            event.isCancelled = true
        }
    }

    @EventHandler
    fun onGuiClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? KothGuiHolder ?: return
        event.isCancelled = true
        if (event.clickedInventory == event.view.topInventory && event.whoClicked is org.bukkit.entity.Player && event.slot >= 0) {
            command.handleGuiClick(event.whoClicked as org.bukkit.entity.Player, event.slot, holder)
        }
    }

    /** Dragging items across a KOTH menu would drop them into it, and they would be lost when it closes. */
    @EventHandler
    fun onMenuDrag(event: org.bukkit.event.inventory.InventoryDragEvent) {
        val holder = event.view.topInventory.holder
        if (holder is KothGuiHolder || holder is KothStartConfirmHolder) event.isCancelled = true
    }

    @EventHandler
    fun onStartConfirmClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? KothStartConfirmHolder ?: return
        event.isCancelled = true
        if (event.clickedInventory == event.view.topInventory && event.whoClicked is org.bukkit.entity.Player) {
            command.handleConfirmClick(event.whoClicked as org.bukkit.entity.Player, event.slot, holder)
        }
    }

    @EventHandler
    fun onFireworkDamage(event: EntityDamageByEntityEvent) {
        if (event.damager is Firework && (event.damager as Firework).scoreboardTags.contains(FireworkCelebrationService.EKOTH_FIREWORK_TAG)) {
            event.isCancelled = true
        }
    }
}
