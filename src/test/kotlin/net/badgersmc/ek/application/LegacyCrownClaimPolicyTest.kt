package net.badgersmc.ek.application

import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LegacyCrownClaimPolicyTest {
    @Test fun crownTitleDoesNotRenameTheSavedChallengeKey() {
        org.junit.jupiter.api.Assertions.assertEquals("sovereign_crown", LegacyCrownClaimPolicy.CHALLENGE_ID)
        org.junit.jupiter.api.Assertions.assertEquals("Crown of Sorrow",
            LegacyCrownClaimPolicy.displayName(LegacyCrownClaimPolicy.CHALLENGE_ID) { "Sovereign Crown" })
        org.junit.jupiter.api.Assertions.assertEquals("Contender",
            LegacyCrownClaimPolicy.displayName("contender") { "Contender" })
    }

    @Test fun `Crown tag and relic claim namespace is held even if old owner is not canonical`() {
        val player=UUID.randomUUID()
        fun claim(id: String, kind: String = "LORE") = ProgressionClaim(id,player,kind,"definition",1,"PENDING","")
        assertTrue(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereign_crown:$player:relic")))
        assertTrue(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereign_crown:$player:tag", "TAG")))
        assertFalse(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereign_crown:$player:tag", "LORE")))
        assertTrue(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereign_crown:old-owner:relic")))
        assertTrue(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereign_crown:old-owner:tag", "TAG")))
        assertFalse(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereignXcrown:old-owner:tag", "TAG")))
        assertFalse(LegacyCrownClaimPolicy.isDeferredClaim(claim("challenge:sovereign_blade:$player:relic")))
        assertFalse(LegacyCrownClaimPolicy.isDeferredClaim(claim("event:123:item")))
    }
}
