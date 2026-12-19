package net.badgersmc.ek.infrastructure.bukkit

import io.github.badgersmc.advancements.pilot.ProjectionService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.configuration.file.YamlConfiguration
import net.badgersmc.ek.application.ChallengeRule
import net.badgersmc.ek.application.CosmeticTrack
import net.badgersmc.ek.application.LegacyCrownClaimPolicy
import net.badgersmc.ek.application.ProgressionPolicy
import net.badgersmc.ek.di.CrownRelease
import net.badgersmc.ek.infrastructure.persistence.KothHonors
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.logging.Logger
import java.util.UUID

class KothAdvancementTreeTest {
    private val me = UUID.randomUUID()
    private val other = UUID.randomUUID()
    private val track = CosmeticTrack.optIn(ProgressionPolicy())
    private val paused = ProgressionPolicy()
    private val honors = KothHonors(setOf(me), other, setOf(me))

    @Test fun configuredSharedReleaseEnablesAllThreeBundlesAndLeavesTheCrownOut(@TempDir folder: Path) {
        val plugin = mockk<JavaPlugin>()
        every { plugin.dataFolder } returns folder.toFile()
        every { plugin.logger } returns Logger.getLogger(javaClass.name)
        val config = javaClass.getResourceAsStream("/progression.yml")!!.bufferedReader().use {
            YamlConfiguration.loadConfiguration(it)
        }
        config.set("cosmetic-track", true)
        config.set("cosmetic-arena-scope", "SHARED")
        config.save(folder.resolve("progression.yml").toFile())

        val policy = ProgressionSettings(plugin).policy()
        assertTrue(policy.enabled && policy.cosmeticTrack)
        assertEquals(CosmeticTrack.bundles.map { it.rule.id }, policy.releaseChallenges.map { it.id })
        assertTrue(policy.releaseChallenges.all { it.arenas == 1 })
        assertEquals(0L, policy.poolCents)
        val cards = KothRewardTree(policy, true, true, KothHonors(), false).nodes
        assertEquals(6, cards.size)
        assertTrue(cards.none { it.key.contains("crown") })
        assertFalse(CrownRelease.requested(quest = true, recovery = true))
    }

    @Test fun oneCardPerBundleListsAllNineSourcesWithoutDuplicatingTheRewards() {
        val tree = KothRewardTree(track, true, true, honors, false)
        val nodes = tree.nodes
        assertEquals(listOf("First Standard", "First Victor", "Blitz Pioneer",
            "First Ascent", "Contender", "Warzone Veteran"), nodes.map { it.title })
        assertEquals(listOf(0f, 1.5f), nodes.groupBy { it.y }.keys.toList())
        assertEquals(listOf(1f, 2f, 3f, 1f, 2f, 3f), nodes.map { it.x })
        assertTrue(nodes.all { it.parentKey == null && it.description.first().startsWith("KOTH ") })
        assertTrue(nodes.all { node -> node.description.all { it.length <= 25 } })
        assertEquals(nodes.size, nodes.map { it.icon }.distinct().size)
        val bundles = listOf(
            listOf("Rimefall", "Summit Call", "Frostline Farewell"),
            listOf("Ember Sigil", "Emberwake", "Standard Breaker"),
            listOf("Black Banner", "Last Light", "Beneath the Ice"),
        )
        nodes.drop(3).forEachIndexed { index, n ->
            val info = n.description.joinToString("\n")
            assertTrue(bundles[index].all { it in info })
            assertTrue("public" in info && "/koth claims" in info && "10%" in info)
            assertTrue("120s scoring" in info && "120s opposition" in info)
            assertTrue("UTC" in info && "tag" in info)
            assertEquals(1, nodes.count { card -> card.description.any { it.contains(bundles[index].last()) } })
        }
        val mine = tree.values(me, emptyMap(), emptyMap())
        val theirs = tree.values(other, emptyMap(), emptyMap())
        assertEquals(nodes.map { it.key }.toSet(), mine.keys)
        assertEquals(setOf("honors/first_standard", "honors/blitz_pioneer"), mine.filterValues { it == 1000 }.keys)
        assertEquals(setOf("honors/first_victor"), theirs.filterValues { it == 1000 }.keys)
    }

    @Test fun sharedTooltipsFollowTheRealFrozenTargetsNotTheDistinctDefaults() {
        val settings = ProgressionPolicy(contributionPercent=12.5, minimumScoringSeconds=130,
            minimumOppositionSeconds=145)
        val cfg = CosmeticTrack.optIn(settings, CosmeticTrack.ArenaScope.SHARED)
        val cards = KothRewardTree(cfg, false, false, KothHonors(), false).nodes
        assertEquals(3, cards.size)
        assertTrue(cards.all { n ->
            val lines = n.description.joinToString(" ")
            "12.5% share" in lines && "130s scoring" in lines && "145s opposition" in lines &&
                "Any eligible arena" in lines && "Distinct" !in lines && n.y == 0f
        })
        assertTrue("1 win | 1 rival side" in cards[0].description)
        assertTrue("5 wins | 3 rival sides" in cards[1].description)
        assertTrue("25 wins | 10 rival sides" in cards[2].description)
        assertTrue("14 UTC days | 3h scoring" in cards[2].description)
        assertTrue("Claim: /koth claims" in cards[2].description)
    }

