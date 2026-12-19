package net.badgersmc.ek.infrastructure.protection

import net.badgersmc.ek.application.KothService
import net.badgersmc.ek.domain.EventState
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.KothEvent
import org.bukkit.Location

/** Matches the scoring footprint, not the enclosing protected or build region. */
internal class NewbieCapturePoints(
    private val arenas: () -> Collection<KothArena>,
    private val matches: () -> Collection<KothEvent>,
) {
    fun contains(location: Location): Boolean {
        val configured = arenas()
        if (configured.any { !it.family.equals("moving", true) && it.zone.contains(location) }) return true
        // A moving arena has no fixed capture point between matches.
        if (configured.none { it.family.equals("moving", true) }) return false
        return matches().any { event ->
            val zone = event.arena.zone
            if (event.isPrivateTest || !event.arena.family.equals("moving", true) ||
                event.state != EventState.ACTIVE || !event.liveAnnounced ||
                location.world?.name != zone.worldName) return@any false
            val point = event.movingPoint ?: return@any false
            KothService.isMovingCaptureEligible(zone, location.x, location.y, location.z, point.first, point.third)
        }
    }
}
