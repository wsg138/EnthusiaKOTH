package net.badgersmc.ek.application

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SummitPreviewTest {
    @Test fun allTrackPreviews() {
        val rules = SummitRewards.enable(CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED)).releaseChallenges
        assertEquals(SummitRewards.milestones.keys, rules.map { it.id }.toSet())
        assertEquals(15, rules.sumOf { SummitRewards.previewEffects(it).size })
        assertEquals(listOf(3,3,3,1,0,1,1,1,1,0,0,1),
            rules.map { SummitRewards.previewEffects(it).size })
        val actual = (0..99).map { SummitRewards.contents(SummitRewards.roll(it)).single() }
        assertEquals(actual, SummitRewards.victoryPreview.flatMap { (item, chance) -> List(chance) { item } })
        assertTrue(rules.all { SummitRewards.contents(it.id).isNotEmpty() })
    }
}