    @Test fun oldOrUnavailableRendererNeverGetsAStandaloneFallback() {
        val renderer = mockk<ProjectionService>()
        val plugin = mockk<Plugin>()
        val nodes = KothRewardTree(track, true, true, honors, false).nodes
        var incompatible = 0
        every { renderer.registerKothBranch(plugin, nodes) } throws NoSuchMethodError()
        assertFalse(bindBranch(renderer, plugin, nodes) { incompatible++ })
        every { renderer.registerKothBranch(plugin, nodes) } returns false andThen true
        assertFalse(bindBranch(renderer, plugin, nodes) { incompatible++ })
        assertTrue(bindBranch(renderer, plugin, nodes) { incompatible++ })
        assertEquals(1, incompatible)
        verify(exactly = 0) { renderer.registerTree(any(), any(), any(), any()) }
    }

    @Test fun earnedAndClaimedAreSeparateAndMissingProofDoesNotComplete() {
        val tree = KothRewardTree(track, false, false, KothHonors(), false)
        val progress = mapOf("first_ascent" to 100, "contender" to 37, "veteran" to 11)
        val noEvidence = tree.values(me, progress, emptyMap())
        assertEquals(990, noEvidence["first_ascent"])
        assertEquals(370, noEvidence["contender"])
        assertEquals(110, noEvidence["veteran"])
        val earned = tree.values(me, progress, mapOf("first_ascent" to false))
        assertEquals(setOf("first_ascent"), earned.filterValues { it == 1000 }.keys)
        val claimed = tree.values(me, progress, mapOf("first_ascent" to true))
        assertEquals(earned, claimed)
        assertEquals(3, tree.values(me, emptyMap(), CosmeticTrack.bundles.associate { it.rule.id to true })
            .count { it.value == 1000 })
    }

    @Test fun ordinaryOpenerAndBlitzSwitchesAreIndependentOfCosmeticProgression() {
        val fresh = KothRewardTree(paused, false, false, KothHonors(), false)
        val milestones = listOf("First Ascent", "Contender", "Warzone Veteran")
        assertEquals(milestones, fresh.nodes.map { it.title })
        assertTrue(fresh.nodes.all { it.y == 0f && "New unlocks paused." in it.description })
        assertTrue(fresh.values(me, emptyMap(), emptyMap()).values.all { it == 0 })
        val opener = KothRewardTree(paused, true, false, KothHonors(), false)
        assertEquals(listOf("First Standard", "First Victor") + milestones, opener.nodes.map { it.title })
        val blitz = KothRewardTree(paused, false, true, KothHonors(), false)
        assertEquals(listOf("Blitz Pioneer") + milestones, blitz.nodes.map { it.title })
        val historical = KothRewardTree(paused, false, false, honors, true)
        assertEquals(6, historical.nodes.size)
        assertTrue(historical.nodes.first { it.key == "first_ascent" }.description.contains("New unlocks paused."))
        val values = historical.values(me, emptyMap(), mapOf("first_ascent" to true))
        assertEquals(3, values.count { it.value == 1000 })
        assertEquals(0, values["veteran"])
    }

    @Test fun customRulesCannotAliasCosmeticHistoryOrUnhideAnUnreleasedCrown() {
        val legacy = ChallengeRule("contender", 5, 3, 2, 3, 1800)
        val crown = legacy.copy(id = LegacyCrownClaimPolicy.CHALLENGE_ID, exclusive = true)
        val custom = ProgressionPolicy(enabled = true, challenges = listOf(legacy, crown))
        val tree = KothRewardTree(custom, true, true, KothHonors(), true)
        assertFalse(CrownRelease.requested(quest = true, recovery = true))
        assertTrue(tree.nodes.none { it.key.contains("crown") || it.title.contains("Crown") })
        val values = tree.values(me, mapOf(legacy.id to 45, crown.id to 100), mapOf(legacy.id to true, crown.id to true))
        assertEquals(450, values[legacy.id])
        assertEquals(1000, values["archive/contender"])
        assertFalse(values.keys.any { it.startsWith("cosmetics/") })
        assertEquals(tree.nodes.size, values.size)
        assertFalse(values.containsKey(crown.id))
        assertTrue(KothRewardTree(custom.copy(challenges = listOf(crown)), false, false, KothHonors(), false)
            .nodes.none { it.key == crown.id })
    }
}
