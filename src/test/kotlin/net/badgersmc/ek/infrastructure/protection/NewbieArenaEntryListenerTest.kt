package net.badgersmc.ek.infrastructure.protection

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.entity.Vehicle
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerPortalEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.event.vehicle.VehicleMoveEvent
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class NewbieArenaEntryListenerTest {
    private val world = mockk<World>()
    private val inside = Location(world, 12.0, 100.0, 0.0)
    private val outside = Location(world, 4.0, 100.0, 0.0)
    private val player = mockk<Player>(relaxed = true)
    private val queued = mutableListOf<() -> Unit>()
    private val notices = mutableListOf<NewbieProtectionState>()
    private var state = NewbieProtectionState.ACTIVE
    private var queries = 0
    private var now = 0L
    private val guard = NewbieArenaEntryListener(
        { it.x >= 10 }, { queries++; state }, { outside }, { queued.add(it) }, { _, why -> notices.add(why) }, { now },
    )

    @Test fun `only protected entry is stopped and expiry applies immediately`() {
        val entering = PlayerMoveEvent(player, outside, inside)
        guard.onMove(entering)
        assertTrue(entering.isCancelled)
        assertEquals(listOf(NewbieProtectionState.ACTIVE), notices)
        val leaving = PlayerMoveEvent(player, inside, outside)
        guard.onMove(leaving)
        assertFalse(leaving.isCancelled)
        state = NewbieProtectionState.INACTIVE
        val afterExpiry = PlayerMoveEvent(player, outside, inside)
        guard.onMove(afterExpiry)
        assertFalse(afterExpiry.isCancelled)
    }

    @Test fun `walking outside and turning skip protection lookup`() {
        guard.onMove(PlayerMoveEvent(player, outside, outside.clone().add(1.0, 0.0, 0.0)))
        guard.onMove(PlayerMoveEvent(player, outside, outside.clone().apply { yaw = 90f }))
        assertEquals(0, queries)
    }

    @Test fun `pearl and portal entries are denied including when teleport starts in another arena`() {
        val pearl = PlayerTeleportEvent(player, outside, inside, PlayerTeleportEvent.TeleportCause.ENDER_PEARL)
        guard.onTeleport(pearl)
        assertTrue(pearl.isCancelled)
        val portal = PlayerPortalEvent(player, inside, inside.clone().add(20.0, 0.0, 0.0), PlayerTeleportEvent.TeleportCause.NETHER_PORTAL)
        guard.onPortal(portal)
        assertTrue(portal.isCancelled)
    }

    @Test fun `respawn inside is moved to outside without changing protection`() {
        val respawn = PlayerRespawnEvent(player, inside, false)
        guard.onRespawn(respawn)
        assertEquals(outside, respawn.respawnLocation)
        assertEquals(NewbieProtectionState.ACTIVE, state)
    }

    @Suppress("DEPRECATION")
    @Test fun `join checks after protection is restored and rehomes protected players`() {
        every { player.location } returns inside
        every { player.isOnline } returns true
        every { player.teleport(outside) } returns true
        state = NewbieProtectionState.INACTIVE
        guard.onJoin(PlayerJoinEvent(player, null as String?))
        assertEquals(0, queries)
        state = NewbieProtectionState.ACTIVE
        queued.single().invoke()
        verify(exactly = 1) { player.teleport(outside) }
        assertEquals(listOf(NewbieProtectionState.ACTIVE), notices)
    }

    @Test fun `vehicle crossing only rehomes the protected rider`() {
        val vehicle = mockk<Vehicle>()
        every { vehicle.passengers } returns listOf(player)
        every { player.location } returns inside
        every { player.isOnline } returns true
        every { player.isInsideVehicle } returns true
        every { player.teleport(outside) } returns true
        guard.onVehicleMove(VehicleMoveEvent(vehicle, outside, inside))
        queued.single().invoke()
        verify(exactly = 1) { player.leaveVehicle() }
        verify(exactly = 1) { player.teleport(outside) }
    }

    @Test fun `installed provider failure denies entry but never traps an exiting player`() {
        state = NewbieProtectionState.UNAVAILABLE
        val into = PlayerMoveEvent(player, outside, inside)
        val out = PlayerMoveEvent(player, inside, outside)
        guard.onMove(into)
        guard.onMove(out)
        assertTrue(into.isCancelled)
        assertFalse(out.isCancelled)
        assertEquals(listOf(NewbieProtectionState.UNAVAILABLE), notices)
    }

    @Test fun `repeated crossing attempts stay blocked without chat spam`() {
        repeat(8) {
            val move = PlayerMoveEvent(player, outside, inside)
            guard.onMove(move)
            assertTrue(move.isCancelled)
        }
        assertEquals(1, notices.size)
        now = 3_000_000_000L
        guard.onMove(PlayerMoveEvent(player, outside, inside))
        assertEquals(2, notices.size)
    }

    interface ProviderContract : Plugin {
        fun isProtected(id: UUID): Boolean
    }

    @Test fun `provider reads fresh protection on every eligible entry`() {
        val id = UUID.randomUUID()
        var active = true
        val provider = mockk<ProviderContract>()
        every { provider.isEnabled } returns true
        every { provider.isProtected(id) } answers { active }
        val bridge = NewbieProtectionLookup({ provider }) { fail<Unit>(it) }
        assertEquals(NewbieProtectionState.ACTIVE, bridge.state(id))
        active = false
        assertEquals(NewbieProtectionState.INACTIVE, bridge.state(id))
    }

    @Test fun `optional absent provider differs from an installed disabled one`() {
        val provider = mockk<Plugin>()
        every { provider.isEnabled } returns false
        var installed: Plugin? = null
        val warnings = mutableListOf<String>()
        val bridge = NewbieProtectionLookup({ installed }) { warnings.add(it) }
        val id = UUID.randomUUID()
        assertEquals(NewbieProtectionState.INACTIVE, bridge.state(id))
        installed = provider
        repeat(2) { assertEquals(NewbieProtectionState.UNAVAILABLE, bridge.state(id)) }
        assertEquals(1, warnings.size)
    }
}
