package net.badgersmc.ek.application

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CosmeticTrackTest {
    @Test fun refusesCompetingPayoutsAndCustomOrWeakerRules() {
        listOf(ProgressionPolicy(enabled=true), ProgressionPolicy(poolCents=1),
            ProgressionPolicy(guildXpCommand="xp"),ProgressionPolicy(minimumOppositionSeconds=0),
            ProgressionPolicy(minimumScoringSeconds=119),ProgressionPolicy(packageUnits=1),
            ProgressionPolicy(challenges=listOf(ChallengeRule("custom",2,2,2,2,2))),
            ProgressionPolicy(challenges=listOf(ChallengeRule("contender",1,1,1,1,1)))).forEach { policy ->
            assertThrows(IllegalArgumentException::class.java) { CosmeticTrack.optIn(policy) }
        }
        val opted=CosmeticTrack.optIn(ProgressionPolicy())
        assertThrows(IllegalArgumentException::class.java) { opted.copy(poolCents=1).validate() }
        assertThrows(IllegalArgumentException::class.java) { opted.copy(challenges=emptyList()).validate() }
        assertFalse(ProgressionPolicy().enabled)
    }

    @Test fun sharedChangesOnlyArenaVarietyAndKeepsAllOtherRequirementsAndPayoutGuards() {
        val base = ProgressionPolicy()
        val old = CosmeticTrack.optIn(base)
        val shared = CosmeticTrack.optIn(base, CosmeticTrack.ArenaScope.SHARED)
        assertEquals(old.releaseChallenges.map { it.copy(arenas=1) }, shared.releaseChallenges)
        val winter = CosmeticTrack.Rotation(1,1,false)
        assertTrue(shared.releaseChallenges.all { CosmeticTrack.availability(it, winter, true, false).startsWith("Win") })
        assertThrows(IllegalArgumentException::class.java) { old.copy(challenges=shared.challenges).validate() }
        assertThrows(IllegalArgumentException::class.java) { shared.copy(challenges=old.challenges).validate() }
        assertThrows(IllegalArgumentException::class.java) { shared.copy(minimumScoringSeconds=119).validate() }
        assertThrows(IllegalArgumentException::class.java) { shared.copy(minimumOppositionSeconds=119).validate() }
        assertThrows(IllegalArgumentException::class.java) { shared.copy(contributionPercent=9.99).validate() }
        assertThrows(IllegalArgumentException::class.java) { shared.copy(poolCents=100).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            CosmeticTrack.optIn(base.copy(challenges=shared.challenges), CosmeticTrack.ArenaScope.SHARED)
        }
    }

    @Test fun messagesAreSeparateChoicesNotAdditionalClaims() {
        val contender = requireNotNull(CosmeticTrack.describes("koth_contender"))
        assertEquals("Ember Sigil", contender.finisher)
        assertEquals("Emberwake", contender.secondary)
        assertEquals("Kill message", contender.messageType)
        assertEquals("Standard Breaker", contender.message)
        assertEquals("Beneath the Ice",CosmeticTrack.describes("koth_veteran")!!.message)
        assertEquals(3,CosmeticTrack.bundles.size)
        assertNull(CosmeticTrack.describes("koth_sovereign_crown"))
    }

    @Test fun offUnavailableAndEmptySchedulesAreNotClaimsOfCurrentAvailability() {
        val rule = CosmeticTrack.bundles.first().rule
        val off = CosmeticTrack.rotation(mapOf("koth2" to 1), emptySet(), dynamic=false, automatic=false)
        fun state(hills:CosmeticTrack.Rotation, protect:Boolean=true, earned:Boolean=false) =
            CosmeticTrack.availability(rule, hills, protect, earned)
        assertEquals("Scheduled starts off.", state(off))
        assertTrue(state(off.copy(dynamic=true)).contains("unconfirmed"))
        assertTrue(state(off.copy(automatic=true)).contains("next 8 days"))
        assertTrue(state(off.copy(automatic=true,scheduled=null)).contains("unavailable"))
        assertTrue(state(off, protect=false).contains("protected matches are off"))
        assertTrue(state(off, protect=false, earned=true).startsWith("Earned"))
    }

    @Test fun scheduledHillsAreNotLoadedHillsOrPromisesOfDynamicStarts() {
        val centers = mapOf("winter" to 1,"alias" to 1,"second" to 2,"third" to 3)
        val one = CosmeticTrack.rotation(centers, setOf("winter","alias","missing"), false)
        assertEquals(CosmeticTrack.Rotation(3,1,false), one)
        val rules = CosmeticTrack.bundles.map { it.rule }
        assertTrue(CosmeticTrack.availability(rules[1],one,true,false).contains("Not in rotation"))
        assertTrue(CosmeticTrack.availability(rules[2],one.copy(dynamic=true),true,false).contains("unconfirmed"))
        assertTrue(CosmeticTrack.availability(rules[0],one.copy(scheduled=null),true,false).contains("unavailable"))
        assertTrue(CosmeticTrack.availability(rules[1],one,true,true).startsWith("Earned"))
    }

    @Test fun accuratelyLabelsOneArenaAndPreservesAlreadyEarnedBundles() {
        val rules=CosmeticTrack.optIn(ProgressionPolicy()).releaseChallenges
        assertTrue(CosmeticTrack.availability(rules[0],CosmeticTrack.Rotation(1,1,false),true,false).startsWith("Win"))
        assertTrue(CosmeticTrack.availability(rules[1],CosmeticTrack.Rotation(1,1,false),true,false).contains("Needs 2"))
        assertTrue(CosmeticTrack.availability(rules[2],CosmeticTrack.Rotation(1,1,false),true,false).contains("Needs 3"))
        assertTrue(CosmeticTrack.availability(rules[2],CosmeticTrack.Rotation(0,0,false),false,true).startsWith("Earned"))
        assertTrue(CosmeticTrack.availability(rules[0],CosmeticTrack.Rotation(1,1,false),false,false).startsWith("Unavailable"))
    }
}
