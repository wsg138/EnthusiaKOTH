package net.badgersmc.ek.infrastructure.protection

import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerPortalEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.event.vehicle.VehicleMoveEvent
import java.util.UUID

/** Admission is independent of match status and never modifies protection itself. */
class NewbieArenaEntryListener(
    private val insideCapturePoint: (Location) -> Boolean,
    private val protection: (UUID) -> NewbieProtectionState,
    private val safeSpawn: (Player) -> Location?,
    private val nextTick: (() -> Unit) -> Unit,
    private val notify: (Player, NewbieProtectionState) -> Unit,
    private val monotonicNanos: () -> Long = System::nanoTime,
) : Listener {
    private val lastNotice = mutableMapOf<UUID, Long>()

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) { lastNotice.remove(event.player.uniqueId) }

    private fun sendNotice(player: Player, reason: NewbieProtectionState) {
        val now = monotonicNanos()
        if (lastNotice[player.uniqueId]?.let { now - it < 3_000_000_000L } == true) return
        lastNotice[player.uniqueId] = now
        notify(player, reason)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) {
        val to = event.to ?: return
        val from = event.from
        if (from.world == to.world && from.x == to.x && from.y == to.y && from.z == to.z) return
        denyEntry(event, to)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onTeleport(event: PlayerTeleportEvent) {
        denyEntry(event, event.to ?: return, requireOutsideOrigin = false)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPortal(event: PlayerPortalEvent) {
        denyEntry(event, event.to ?: return, requireOutsideOrigin = false)
    }

    private fun denyEntry(event: PlayerMoveEvent, to: Location, requireOutsideOrigin: Boolean = true) {
        // Let anyone already inside leave freely. Do not freeze them in place.
        if (!insideCapturePoint(to) || (requireOutsideOrigin && insideCapturePoint(event.from))) return
        val reason = blocked(event.player) ?: return
        event.isCancelled = true
        sendNotice(event.player, reason)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        // osNewbie restores persisted protection on join. Check after join listeners finish.
        if (insideCapturePoint(event.player.location)) nextTick { returnOutside(event.player) }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onRespawn(event: PlayerRespawnEvent) {
        if (!insideCapturePoint(event.respawnLocation)) return
        val reason = blocked(event.player) ?: return
        val outside = safeSpawn(event.player)?.takeUnless(insideCapturePoint) ?: return
        event.respawnLocation = outside
        nextTick { if (event.player.isOnline) sendNotice(event.player, reason) }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onVehicleMove(event: VehicleMoveEvent) {
        if (event.vehicle.passengers.isEmpty() || !insideCapturePoint(event.to) || insideCapturePoint(event.from)) return
        riders(event.vehicle).forEach { player ->
            if (blocked(player) != null) {
                // VehicleMoveEvent is not cancellable. Preserve the vehicle and other riders.
                nextTick { returnOutside(player) }
            }
        }
    }

    private fun riders(vehicle: Entity): Sequence<Player> = vehicle.passengers.asSequence().flatMap { passenger ->
        if (passenger is Player) sequenceOf(passenger) else riders(passenger)
    }

    private fun returnOutside(player: Player) {
        if (!player.isOnline || !insideCapturePoint(player.location)) return
        val reason = blocked(player) ?: return
        val outside = safeSpawn(player)?.takeUnless(insideCapturePoint) ?: return
        if (player.isInsideVehicle) player.leaveVehicle()
        if (player.teleport(outside)) sendNotice(player, reason)
    }

    private fun blocked(player: Player): NewbieProtectionState? =
        protection(player.uniqueId).takeUnless { it == NewbieProtectionState.INACTIVE }
}
