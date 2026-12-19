package net.badgersmc.ek.application

import io.mockk.mockk
import net.badgersmc.ek.domain.*
import net.badgersmc.ek.infrastructure.bukkit.ArenaConfigLoader
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class TeamObjectivesTest {
    private val base = KothArena("winter","conquest",mockk<CaptureZone>(),durationSeconds=900,
        captureSeconds=120,leaveBehavior=CaptureLeaveBehavior.PAUSE,contestWhenMultipleCappers=false)
    private fun event(arena: KothArena, mode: TeamMode) =
        KothEvent(UUID.randomUUID(),arena,Instant.EPOCH,Instant.EPOCH.plusSeconds(900),teamMode=mode)

    @Test fun guildDatesRotateIndependentlyOfSoloDays() {
        val day = java.time.LocalDate.of(2026,12,16)
        fun at(offset: Long) = TeamObjectives.regularAllies(base,TeamMode.GUILD,day.plusDays(offset))
        assertNotEquals(at(0).alliesHelp,at(2).alliesHelp)
        assertEquals(at(0),at(4))
        assertSame(base,TeamObjectives.regularAllies(base,TeamMode.SOLO,day))
        val soloOnly = base.copy(ignoreFactions=true)
        assertSame(soloOnly,TeamObjectives.regularAllies(soloOnly,TeamMode.GUILD,day))
        val presence=event(base.copy(alliesHelp=true),TeamMode.GUILD)
        presence.presenceScoring=true
        assertTrue(presence.openingLabel.endsWith("Allies disabled"))
    }

    @Test fun openingExplainsModeAndAllianceRules() {
        val guild = TeamObjectives.route(base,TeamMode.GUILD,true)
        assertEquals("Guild Conquest • Allies enabled", event(guild.copy(alliesHelp=true),TeamMode.GUILD).openingLabel)
        assertEquals("Guild Conquest • Allies disabled", event(guild,TeamMode.GUILD).openingLabel)
        assertEquals("Solo Capture",event(TeamObjectives.route(base,TeamMode.SOLO,true),TeamMode.SOLO).openingLabel)
    }

    @Test fun soloRequiresFullHoldAndKeepsRewardRouting() {
        val solo = TeamObjectives.route(base,TeamMode.SOLO,true)
        assertEquals("capture",solo.family)
        assertEquals("conquest",solo.rewardFamily)
        assertEquals(120,solo.captureSeconds)
        val match=event(solo,TeamMode.SOLO)
        val owner=TeamId(TeamMode.SOLO,UUID.randomUUID())
        match.currentController=owner
        match.addScore(owner,119.0)
        assertTrue(TeamObjectives.incompleteHold(match))
        val rival=TeamId(TeamMode.SOLO,UUID.randomUUID())
        repeat(10) {
            val paused=KothService.applyCaptureControl(match,listOf(rival,owner))
            assertFalse(paused.progressCurrent)
            assertNull(paused.left)
            assertNull(paused.entered)
            assertEquals(owner,match.currentController)
            assertEquals(119.0,match.scores[owner])
        }
        val plain=net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
        assertTrue(plain.serialize(TeamObjectives.action(match,owner,true,"02:00")).contains("119 / 120s"))
        assertTrue(plain.serialize(TeamObjectives.bar(match,"02:00",true) { "Player" }).contains("Paused"))
        assertTrue(KothService.applyCaptureControl(match,listOf(owner)).progressCurrent)
        KothService.applyCaptureControl(match,listOf(owner,rival))
        val takeover=KothService.applyCaptureControl(match,listOf(rival))
        assertEquals(owner,takeover.left)
        assertEquals(rival,takeover.entered)
        assertEquals(rival,match.currentController)
        assertEquals(118.0,match.scores[owner])
        assertNull(match.scores[rival])
        match.addScore(rival,50.0)
        repeat(4) { KothService.applyCaptureControl(match,listOf(rival)) }
        assertEquals(114.0,match.scores[owner])
        KothService.applyCaptureControl(match,emptyList())
        assertEquals(113.0,match.scores[owner])
        assertEquals(49.0,match.scores[rival])
        assertNull(match.currentController)
        KothService.applyCaptureControl(match,listOf(owner,rival))
        assertNull(match.currentController)
        KothService.applyCaptureControl(match,listOf(owner))
        assertEquals(113.0,match.scores[owner])
        assertEquals(48.0,match.scores[rival])
        assertTrue(KothService.applyCaptureControl(match,listOf(owner)).progressCurrent)
        assertEquals("conquest",base.family)
    }

    @Test fun soloDecayUsesArenaRateOncePerAbsentSecondAndStopsAtZero() {
        val solo=TeamObjectives.route(base.copy(decayPerSecond=0.1),TeamMode.SOLO,true)
        val match=event(solo,TeamMode.SOLO)
        val owner=TeamId(TeamMode.SOLO,UUID.randomUUID())
        match.currentController=owner
        match.addScore(owner,1.0)
        repeat(9) { KothService.applyCaptureControl(match,emptyList()) }
        assertEquals(0.1,match.scores[owner])
        repeat(2) { KothService.applyCaptureControl(match,emptyList()) }
        assertTrue(match.scores.isEmpty())
    }

    @Test fun guildBanksPointsOnlyWhileUncontested() {
        val arena=TeamObjectives.route(base.copy(family="capture",captureSpeedBonuses=mapOf(1 to 0.2,2 to 0.35)),TeamMode.GUILD,true)
        assertEquals("conquest",arena.family)
        val match=event(arena,TeamMode.GUILD)
        val a=TeamId(TeamMode.GUILD,UUID.randomUUID())
        val b=TeamId(TeamMode.GUILD,UUID.randomUUID())
        repeat(7) { TeamObjectives.score(match,listOf(a),1) }
        TeamObjectives.score(match,listOf(a,b),2)
        assertNull(match.currentController)
        repeat(4) { TeamObjectives.score(match,listOf(b),2) }
        assertEquals(1.4,match.scores[a])
        assertEquals(match.scores[a],match.scores[b])
        assertFalse(TeamObjectives.incompleteHold(match))
    }

    @Test fun alternateRulesAreScoped() {
        assertSame(base,TeamObjectives.route(base,TeamMode.SOLO,false))
        for (family in listOf("score","moving")) {
            val other=base.copy(family=family)
            assertSame(other,TeamObjectives.route(other,TeamMode.GUILD,true))
        }
        assertEquals("capture",TeamObjectives.route(base.copy(ignoreFactions=true),TeamMode.GUILD,true).family)
    }

    @Test fun winterGlobalRatesAndLocalOverrides() {
        val yaml=YamlConfiguration()
        yaml.set("team-objectives.enabled",true)
        yaml.set("conquest.capture-speed-bonuses.1",0.2)
        yaml.set("arenas.winter.family","conquest")
        yaml.set("arenas.winter.enabled",true)
        fun rates()=ArenaConfigLoader.load(yaml).getValue("winter").captureSpeedBonuses
        assertEquals(mapOf(1 to 0.2),rates())
        yaml.set("arenas.winter.capture-speed-bonuses.1",0.8)
        assertEquals(mapOf(1 to 0.8),rates())
    }
}
