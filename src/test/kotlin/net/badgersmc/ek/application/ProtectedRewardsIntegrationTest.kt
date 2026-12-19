package net.badgersmc.ek.application

import io.mockk.*
import net.badgersmc.ek.config.*
import net.badgersmc.ek.domain.*
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.badgersmc.ek.infrastructure.persistence.*
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import org.bukkit.*
import org.bukkit.entity.Player
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import java.time.*
import java.util.UUID

class ProtectedRewardsIntegrationTest {
    @org.junit.jupiter.api.io.TempDir lateinit var payoutDirectory: java.io.File
    private fun payoutJournal() = net.badgersmc.ek.infrastructure.persistence.SqlLegacyRewardJournal(
        org.sqlite.SQLiteDataSource().apply { url="jdbc:sqlite:${payoutDirectory.resolve("payouts.db")}" }).also { it.init() }
    private val world=mockk<World>()
    private val a=UUID.randomUUID(); private val b=UUID.randomUUID()
    private val p1=mockk<Player>(relaxed=true); private val p2=mockk<Player>(relaxed=true); private val enemy=mockk<Player>(relaxed=true)
    private val ids=listOf(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    private val guilds=mockk<LumaGuildsAdapter>(relaxed=true)
    private val stats=mockk<SqlStatsRepository>(relaxed=true)
    private val store=mockk<RewardProtectionStore>(relaxed=true)
    private val lang=mockk<LangService>(relaxed=true).also { every { it.msg(any(),*anyVararg()) } returns Component.empty() }
    private var now=Instant.parse("2026-10-08T12:00:00Z")
    private var hill:List<Player> = emptyList()
    private val clock=object:Clock() { override fun getZone()=ZoneOffset.UTC; override fun withZone(zone:ZoneId)=this; override fun instant()=now }
    @BeforeEach fun setup() {
        mockkStatic(Bukkit::class)
        every { world.name } returns "world"
        every { Bukkit.getOnlinePlayers() } answers { hill }
        every { Bukkit.getWorld(any<String>()) } returns null
        every { Bukkit.getConsoleSender() } returns mockk(relaxed=true)
        every { Bukkit.dispatchCommand(any(),any()) } returns true
        listOf(p1,p2,enemy).forEachIndexed { i,p ->
            every { p.uniqueId } returns ids[i]; every { p.name } returns "player$i"
            every { p.firstPlayed } returns now.minusSeconds(864000).toEpochMilli()
            every { p.getStatistic(Statistic.PLAY_ONE_MINUTE) } returns 144000
            every { p.isValid } returns true; every { p.isDead } returns false; every { p.gameMode } returns GameMode.SURVIVAL
            every { p.location } returns Location(world,5.0,80.0,5.0)
            every { Bukkit.getPlayer(ids[i]) } returns p
            every { guilds.playerGuildIds(ids[i]) } returns setOf(if(i<2) a else b)
        }
        every { guilds.protectionRoster() } returns ProtectionRoster(mapOf(a to emptySet(),b to emptySet()),mapOf(ids[0] to setOf(a),ids[1] to setOf(a),ids[2] to setOf(b)))
        every { guilds.allianceGraph() } returns mapOf(a to emptySet(),b to emptySet())
        every { guilds.guildName(any()) } returns "guild"
        every { store.reserve(any(),any(),any(),any(),any(),any(),any()) } returns true
    }
    @AfterEach fun cleanup()=unmockkAll()
    private fun game(sink:MatchProgressionSink? = null,progression:ProgressionPolicy=ProgressionPolicy(),protection:RewardProtectionConfig=RewardProtectionConfig(enabled=true),presence:Boolean=false,afterScore:(KothService)->Unit={}):KothService {
        val arena=KothArena("hill","score",CaptureZone("hill","world",Location(world,0.0,75.0,0.0),Location(world,10.0,85.0,10.0)),durationSeconds=120,captureSeconds=10,
            rewards=listOf("give {CONTRIBUTORS} diamond 1","give {ALL_ONLINE} gold_ingot 1"))
        val s=KothService(cfgLoader={ EnthusiaKothConfig(presenceScoring=presence,rewardProtection=protection,display=DisplayConfig(false),rewards=mapOf("score" to RewardConfig(guildVaultMoney=10.0))) },
            stats=stats,economy=mockk(relaxed=true),guilds=guilds,displayService=mockk(relaxed=true),fireworkService=mockk(relaxed=true),discordWebhook=mockk(relaxed=true),zoneBorderService=mockk(relaxed=true),
            lang=lang,arenaResolver={arena},queueStore=InMemoryEventQueueStore(),clock=clock,logger={_,_->},protectionStore=store,
            legacyRewards = payoutJournal(),
            progressionSink=sink,progressionPolicy={progression})
        assertTrue(s.startEvent(arena,teamMode=TeamMode.GUILD))
        hill=if (presence) listOf(p1,p2,enemy) else listOf(enemy)
        repeat(30) { s.tick() }
        hill=listOf(p1,p2); repeat(41) { s.tick() }
        afterScore(s)
        now=now.plusSeconds(120); s.tick(); return s
    }
    @Test fun `multiple contributors and legacy all online commands share one event budget`() {
        game()
        verify(exactly=1) { Bukkit.dispatchCommand(any(),any()) }
        verify(exactly=1) { guilds.depositToVault(a,10.0,any()) }
        verify(exactly=1) { stats.recordWin(any(), "guild:$a", "hill", any()) }
        verify(exactly=0) { guilds.depositToVault(b,any(),any()) }
    }
    @Test fun `allied alt opponent produces no payout or win credit`() {
        every { guilds.allianceGraph() } returns mapOf(a to setOf(b),b to setOf(a))
        game()
        verify(exactly=0) { Bukkit.dispatchCommand(any(),any()); guilds.depositToVault(any(),any(),any()); stats.recordWin(any(), any(), any(), any()) }
        verify(exactly=1) { store.reject(any(),any(),any(),match { it.contains("INSUFFICIENT_OPPOSITION") }) }
        // Players are told the point was held but uncontested, not just that there was no winner.
        verify(exactly=1) { lang.msg("koth.no_winner_unopposed",*anyVararg()) }
        verify(exactly=0) { lang.msg("koth.no_winner",*anyVararg()) }
    }
    @Test fun `ordinary payout exception keeps the configured Pioneer opposition policy intact`() {
        val config = RewardProtectionConfig(enabled=true, allowUnopposedStandardWins=true)
        assertFalse(config.ordinaryRound().requireOpposition)
        assertTrue(config.requireOpposition)
        every { guilds.allianceGraph() } returns mapOf(a to setOf(b),b to setOf(a))
        game(protection=config)
        verify(exactly=1) { store.reserve(any(),any(),any(),emptySet(),any(),match { !it.requireOpposition },any()) }
        verify(exactly=1) { guilds.depositToVault(a,10.0,any()) }
        verify(exactly=1) { stats.recordWin(any(), "guild:$a", "hill", any()) }
    }

    @Test fun `unopposed capture wins and pays when opposition is not required`() {
        every { guilds.allianceGraph() } returns mapOf(a to setOf(b),b to setOf(a))
        game(protection=RewardProtectionConfig(enabled=true,requireOpposition=false))
        verify(exactly=0) { store.reject(any(),any(),any(),any()) }
        verify(exactly=1) { store.reserve(any(),any(),any(),emptySet(),any(),match { !it.requireOpposition },any()) }
        verify(exactly=1) { guilds.depositToVault(a,10.0,any()) }
        verify(exactly=1) { stats.recordWin(any(), "guild:$a", "hill", any()) }
        verify(exactly=0) { lang.msg("koth.no_winner_unopposed",*anyVararg()) }
    }
    @Test fun `opposition switch also frees progression from its opposition minimum`() {
        val sink=mockk<MatchProgressionSink>(relaxed=true)
        every { guilds.allianceGraph() } returns mapOf(a to setOf(b),b to setOf(a))
        game(sink,ProgressionPolicy(enabled=true,minimumScoringSeconds=1,minimumOppositionSeconds=30),RewardProtectionConfig(enabled=true,requireOpposition=false))
        verify(exactly=1) { sink.complete(match { it.winner=="guild:$a" },match { it.minimumOppositionSeconds==0 }) }
    }
    @Test fun `progression keeps its opposition minimum while opposition is required`() {
        val sink=mockk<MatchProgressionSink>(relaxed=true)
        game(sink,ProgressionPolicy(enabled=true,minimumScoringSeconds=1,minimumOppositionSeconds=30))
        verify(exactly=1) { sink.complete(any(),match { it.minimumOppositionSeconds==30 }) }
    }
    @Test fun `crowded hill credits both guilds and verifies the longer presence once`() {
        val sink = mockk<MatchProgressionSink>(relaxed = true)
        game(sink, ProgressionPolicy(enabled = true, minimumScoringSeconds = 1, minimumOppositionSeconds = 30),
            presence = true) { service ->
            val event = checkNotNull(service.activeEvent)
            assertEquals(listOf(71, 30), event.standings().map { it.second })
        }
        verify(exactly = 1) { sink.complete(match { result ->
            result.winner == "guild:$a" && result.evidence.contestedSeconds == 30 &&
                result.evidence.opposingScoreSeconds == 30 && result.oppositionSeconds == 30 &&
                result.contributions.filter { it.eligible }.map { it.player }.toSet() == ids.take(2).toSet()
        }, any()) }
    }
    @Test fun `withheld winner retains objective evidence without granting credit`() {
        val sink = mockk<MatchProgressionSink>(relaxed = true)
        game(sink, ProgressionPolicy(enabled = true), RewardProtectionConfig(enabled = true, minimumOppositionSeconds = 31))
        verify(exactly = 1) { sink.complete(match { result ->
            result.winner == null && result.contributions.none { it.eligible } &&
                result.evidence.opposingScoreSeconds == 30 && result.oppositionSeconds == 30
        }, any()) }
    }
    @Test fun `failed durable reservation never issues rewards or statistics`() {
        every { store.reserve(any(),any(),any(),any(),any(),any(),any()) } throws java.sql.SQLException("disk")
        game()
        verify(exactly=0) { Bukkit.dispatchCommand(any(),any()); guilds.depositToVault(any(),any(),any()); stats.recordWin(any(), any(), any(), any()) }
    }
    @Test fun `verified sink receives only winner contributors and suppresses legacy payouts`() {
        val sink=mockk<MatchProgressionSink>(relaxed=true)
        game(sink,ProgressionPolicy(enabled=true,minimumScoringSeconds=1,minimumOppositionSeconds=30))
        verify(exactly=1) { sink.complete(match { it.source=="PLAYER_COMMAND" && it.winner=="guild:$a" &&
            it.oppositionSeconds==30 && it.contributions.filter { c -> c.eligible }.map { c -> c.player }.toSet()==ids.take(2).toSet() },any()) }
        verify(exactly=0) { Bukkit.dispatchCommand(any(),any()); guilds.depositToVault(any(),any(),any()) }
    }
    @Test fun cosmeticCompanionRetainsOneOrdinaryJournalAndOnlyWinnerContributors() {
        val sink=mockk<MatchProgressionSink>(relaxed=true)
        game(sink, CosmeticTrack.optIn(ProgressionPolicy()))
        verify(exactly=1) { guilds.depositToVault(a,10.0,any()) }
        verify(exactly=1) { Bukkit.dispatchCommand(any(),any()) }
        verify(exactly=1) { sink.complete(match { m ->
            m.contributions.filter { it.eligible }.map { it.player }.toSet() == ids.take(2).toSet()
        }, match { it.cosmeticTrack && it.poolCents==0L && it.guildXpCommand.isEmpty() }) }
        verify(exactly=0) { guilds.depositToVault(b,any(),any()) }
    }

    @Test fun optionalLegacyOppositionNeverLoosensCosmeticRequirements() {
        val sink=mockk<MatchProgressionSink>(relaxed=true)
        every { guilds.allianceGraph() } returns mapOf(a to setOf(b),b to setOf(a))
        game(sink, CosmeticTrack.optIn(ProgressionPolicy()), RewardProtectionConfig(enabled=true,requireOpposition=false))
        verify(exactly=1) { guilds.depositToVault(a,10.0,any()) }
        verify(exactly=1) { sink.complete(match { it.opponents.isEmpty() },match { it.minimumOppositionSeconds == 120 }) }
    }

    @Test fun aCosmeticProviderFailureDoesNotSuppressOrdinaryPrizes() {
        val sink=mockk<MatchProgressionSink>()
        every { sink.complete(any(), any()) } throws IllegalStateException("provider down")
        game(sink, CosmeticTrack.optIn(ProgressionPolicy()))
        verify(exactly=1) { guilds.depositToVault(a,10.0,any()) }
        verify(exactly=1) { Bukkit.dispatchCommand(any(),any()) }
    }

    @Test fun `membership event invalidates earned contributor even when back in original guild`() {
        val sink=mockk<MatchProgressionSink>(relaxed=true)
        game(sink,ProgressionPolicy(enabled=true,minimumScoringSeconds=1,minimumOppositionSeconds=30)) { it.membershipChanged(ids[0]) }
        verify(exactly=1) { sink.complete(match { m -> m.contributions.none { c -> c.player==ids[0] && c.eligible } },any()) }
    }
}
