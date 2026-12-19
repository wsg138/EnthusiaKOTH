package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import net.badgersmc.ek.application.SummitRewards
import net.badgersmc.ek.application.CosmeticTrack
import net.badgersmc.ek.application.ProgressionPolicy
import net.badgersmc.ek.application.RewardProtectionConfig
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.PluginManager
import org.bukkit.plugin.ServicesManager
import org.bukkit.plugin.java.JavaPlugin
import org.enthusia.tags.TagService
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class KothRewardsGuideTest {
    private val shared = CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED)
    private val on = RewardProtectionConfig(enabled = true)
    private val scheduled = CosmeticTrack.Rotation(1, 1, false)
    private fun view(p: ProgressionPolicy = shared, r: CosmeticTrack.Rotation = scheduled,
                     ready: Boolean = true, protectedMatch: Boolean = true) =
        KothRewardsGuide(p, on.copy(enabled = protectedMatch), r, ready)
    private fun all(c: KothRewardsGuide) = c.cards(emptyMap(), emptyMap())

    @Test fun twelveCardsIdentifyEachSetsSourceAndRequirementsEvenOnPreview() {
        val rows = listOf(
            listOf("First Ascent", "Rimefall", "Summit Call", "Frostline Farewell"),
            listOf("Contender", "Ember Sigil", "Emberwake", "Standard Breaker"),
            listOf("Warzone Veteran", "Black Banner", "Last Light", "Beneath the Ice"),
        )
        val thresholds = listOf("1 win | 1 rival side", "5 wins | 3 rival sides", "25 wins | 10 rival sides")
        val duration = listOf("1 UTC day | 2m scoring", "3 UTC days | 30m scoring", "14 UTC days | 3h scoring")
        val preview = all(view(ProgressionPolicy(), ready = false))
        val offline = all(view(ready = false))
        assertTrue(preview.all { it.lore[1].contains("Not earnable yet") })
        assertTrue(offline.all { it.lore[1].contains("Delivery paused") })
        for (cards in listOf(preview, offline, all(view()))) {
            assertEquals(rows.flatten(), cards.map { it.name })
            assertEquals(listOf(19,21,23,25,28,30,32,34,37,39,41,43), cards.map { it.slot })
            assertEquals(12, cards.map { it.material }.distinct().size)
            cards.forEachIndexed { index, card ->
                val tier = index / 4
                assertFalse(card.earned)
                assertEquals(CosmeticTrack.bundles[tier].rule.tag, card.tagId)
                assertEquals(listOf(null, 0, 1, 2)[index % 4], card.effectIndex)
                val lore = card.lore.joinToString("\n")
                if (index % 4 != 0) assertTrue(rows[tier][0] in lore)
                assertTrue("Public KOTH wins" in lore && thresholds[tier] in lore && duration[tier] in lore)
                assertTrue("10% share" in lore && "120s scoring" in lore && "120s opposition" in lore)
                assertTrue("/koth claims" in lore)
                assertFalse("Crown" in lore || "TEST" in lore)
            }
        }
    }

    @Test fun receiptsAloneMarkOwnedAndUndeliveredSetsWhilePaused() {
        val progress = mapOf("first_ascent" to 100, "contender" to 100, "veteran" to 100)
        val receipts = mapOf("first_ascent" to true, "contender" to false)
        val cards = view(ProgressionPolicy(), ready = false).cards(progress, receipts)
        assertTrue(cards.take(4).all { it.earned && "Claimed" in it.lore[1] })
        assertTrue(cards.slice(4..7).all { it.earned && "claim saved" in it.lore[1] })
        assertTrue(cards.takeLast(4).none { it.earned })
        assertTrue(view().cards(progress, emptyMap()).all { !it.earned && "Progress: 99%" in it.lore })
    }

    @Test fun eligibilityIsPublicCopyNotAStaffDiagnosticAndReflectsAvailability() {
        val paused = view(ProgressionPolicy()).eligibility()
        assertEquals("KOTH challenges are paused.", paused.first())
        assertTrue("Regular match prizes are separate." in paused)
        assertTrue(paused.last().contains("/koth claims"))
        val disabled = view(r = scheduled.copy(automatic = false))
        assertEquals("Scheduled starts off.", disabled.status())
        assertTrue(disabled.eligibility().contains(disabled.status()))
        assertTrue(view(protectedMatch = false).eligibility().any { "No protected matches" in it })
        assertTrue(view(ready = false).eligibility().any { "delivery is paused" in it })
        assertTrue(view(r = scheduled.copy(scheduled = 0)).eligibility().any { "next 8 days" in it })
        val actual = view(shared.copy(contributionPercent = 12.5, minimumScoringSeconds = 150)).eligibility()
        assertTrue(actual.any { "2m 30s" in it && "12.5%" in it })
        assertTrue(actual.any { "7 days" in it && "2h played" in it })
        assertTrue(actual.any { "/koth challenges" in it && "/koth claims" in it })
        for (v in listOf(actual, paused, disabled.eligibility(), view().eligibility())) {
            val text = v.joinToString(" ")
            for (internal in listOf("TEST","legacy","roster history","readiness","unknown","=true","=false","Crown")) {
                assertFalse(text.contains(internal,ignoreCase = true), text)
            }
        }
    }

    @Test fun lockedMilestonesAndRollAreReadOnly() {
        mockkStatic(Bukkit::class)
        mockkStatic(::prizeStacks)
        mockkObject(MenuStyle)
        try {
            val player = mockk<Player>(relaxed = true)
            val held = slot<InventoryHolder>()
            val service = mockk<TagService>()
            val registry = mockk<org.enthusia.tags.TagRegistry>()
            val tag = mockk<org.enthusia.tags.TagDefinition>()
            val stack = mockk<ItemStack>(relaxed = true)
            every { Bukkit.createInventory(capture(held), any<Int>(), any<Component>()) } answers { mockk<Inventory>(relaxed=true) }
            every { MenuStyle.item(any<Material>(), any(), any(), any()) } returns stack
            every { MenuStyle.fill(any()) } just Runs
            every { prizeStacks(any()) } returns listOf(stack)
            val services = mockk<ServicesManager>()
            every { Bukkit.getServicesManager() } returns services
            every { services.load(TagService::class.java) } returns service
            every { service.registry } returns registry
            every { registry.get(any()) } returns tag
            every { service.canSample(player, tag) } returns true
            every { service.previewTags(player, listOf(tag)) } just Runs
            every { service.previewKothCosmetic(player, any(), any()) } returns true
            val returns = mutableListOf<Pair<Long,Runnable>>()
            every { service.previewMenu(player, any(), any(), any()) } answers {
                thirdArg<Runnable>().run()
                returns += secondArg<Long>() to arg<Runnable>(3)
            }
            val guild = mutableListOf<String>()
            val policy = SummitRewards.enable(CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED))
            for (rule in policy.releaseChallenges) {
                val resumed = mutableListOf<String>()
                SummitPreview.show(player, rule, emptyList(), { fail<Unit>("Went back too far") },
                    { resumed.add(rule.id) }) { guild.add(it) }
                val actions = (held.captured as ProgressionMenu).actions
                actions.getValue(20).invoke()
                verify { registry.get(rule.tag) }
                assertEquals(48L, returns.single().first)
                assertTrue(resumed.isEmpty())
                returns.removeAt(0).second.run()
                assertEquals(listOf(rule.id), resumed)
                SummitRewards.previewEffects(rule).indices.forEach { actions.getValue(22 + it).invoke() }
                assertEquals(SummitRewards.previewEffects(rule).size, returns.size)
                for ((ticks, resume) in returns) {
                    assertEquals(if (rule.id == "dynasty") 57L else 40L, ticks)
                    resume.run()
                }
                assertEquals(List(1 + returns.size) { rule.id }, resumed)
                returns.clear()
            }
            verify(exactly=12) { service.previewTags(player, listOf(tag)) }
            verify(exactly=12) { service.previewKothCosmetic(player, any(), any()) }
            assertEquals(listOf("united", "vanguard", "dynasty"), guild)
            SummitPreview.show(player, null, emptyList(), {}, {}) { fail<Unit>("Unexpected effect") }
            assertEquals(setOf(36,44), (held.captured as ProgressionMenu).actions.keys)
            verify(exactly=0) { service.grantTagPersisted(any(), any()) }
        } finally {
            unmockkObject(MenuStyle)
            unmockkStatic(::prizeStacks)
            unmockkStatic(Bukkit::class)
        }
    }

    @Test fun ordinaryBridgeOpensGuideAndBackWithoutStartOrGrantAndRefusesLostAccess() {
        mockkStatic(Bukkit::class)
        mockkObject(MenuStyle)
        try {
            val player=mockk<Player>(relaxed=true)
            val id=UUID.randomUUID()
            every { player.uniqueId } returns id
            every { player.isOnline } returns true
            every { player.hasPermission("enthusiakoth.command") } returns true
            every { Bukkit.getPlayer(id) } returns player
            every { Bukkit.isPrimaryThread() } returns true
            val plugins=mockk<PluginManager>(relaxed=true)
            every { Bukkit.getPluginManager() } returns plugins
            every { plugins.getPlugin("EnthusiaTags") } returns null
            val services = mockk<ServicesManager>()
            val cosmetics = mockk<TagService>()
            every { Bukkit.getServicesManager() } returns services
            every { services.load(TagService::class.java) } returns cosmetics
            every { cosmetics.previewKothCosmetic(player, any(), any()) } returns true
            val resume = slot<Runnable>()
            every { cosmetics.previewMenu(player, any(), any(), capture(resume)) } answers {
                thirdArg<Runnable>().run()
            }
            val plugin=mockk<JavaPlugin>(relaxed=true)
            every { plugin.isEnabled } returns true
            val held=slot<InventoryHolder>()
            val titles=mutableListOf<Component>()
            every { Bukkit.createInventory(capture(held),any<Int>(),capture(titles)) } answers { mockk<Inventory>(relaxed=true) }
            every { MenuStyle.item(any<Material>(),any(),any(),any()) } returns mockk<ItemStack>(relaxed=true)
            every { MenuStyle.fill(any()) } just Runs
            val store=mockk<SqlProgressionStore>(relaxed=true)
            every { store.cosmeticReceipts(id) } returns emptyMap()
            every { store.playerClaims(id) } returns emptyList()
            val settings=mockk<ProgressionSettings>()
            every { settings.policy() } returns ProgressionPolicy()
            val cfg=mockk<EnthusiaKothConfig>(relaxed=true)
            every { cfg.rewardProtection } returns on
            val claims=mockk<ProgressionClaims>()
            every { claims.definitionIssues(any()) } returns listOf("unavailable")
            val ui=ProgressionController(store, settings, claims, mockk(), {cfg}, {emptyMap()}, mockk(), mockk(), plugin)
            fun click(slot:Int) = (held.captured as ProgressionMenu).actions.getValue(slot).invoke()
            fun last() = (titles.last() as TextComponent).content()
            assertTrue(ui.open(id,"home"))
            assertEquals("KOTH Rewards", last())
            val cosmeticSlots = listOf(21, 23, 25, 30, 32, 34, 39, 41, 43)
            cosmeticSlots.forEach {
                val previous = held.captured
                click(it)
                resume.captured.run()
                assertNotSame(previous, held.captured)
                assertEquals("KOTH Rewards", last())
            }
            verifySequence {
                for (bundle in CosmeticTrack.bundles) {
                    for (effect in 0..2) {
                        cosmetics.previewMenu(player, 40L, any(), any())
                        cosmetics.previewKothCosmetic(player, bundle.rule.tag, effect)
                    }
                }
            }
            val registry = mockk<org.enthusia.tags.TagRegistry>()
            val tag = mockk<org.enthusia.tags.TagDefinition>()
            every { cosmetics.registry } returns registry
            every { registry.get(any()) } returns tag
            every { cosmetics.canSample(player, tag) } returns true
            every { cosmetics.previewTags(player, listOf(tag)) } just Runs
            val previews = (held.captured as ProgressionMenu).rightPreviews
            assertEquals(3, previews.size)
            for (show in previews.values) show()
            verify(exactly = 3) { cosmetics.previewTags(player, listOf(tag)) }
            verify(exactly = 0) { cosmetics.grantTagPersisted(any(), any()) }
            click(14)
            assertEquals("Your KOTH rewards", last())
            click(45)
            assertEquals("KOTH Rewards",last())
            click(45)
            verify(exactly=1) { player.closeInventory() }
            verify(exactly=0) { player.performCommand(any()) }
            verify(exactly=0) { claims.redeem(any(),any()) }
            every { player.hasPermission("enthusiakoth.command") } returns false
            val count = titles.size
            resume.captured.run()
            assertEquals(count, titles.size)
            assertFalse(ui.open(id,"home"))
            assertFalse(ui.open(id,"history"))
        } finally {
            unmockkObject(MenuStyle)
            unmockkStatic(Bukkit::class)
        }
    }
}
