package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.*
import java.util.UUID
import net.badgersmc.ek.application.ChallengeRule
import net.badgersmc.ek.application.LegacyCrownClaimPolicy
import net.badgersmc.ek.application.ProgressionClaim
import net.badgersmc.ek.application.ProgressionPolicy
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import org.bukkit.command.CommandSender
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LegacyCrownClaimGuardTest {
    private val crown=ChallengeRule(LegacyCrownClaimPolicy.CHALLENGE_ID,1,1,1,1,1,"crown_tag","crown_definition",true)
    private val store=mockk<SqlProgressionStore>(relaxed=true)
    private val plugin=mockk<JavaPlugin>(relaxed=true)
    private val claims=ProgressionClaims(plugin,store,mockk())

    @Test fun `stale Crown click cannot dispatch either claim or change state`() {
        val player=UUID.randomUUID()
        val tag=ProgressionClaim("challenge:sovereign_crown:$player:tag",player,"TAG","crown_tag",1,"PENDING","")
        val relic=ProgressionClaim("challenge:sovereign_crown:$player:relic",player,"LORE","crown_definition",1,"PENDING","")
        // Simulate stale claim visibility to exercise the dispatcher guard independent of SQL.
        val malformed=tag.copy(id="challenge:sovereign_crown:old-owner:tag")
        val stale=listOf(tag,relic,malformed)
        every { store.playerClaims(player) } returns stale
        stale.forEach { assertEquals("Claim unavailable.", claims.redeem(player,it.id)) }
        verify(exactly=0) { store.transition(any(),any(),any(),any(),any()) }
    }

    @Test fun `Crown definitions do not block readiness for launch rewards`() {
        val policy=ProgressionPolicy(enabled=true,challenges=listOf(crown))
        assertTrue(claims.definitionIssues(policy).isEmpty())
        val ordinary=crown.copy(id="contender",tag="ordinary_tag",loreDefinition="")
        val issues=claims.definitionIssues(policy.copy(challenges=listOf(crown,ordinary)))
        assertTrue(issues.any { "ordinary_tag" in it })
        assertFalse(issues.any { "crown" in it })
    }

    @Test fun `only administrators see the future Crown readiness notice`() {
        val sender=mockk<CommandSender>(relaxed=true)
        every { sender.hasPermission("enthusiakoth.admin") } returns false
        val settings=mockk<ProgressionSettings>()
        every { settings.policy() } returns ProgressionPolicy(challenges=listOf(crown))
        val cfg=mockk<EnthusiaKothConfig>(relaxed=true)
        val controller=ProgressionController(store,settings,claims,mockk(),{cfg},{emptyMap()},mockk(),mockk(),plugin)
        controller.command(sender,arrayOf("eligibility"))
        verify { sender.sendMessage(match<Component> { (it as? TextComponent)?.content() == "KOTH challenges are paused." }) }
        verify { sender.sendMessage(match<Component> { (it as? TextComponent)?.content()?.contains("/koth claims") == true }) }
        verify(exactly=0) { sender.sendMessage(any<String>()) }
        verify(exactly=0) { sender.sendMessage(match<Component> { it.toString().contains("Crown") }) }
        verify(exactly=0) { store.rosterAge(any(), any()) }
        controller.command(sender,arrayOf("readiness"))
        verify { sender.sendMessage("KOTH administrator permission required.") }
        verify(exactly=0) { sender.sendMessage(match<String> { LegacyCrownClaimPolicy.DISPLAY_NAME in it }) }
        every { sender.hasPermission("enthusiakoth.admin") } returns true
        controller.command(sender,arrayOf("readiness"))
        verify(exactly=1) { sender.sendMessage("Crown of Sorrow: held for a later release.") }
    }
}
