package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.badgersmc.ek.application.*
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import org.bukkit.Bukkit
import org.bukkit.plugin.ServicesManager
import org.enthusia.tags.TagService
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture

class CosmeticTrackProviderTest {
    @Test fun existingOrdinaryTagWithMatchingIdStillUsesTheLegacyProviderContract() {
        val store=mockk<SqlProgressionStore>(relaxed=true)
        val provider=mockk<TagService>()
        val services=mockk<ServicesManager>()
        val claims=ProgressionClaims(mockk(relaxed=true),store,mockk())
        val p=UUID.randomUUID()
        val claim=ProgressionClaim("challenge:contender:$p:tag",p,"TAG","koth_contender",1,"PENDING","")
        every { store.playerClaims(p) } returns listOf(claim)
        every { store.transition(claim.id,p,"PENDING","SENDING",any()) } returns true
        every { services.load(TagService::class.java) } returns provider
        every { provider.grantTagPersisted(p,claim.value) } returns CompletableFuture.completedFuture(true)
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getServicesManager() } returns services
            assertNull(CosmeticTrack.describes(claim))
            assertEquals("Tag grant requested.",claims.redeem(p,claim.id))
            verify(exactly=0) { provider.kothBundleAvailable(any()) }
            verify(exactly=1) { provider.grantTagPersisted(p,claim.value) }
        } finally { unmockkStatic(Bukkit::class) }
    }

    @Test fun exactBundleRequiredBeforeClaimIsReservedAndGrantIsBoundToOwner() {
        val store=mockk<SqlProgressionStore>(relaxed=true)
        val provider=mockk<TagService>()
        val services=mockk<ServicesManager>()
        val claims=ProgressionClaims(mockk(relaxed=true),store,mockk())
        val p=UUID.randomUUID()
        val claim=ProgressionClaim("challenge:first_ascent:$p:tag",p,CosmeticTrack.CLAIM_KIND,"koth_first_ascent",1,"PENDING","")
        every { store.playerClaims(p) } returns listOf(claim)
        every { store.transition(claim.id,p,"PENDING","SENDING",any()) } returns true
        every { services.load(TagService::class.java) } returns provider
        mockkStatic(Bukkit::class)
        try {
            every { Bukkit.getServicesManager() } returns services
            assertNull(CosmeticTrack.describes(claim.copy(value="koth_veteran")))
            assertNull(CosmeticTrack.describes(claim.copy(player=UUID.randomUUID())))
            every { provider.kothBundleAvailable(claim.value) } throws NoSuchMethodError("older provider")
            assertTrue("retained" in claims.redeem(p,claim.id))
            every { provider.kothBundleAvailable(claim.value) } returns false
            assertTrue("retained" in claims.redeem(p,claim.id))
            verify(exactly=0) { store.transition(any(),any(),any(),any(),any()); provider.grantTagPersisted(any(),any()) }
            every { provider.kothBundleAvailable(claim.value) } returns true
            every { provider.grantTagPersisted(p,claim.value) } returns CompletableFuture.completedFuture(true)
            assertEquals("Tag grant requested.",claims.redeem(p,claim.id))
            verify(exactly=1) { provider.grantTagPersisted(p,claim.value) }
        } finally { unmockkStatic(Bukkit::class) }
    }
}
