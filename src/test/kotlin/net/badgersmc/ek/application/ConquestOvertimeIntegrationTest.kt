package net.badgersmc.ek.application

import io.mockk.*
import net.badgersmc.ek.api.KothLifecycle
import net.badgersmc.ek.api.KothLifecycleEvent
import net.badgersmc.ek.config.*
import net.badgersmc.ek.domain.*
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.badgersmc.ek.infrastructure.persistence.*
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.*
import org.bukkit.entity.Player
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.time.*
import java.util.UUID

/** Real event coordination and a temporary SQLite payout journal; no live accounts or economy. */
class ConquestOvertimeIntegrationTest {
    @TempDir lateinit var folder: File
    private val world = mockk<World>()
    private val a = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val b = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val c = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val guilds = mockk<LumaGuildsAdapter>(relaxed = true)
    private val stats = mockk<SqlStatsRepository>(relaxed = true)
    private val webhook = mockk<net.badgersmc.ek.infrastructure.discord.DiscordWebhookService>(relaxed = true)
    private val store = mockk<RewardProtectionStore>(relaxed = true)
    private val lang = mockk<LangService>(relaxed = true)
    private val plain = PlainTextComponentSerializer.plainText()
    private val alice = mockk<Player>(relaxed = true)
    private val bob = mockk<Player>(relaxed = true)
    private val cole = mockk<Player>(relaxed = true)
    private val all = linkedMapOf(cole to c, alice to a, bob to b)
    private var point = emptySet<Player>()
    private var muted = emptySet<Player>()
    private var online = all.keys.toList()
    private var region = emptySet<Player>()
    private var now = Instant.parse("2026-12-12T20:00:00Z")
    private val clock = object : Clock() {
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }
    private val sounds = mutableListOf<Pair<Long, () -> Unit>>()
    private val history = mutableListOf<KothLifecycleEvent>()
    private val errors = mutableListOf<String>()
    private val zone = CaptureZone("hill", "world", Location(world, -7.0, 70.0, -7.0),
        Location(world, 7.0, 80.0, 7.0), 7.0, CaptureShape.CIRCLE)
    private val arena = KothArena("koth2", "conquest", zone, durationSeconds = 900, captureSeconds = 60,
        displayName = "WinterFell", captureSpeedBonuses = mapOf(1 to 4.0, 2 to 8.0))
    private var cfg = EnthusiaKothConfig(conquestOvertime = true, display = DisplayConfig(zoneBorder = false),
        rewards = mapOf("conquest" to RewardConfig(guildVaultMoney = 1000.0)))
    private lateinit var service: KothService
    private lateinit var event: KothEvent

    @BeforeEach fun setup() {
        mockkStatic(Bukkit::class)
        every { world.name } returns "world"
        every { Bukkit.getOnlinePlayers() } answers { online }
        every { Bukkit.getWorld(any<String>()) } returns null
        every { Bukkit.getConsoleSender() } returns mockk(relaxed = true)
        every { lang.msg(any(), *anyVararg()) } answers { Component.text(firstArg<String>()) }
        every { lang.msg("prefix", *anyVararg()) } returns Component.text("[KOTH] ")
        every { lang.raw(any()) } answers { firstArg<String>() } // simulate an older saved language file
        every { guilds.depositToVault(any(), any(), any()) } returns true
        every { guilds.allianceGraph() } returns emptyMap()
        every { store.reserve(any(), any(), any(), any(), any(), any(), any()) } returns true
        all.forEach { (player, team) ->
            val id = UUID.randomUUID()
            every { player.uniqueId } returns id
            every { player.name } returns when (player) { alice -> "Alice"; bob -> "Bob"; else -> "Cole" }
            every { player.isOnline } answers { player in online }
            every { player.isValid } returns true
            every { player.isDead } returns false
            every { player.gameMode } returns GameMode.SURVIVAL
            every { player.world } returns world
            every { player.location } answers { Location(world, if (player in point) 0.0 else 30.0, 75.0, 0.0) }
            every { player.firstPlayed } returns now.minusSeconds(864000).toEpochMilli()
            every { player.getStatistic(Statistic.PLAY_ONE_MINUTE) } returns 144000
            every { Bukkit.getPlayer(id) } answers { player.takeIf { it in online } }
            every { Bukkit.getOfflinePlayer(id) } returns player
            every { guilds.playerGuildId(player) } returns team.id
            every { guilds.playerGuildIds(id) } returns setOf(team.id)
            every { guilds.guildName(team.id) } returns when (team) { a -> "Enthusiast"; b -> "Challengers"; else -> "Others" }
        }
        every { guilds.protectionRoster() } returns ProtectionRoster(emptyMap(), all.entries.associate { it.key.uniqueId to setOf(it.value.id) })
    }

    @AfterEach fun cleanup() {
        unmockkAll()
        assertTrue(errors.isEmpty(), errors.joinToString())
    }

    private fun start(settings: KothArena = arena, teamMode: TeamMode = TeamMode.GUILD, sink: MatchProgressionSink? = null,
                      blitz: Boolean = false, audit: RewardProtectionStore = store, receipt: PaymentReceipt? = null,
                      preset: BlitzRule? = null) {
        val journal = SqlLegacyRewardJournal(SQLiteDataSource().apply { url = "jdbc:sqlite:" + folder.resolve("payout.db") }).also { it.init() }
        service = KothService(
            cfgLoader = { cfg }, stats = stats, economy = mockk(relaxed = true), guilds = guilds,
            displayService = mockk(relaxed = true), objectiveMarkerService = mockk(relaxed = true),
            fireworkService = mockk(relaxed = true), discordWebhook = webhook,
            zoneBorderService = mockk(relaxed = true), lang = lang, arenaResolver = { settings },
            queueStore = InMemoryEventQueueStore(), clock = clock, logger = { message, err -> if (err != null) errors += "$message: $err" },
            legacyRewards = journal, protectionStore = audit, lifecycleSink = history::add,
            notificationsEnabled = { it !in muted }, captureAudience = { _, p -> p in region },
            scheduleSound = { ticks, play -> sounds += ticks to play }, progressionSink = sink,
            progressionPolicy = { ProgressionPolicy(enabled = sink != null, minimumScoringSeconds = 1) },
        )
        if (preset != null) {
            val slot = WeeklyCalendar.occurrences(cfg, now.atZone(ZoneOffset.UTC).toLocalDate()).first()
            assertTrue(service.queueStart(settings, EventKind.SCHEDULED, slot.instant, slot.teamMode, slot.id))
            service.processQueue()
        } else if (blitz) {
            assertTrue(service.queueStart(settings, EventKind.SCHEDULED, now, teamMode, "blitz:2026-12-12:0:1500:r1of3:koth2:0"))
            service.processQueue()
        } else assertTrue(service.startEvent(settings, teamMode = teamMode, paymentReceipt = receipt))
        event = checkNotNull(service.activeEvent)
    }

    private fun sample(second: Long, vararg players: Player) {
        now = event.endsAt.plusSeconds(second)
        point = players.toSet()
        service.tick()
    }

    private fun tie() {
        sample(-3, alice)
        sample(-2, bob)
        sample(-1, alice, bob)
        assertEquals(mapOf(a to 4.0, b to 4.0), event.scores)
        sounds.clear()
    }

    private fun noPayout() {
        verify(exactly = 0) {
            guilds.depositToVault(any(), any(), any())
            stats.recordWin(any(), any(), any(), any())
            stats.recordRecognition(any(), any(), any())
        }
    }

    private fun startExplicitSoloHold(captureSeconds: Int) {
        val day = now.atZone(ZoneOffset.UTC).toLocalDate()
        cfg = cfg.copy(matchResolution = true, presenceScoring = true,
            arenas = mapOf(arena.id to ArenaConfig(family = arena.family)),
            schedule = ScheduleConfig(enabled = true, zone = ZoneOffset.UTC,
                weekly = WeeklySchedule(now.minusSeconds(86400), now, listOf(LocalTime.of(20, 0)),
                    listOf(arena.id), blitzRotationFrom = day,
                    blitzRotation = mapOf(day.dayOfWeek to List(4) { BlitzRule.SOLO_HOLD })),
                blitz = BlitzConfig(enabled = true, days = setOf(day.dayOfWeek), arenas = listOf(arena.id),
                    roundSeconds = 300, breakSeconds = 10, captureSeconds = captureSeconds)))
        start(settings = arena.copy(captureSpeedBonuses = emptyMap()), preset = BlitzRule.SOLO_HOLD)
    }

    @Test fun explicitSoloHoldDoesNotEndEarlyAndKeepsItsSoloRewardType() {
        startExplicitSoloHold(3)
        for (offset in -8L..-1L) {
            sample(offset, alice)
            assertSame(event, service.activeEvent)
        }
        assertTrue((event.scores.values.singleOrNull() ?: 0.0) >= 3)
        sample(0, alice)
        assertNull(service.activeEvent)
        assertEquals(TeamMode.SOLO.name, history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner?.mode)
        verify(exactly = 0) { guilds.depositToVault(any(), any(), any()) }
    }

    @Test fun shortContestedSoloHoldCanWinAtBuzzerWithoutNormalCaptureTarget() {
        startExplicitSoloHold(60)
        sample(-8, bob)
        sample(-7, bob)
        sample(-6, alice)
        sample(-5, alice)
        sample(-4, alice)
        sample(-3, alice, bob)
        sample(-2, alice, bob)
        sample(-1, alice, bob)
        assertTrue(event.scores.values.max() in 1.0..59.0)
        sample(0, alice, bob)
        assertEquals(alice.uniqueId, history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner?.id)
    }

    @Test fun `WinterFell tie stays live, resets, and pays exactly one bank once without changing points`() {
        start()
        tie()
        sample(0, alice)
        val overtime = checkNotNull(event.overtime)
        assertSame(event, service.activeEvent)
        assertEquals(1f, KothService.displayProgress(event, now))
        assertTrue(service.conflicts(arena))
        assertEquals(0, overtime.heldSeconds)
        for (second in 1L..9L) sample(second, alice)
        assertEquals(9, overtime.heldSeconds)
        sample(10, alice, cole)
        assertNull(event.currentController)
        assertEquals(0, overtime.heldSeconds)
        for (second in 11L..22L) sample(second, cole)
        assertNull(event.currentController)
        for (second in 23L..32L) sample(second, bob)
        noPayout()
        assertEquals(mapOf(a to 4.0, b to 4.0), event.scores)
        assertEquals(0, history.count { it.lifecycle == KothLifecycle.COMPLETED })
        sample(33, bob)
        sample(34, alice)
        sample(200, alice)
        assertNull(service.activeEvent)
        assertEquals(1, history.count { it.lifecycle == KothLifecycle.STARTED })
        val result = history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot
        assertEquals(event.id, result.eventId)
        assertEquals(b.id, result.winner?.id)
        assertEquals(mapOf(a.id to 4.0, b.id to 4.0), result.scores.mapKeys { it.key.id })
        assertEquals(11L, event.scoringParticipation.playerSeconds(b, bob.uniqueId))
        verify(exactly = 1) { guilds.depositToVault(b.id, 1000.0, any()) }
        verify(exactly = 0) { guilds.depositToVault(a.id, any(), any()); guilds.depositToVault(c.id, any(), any()) }
        verify(exactly = 1) { stats.recordWin(event.id, b.storageKey(), "koth2", any()) }
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("Challengers broke the deadlock") }) }
    }

    @Test fun `scoreless regulation pays the standard bank once and every time alias follows overtime`() {
        start()
        val papi = net.badgersmc.ek.infrastructure.papi.KothPlaceholderExpansion(
            service, mockk(relaxed = true), stats, guilds, { mapOf(arena.id to arena) }, clock)
        for (second in 0L..6L) sample(second, alice)
        assertEquals(0, event.scores.size)
        assertEquals(6, event.overtime?.heldSeconds)
        for (alias in listOf("current_timeleft", "currenttimeleft", "koth2_timeleft"))
            assertEquals("1m 24s", papi.onPlaceholderRequest(null, alias), alias)
        for (prefix in listOf("current", "koth2")) {
            assertEquals("60.0", papi.onPlaceholderRequest(null, prefix + "_capture_progress"))
            assertEquals("4s", papi.onPlaceholderRequest(null, prefix + "_capture_timeleft"))
        }
        verify(exactly = 1) { alice.sendActionBar(match<Component> { plain.serialize(it) == "OVERTIME  •  01:24  •  Enthusiast  6/10s" }) }
        for (second in 7L..11L) sample(second, alice)
        val result = history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot
        assertTrue(result.scores.isEmpty())
        assertEquals(a.id, result.winner?.id)
        assertEquals(event.endsAt.plusSeconds(90), result.endsAt)
        verify(exactly = 1) { guilds.depositToVault(a.id, 1000.0, any()); stats.recordWin(event.id, a.storageKey(), "koth2", any()) }
    }

    @Test fun `zero race allows a late capture and progression uses a single verified result instead of legacy money`() {
        cfg = cfg.copy(rewardProtection = RewardProtectionConfig(enabled = true, requireOpposition = false))
        val sink = mockk<MatchProgressionSink>(relaxed = true)
        start(sink = sink)
        sample(0)
        assertTrue(checkNotNull(event.overtime).openRace)
        for (second in 8L..18L) sample(second, cole)
        sample(19, alice)
        verify(exactly = 1) { store.reserve(event.id, any(), any(), any(), any(), any(), any()) }
        val winnerId = cole.uniqueId
        verify(exactly = 1) { sink.complete(match { m -> m.winner == c.storageKey() &&
            m.contributions.single { it.eligible }.player == winnerId }, any()) }
        verify(exactly = 1) { stats.recordWin(event.id, c.storageKey(), "koth2", any()) }
        verify(exactly = 0) { guilds.depositToVault(any(), any(), any()) }
    }

    @Test fun `protection can still reject a lone ten-second hold without reopening or paying`() {
        cfg = cfg.copy(rewardProtection = RewardProtectionConfig(enabled = true, requireOpposition = true))
        start()
        for (second in 0L..11L) sample(second, alice)
        assertNull(service.activeEvent)
        assertNull(history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner)
        verify(exactly = 1) { store.reject(event.id, any(), any(), match { it.contains("INSUFFICIENT_OPPOSITION") }) }
        verify(exactly = 1) { lang.msg("koth.no_winner_unopposed", *anyVararg()) }
        noPayout()
    }

    @Test fun `solo presence finalists hold through an outsider and settle once`() {
        cfg = cfg.copy(presenceScoring = true, conquestOvertime = false)
        start(teamMode = TeamMode.SOLO)
        sample(-2, alice, bob, cole)
        sample(-1, alice, bob)
        val frozen = event.scores.toMap()
        assertEquals(listOf(2.0, 2.0, 1.0), frozen.values.sortedDescending())
        sample(0, alice, bob)
        assertNotNull(event.overtime)
        for (second in 1L..10L) sample(second, alice, cole)
        assertEquals(frozen, event.scores)
        assertEquals(9, event.overtime?.heldSeconds)
        sample(11, alice, cole)
        assertNull(service.activeEvent)
        val playerId = alice.uniqueId
        verify(exactly = 1) { stats.recordWin(event.id, "solo:$playerId", arena.id, any()) }
        verify(exactly = 0) { guilds.depositToVault(any(), any(), any()) }
    }

    @Test fun `solo points use the online player rather than guild membership or a guild payout`() {
        start(teamMode = TeamMode.SOLO)
        for (second in 0L..10L) sample(second, alice)
        val playerId = alice.uniqueId
        assertEquals(playerId, history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner?.id)
        verify(exactly = 1) { stats.recordWin(event.id, "solo:$playerId", arena.id, any()) }
        verify(exactly = 0) { guilds.depositToVault(any(), any(), any()); Bukkit.getOfflinePlayer(any<UUID>()) }
    }

    @Test fun `zero hold does not override participation minimum or a disabled cue`() {
        cfg = cfg.copy(fairness = FairnessConfig(minimumParticipatingTeams = 2),
            display = cfg.display.copy(startTitle = false, actionbar = false),
            captureSounds = cfg.captureSounds.copy(enabled = false))
        start()
        for (second in 0L..11L) sample(second, alice)
        assertNull(service.activeEvent)
        assertTrue(sounds.isEmpty())
        verify(exactly = 0) {
            alice.showTitle(any<net.kyori.adventure.title.Title>())
            alice.sendActionBar(any<Component>())
            alice.playSound(any<Location>(), any<String>(), any<SoundCategory>(), any<Float>(), any<Float>())
        }
        verify(exactly = 1) { lang.msg("koth.no_winner_sides", *anyVararg()) }
        noPayout()
    }

    @Test fun `positive tie remains unawarded when contested at the bell`() {
        start()
        tie()
        sample(0, alice, bob)
        sample(89, alice, bob)
        sample(90, alice, bob)
        assertNull(service.activeEvent)
        assertNull(history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner)
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("The final bell tolls.") }) }
        verify(exactly = 1) { alice.sendActionBar(match<Component> { plain.serialize(it) == "OVERTIME  •  01:30  •  CONTESTED  •  Hold reset" }) }
        noPayout()
    }

    @Test fun `no participants at the cap, no payout and no intervention in the next event`() {
        start()
        online = emptyList()
        sample(0)
        sample(89)
        assertSame(event, service.activeEvent)
        sample(90)
        assertNull(service.activeEvent)
        assertNull(history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner)
        noPayout()
        assertTrue(service.startEvent(arena))
        assertNull(service.activeEvent?.overtime)
    }

    @Test fun `missed regulation and overtime windows are not replayed`() {
        start()
        tie()
        sample(120, alice)
        assertNull(service.activeEvent)
        assertNull(event.overtime)
        assertTrue(sounds.isEmpty())
        noPayout()
    }

    @Test fun `positive outright score wins at regulation even after its guild left the point`() {
        start()
        sample(-1, bob)
        sample(0, alice)
        assertNull(service.activeEvent)
        assertNull(event.overtime)
        verify(exactly = 1) { guilds.depositToVault(b.id, 1000.0, any()) }
    }

    @Test fun `default off is frozen and a mid-event config change cannot reopen a tie`() {
        cfg = cfg.copy(conquestOvertime = false)
        start()
        cfg = cfg.copy(conquestOvertime = true)
        tie()
        sample(0, alice)
        assertNull(service.activeEvent)
        assertNull(event.overtime)
        noPayout()
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = [false, true])
    fun `early tenth sample waits for ten full seconds and rechecks the hill before paying`(contest: Boolean) {
        start()
        sample(0, alice)
        for (i in 1L..10L) {
            now = event.endsAt.plusMillis(i * 1000 - 2)
            service.tick()
        }
        assertEquals(9, event.overtime?.heldSeconds)
        noPayout()
        val recheck = sounds.single { it.first == 1L }.second
        now = event.endsAt.plusMillis(10048)
        if (contest) point = setOf(alice, bob)
        recheck()
        recheck() // a stale callback cannot finish or pay the same event again
        if (contest) {
            assertEquals(0, event.overtime?.heldSeconds)
            assertSame(event, service.activeEvent)
            noPayout()
        } else {
            assertNull(service.activeEvent)
            verify(exactly = 1) { guilds.depositToVault(a.id, 1000.0, any()) }
        }
    }

    @Test fun `fixed Blitz slot never inherits overtime`() {
        start(blitz = true)
        sample(0, alice)
        assertNull(service.activeEvent)
        assertNull(event.overtime)
        noPayout()
    }

    @Test fun `one dramatic cue follows notification region, point, mute, disconnect and cancellation rules`() {
        start()
        muted = setOf(cole)
        region = setOf(bob, cole)
        sample(0, alice)
        sample(0, alice)
        sample(1, alice)
        assertEquals(listOf(4L, 12L, 26L), sounds.map { it.first })
        verify(exactly = 1) {
            alice.showTitle(any<net.kyori.adventure.title.Title>())
            bob.showTitle(any<net.kyori.adventure.title.Title>())
            alice.playSound(any<Location>(), "minecraft:item.goat_horn.sound.1", SoundCategory.PLAYERS, 0.75f, 0.8f)
            alice.sendMessage(match<Component> { plain.serialize(it).contains("The clock has struck zero.") })
        }
        verify(exactly = 0) { cole.showTitle(any<net.kyori.adventure.title.Title>()); cole.playSound(any<Location>(), any<String>(), any<SoundCategory>(), any<Float>(), any<Float>()) }
        online = listOf(alice, cole)
        sounds[0].second()
        muted = setOf(alice)
        sounds[1].second()
        muted = emptySet()
        service.shutdown()
        sounds[2].second()
        verify(exactly = 1) { alice.playSound(any<Location>(), "minecraft:entity.lightning_bolt.thunder", SoundCategory.PLAYERS, 0.4f, 0.65f) }
        verify(exactly = 0) {
            bob.playSound(any<Location>(), "minecraft:entity.lightning_bolt.thunder", any<SoundCategory>(), any<Float>(), any<Float>())
            alice.playSound(any<Location>(), "minecraft:block.bell.use", any<SoundCategory>(), any<Float>(), any<Float>())
        }
        noPayout()
    }

    @Test fun `direct allies follow the eligible holder even when they are first in the online list`() {
        every { guilds.allianceGraph() } returns mapOf(a.id to setOf(c.id))
        start(arena.copy(alliesHelp = true))
        tie()
        sample(0, cole, alice)
        assertEquals(a, event.currentController)
        for (second in 1L..10L) sample(second, cole)
        assertEquals(a.id, history.single { it.lifecycle == KothLifecycle.COMPLETED }.snapshot.winner?.id)
        assertEquals(0L, event.scoringParticipation.playerSeconds(a, cole.uniqueId))
        verify(exactly = 1) { guilds.depositToVault(a.id, 1000.0, any()) }
    }

    private fun earnedFinish() {
        cfg = cfg.copy(matchResolution = true, conquestOvertime = false, serverFirstsEnabled = true)
    }

    private fun terminal() = history.single { it.lifecycle == KothLifecycle.COMPLETED || it.lifecycle == KothLifecycle.CANCELLED }

    private fun officialFixture(mode: TeamMode): Pair<ScheduleService,SqlStatsRepository> {
        // Score's existing action-bar looks up an OfflinePlayer even for online controllers.
        all.keys.forEach { player ->
            val id = player.uniqueId
            every { Bukkit.getOfflinePlayer(id) } returns player
        }
        val launch = Instant.parse("2026-12-18T18:00:00Z")
        val family = if (mode == TeamMode.GUILD) "conquest" else "score"
        val venue = arena.copy(family = family)
        cfg = cfg.copy(matchResolution = true, serverFirstsEnabled = true,
            rewardProtection = RewardProtectionConfig(enabled = true, minimumOppositionSeconds = 1),
            schedule = ScheduleConfig(enabled = true, weekly = WeeklySchedule(launch.minusSeconds(86400),launch,
                listOf(LocalTime.of(13,0)),listOf("koth2"),pioneerMode = mode),
                blitz = BlitzConfig(enabled = true,days = setOf(DayOfWeek.FRIDAY),arenas = listOf("koth2"))),
            arenas = mapOf("koth2" to ArenaConfig(family = family)))
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:" + folder.resolve("official.db") }
        val results = SqlStatsRepository(ds).also { it.init() }
        assertTrue(results.blitzPioneer.arm(launch,now))
        val operational = FileOperationalStateStore(folder.resolve("schedule.dat"),folder.resolve("queue.dat"),
            logger = { msg, err -> errors += "$msg: $err" })
        service = KothService(
            cfgLoader = { cfg }, stats = results, economy = mockk(relaxed = true), guilds = guilds,
            displayService = mockk(relaxed = true), objectiveMarkerService = mockk(relaxed = true),
            fireworkService = mockk(relaxed = true), discordWebhook = webhook,
            zoneBorderService = mockk(relaxed = true), lang = lang, arenaResolver = { venue },
            queueStore = operational, clock = clock, logger = { msg,err -> if (err != null) errors += "$msg: $err" },
            legacyRewards = SqlLegacyRewardJournal(ds).also { it.init() },
            protectionStore = SqlRewardProtectionStore(ds).also { it.init() }, lifecycleSink = history::add,
            notificationsEnabled = { it !in muted },
        )
        now = launch
        return ScheduleService({ cfg },service,{ mapOf("koth2" to venue) },operational,clock,
            { _,_ -> },{ errors += it }) to results
    }

    private fun officialRound(calendar: ScheduleService, ordinal: Int, player: Player?, opponent: Player?) {
        now = cfg.schedule.weekly!!.blitzFrom.plusSeconds((ordinal - 1) * cfg.schedule.blitz.slotSeconds)
        calendar.tick()
        event = checkNotNull(service.activeEvent)
        assertEquals(ordinal, BlitzRound.parse(event.occurrenceId)?.round)
        if (opponent != null) sample(-3,opponent)
        if (player != null) { sample(-2,player); sample(-1,player) }
        sample(0)
        assertNull(service.activeEvent)
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(TeamMode::class)
    fun `Blitz Pioneer only follows a complete protected series not its first or last winner`(mode: TeamMode) {
        val (calendar,results) = officialFixture(mode)
        muted = setOf(cole)
        val order = listOf(alice,bob,bob,cole)
        order.forEachIndexed { index,player ->
            officialRound(calendar,index+1,player,if (player == bob) alice else bob)
            if (index < 3) {
                assertNull(results.blitzPioneer.title)
                assertNull(results.advancementHonors().blitzPioneer)
            }
        }
        assertEquals(4,results.allWins().values.sum())
        val winner = if (mode == TeamMode.GUILD) b else TeamId(mode,bob.uniqueId)
        val opener = if (mode == TeamMode.GUILD) a else TeamId(mode,alice.uniqueId)
        assertEquals(opener,results.serverFirst(mode)?.winner)
        val earned = results.advancementHonors()
        if (mode == TeamMode.GUILD) {
            assertEquals(setOf(alice.uniqueId), earned.firstStandard)
            assertNull(earned.firstVictor)
        } else {
            assertEquals(alice.uniqueId, earned.firstVictor)
            assertNull(earned.firstStandard)
        }
        assertEquals(setOf(bob.uniqueId), earned.blitzPioneer)
        assertEquals(winner,results.blitzPioneer.title?.champion?.winner)
        assertEquals(2,results.blitzPioneer.title?.wins)
        assertEquals(4,history.count { it.lifecycle == KothLifecycle.COMPLETED && it.snapshot.winner != null })
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("BLITZ PIONEER") }) }
        verify(exactly = 0) { cole.sendMessage(match<Component> { plain.serialize(it).contains("BLITZ PIONEER") }) }
        if (mode == TeamMode.GUILD) verify(exactly = 4) { guilds.depositToVault(any(),1000.0,any()) }
    }

    @Test fun `empty unopposed and stopped rounds cannot be promoted by the final win`() {
        val (calendar,results) = officialFixture(TeamMode.GUILD)
        officialRound(calendar,1,null,null)
        officialRound(calendar,2,alice,null)
        now = cfg.schedule.weekly!!.blitzFrom.plusSeconds(2 * cfg.schedule.blitz.slotSeconds)
        calendar.tick()
        assertTrue(service.forceEnd(announce = false))
        officialRound(calendar,4,bob,alice)
        assertNull(results.blitzPioneer.title)
        assertNull(results.advancementHonors().blitzPioneer)
        assertEquals(1,results.allWins().values.sum())
        verify(exactly = 1) { guilds.depositToVault(b.id,1000.0,any()) }
    }

    @Test fun `Blitz round can pay without opposition but never advances Pioneer and still respects repeat limits`() {
        val (calendar,results) = officialFixture(TeamMode.GUILD)
        cfg = cfg.copy(rewardProtection = cfg.rewardProtection.copy(allowUnopposedStandardWins = true))
        officialRound(calendar,1,alice,null)
        for (n in 2..4) officialRound(calendar,n,bob,alice)
        val owned = history.filter { it.lifecycle == KothLifecycle.COMPLETED }
        assertEquals(a.id,owned.first().snapshot.winner?.id)
        assertEquals(3,results.allWins().values.sum())
        assertEquals(1,owned.count { it.snapshot.reason == "UNRANKED:REPEATED_OPPONENT" })
        verify(exactly = 1) { guilds.depositToVault(a.id,1000.0,any()) }
        verify(exactly = 2) { guilds.depositToVault(b.id,1000.0,any()) }
        assertNull(results.blitzPioneer.title)
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:" + folder.resolve("official.db") }
        ds.connection.use { c ->
            c.createStatement().use { stmt ->
                stmt.executeQuery("SELECT status FROM koth_blitz_rounds ORDER BY ordinal").use { rows ->
                    val statuses = buildList { while (rows.next()) add(rows.getString(1)) }
                    assertEquals(listOf("VOID","RANKED","RANKED","VOID"),statuses)
                }
            }
        }
    }

    @Test fun `Blitz with 31 seconds of allied hill overlap awards the on-field winner only`() {
        val (calendar,results) = officialFixture(TeamMode.GUILD)
        val alliances = mapOf(a.id to setOf(b.id), b.id to setOf(a.id))
        every { guilds.allianceGraph() } returns alliances
        every { guilds.protectionRoster() } returns ProtectionRoster(
            alliances, all.entries.associate { it.key.uniqueId to setOf(it.value.id) },
        )
        cfg = cfg.copy(presenceScoring = true, rewardProtection = cfg.rewardProtection.copy(
            allowUnopposedStandardWins = true, minimumOppositionSeconds = 30,
        ))
        calendar.tick()
        event = checkNotNull(service.activeEvent)
        for (second in -34L..-4L) sample(second,alice,bob)
        sample(-3,bob)
        sample(-2,bob)
        assertEquals(mapOf(a to 31.0,b to 33.0),event.scores)
        sample(0)
        val result = terminal()
        assertEquals(KothLifecycle.COMPLETED,result.lifecycle)
        assertEquals(b.id,result.snapshot.winner?.id)
        verify(exactly = 1) { guilds.depositToVault(b.id,1000.0,any()) }
        assertEquals(1,results.allWins().values.sum())
        assertNull(results.blitzPioneer.title)
    }

    @Test fun `ordinary repeat opponent limit still disqualifies the series without deleting legitimate wins`() {
        val (calendar,results) = officialFixture(TeamMode.GUILD)
        for (n in 1..3) officialRound(calendar,n,alice,bob)
        officialRound(calendar,4,bob,alice)
        assertNull(results.blitzPioneer.title)
        assertEquals(3,results.allWins().values.sum())
        assertEquals(1,history.count { it.snapshot.reason == "UNRANKED:REPEATED_OPPONENT" })
        verify(exactly = 3) { guilds.depositToVault(any(),1000.0,any()) }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = ["capture", "score", "moving", "conquest"])
    fun `all public families adjudicate a still contested zero on confirmed entry order once`(family: String) {
        earnedFinish()
        every { Bukkit.getWorld("world") } returns world
        start(arena.copy(family = family, movingSquareSize = 2.0, keepInventory = true, rewardFamily = "conquest"))
        sample(-3)
        val outside = Location(world, 20.0, 75.0, 0.0)
        val inside = Location(world, 0.0, 75.0, 0.0)
        // Bob joins first, while the online-player iterator lists Alice first.
        service.objectiveCrossing(bob.uniqueId, outside, inside)
        service.objectiveCrossing(alice.uniqueId, outside, inside)
        sample(-2, alice, bob)
        sample(-1, alice, bob)
        sample(0, alice, bob)
        assertNotNull(event.overtime)
        sample(1, alice, bob)
        sample(89, alice, bob)
        sample(90, alice, bob)
        sample(91, alice)
        assertNull(service.activeEvent)
        val result = terminal().snapshot
        assertEquals(b.id, result.winner?.id)
        assertEquals("FIRST_ENTRY", result.reason)
        assertTrue(result.scores.isEmpty())
        assertTrue(event.scoringParticipation.snapshot().isEmpty())
        verify(exactly = 1) { guilds.depositToVault(b.id, 1000.0, any()) }
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("wins WinterFell on first confirmed entry.") }) }
        verify(exactly = 0) { webhook.sendNoWinner(any(), any()) }
    }

    @Test fun `judging a contested positive tie trusts the earliest objective action not login order`() {
        earnedFinish()
        start()
        sample(-4, bob)
        sample(-3)
        sample(-2, alice)
        sample(-1)
        sample(0, alice, bob)
        sample(1, alice, bob)
        sample(89, alice, bob)
        now = event.endsAt.plusMillis(90068)
        point = setOf(cole) // late entrants do not change the verdict
        service.tick()
        assertEquals("FIRST_CONTROL", terminal().snapshot.reason)
        assertEquals(b.id, terminal().snapshot.winner?.id)
        assertEquals(mapOf(a.id to 4.0, b.id to 4.0), terminal().snapshot.scores.mapKeys { it.key.id })
        verify(exactly = 1) { guilds.depositToVault(b.id, 1000.0, any()) }
    }

    @Test fun `fixed-slot Blitz decides at regulation from earned play, never opens overtime`() {
        earnedFinish()
        start(blitz = true)
        tie()
        sample(0, alice, bob)
        assertNull(event.overtime)
        assertNull(service.activeEvent)
        assertEquals(b.id, terminal().snapshot.winner?.id)
        assertEquals("PRESENCE", terminal().snapshot.reason)
        verify(exactly = 1) { guilds.depositToVault(b.id, 1000.0, any()) }
    }

    @Test fun `earlier Capture RESET control survives only in the judge ledger`() {
        earnedFinish()
        start(arena.copy(family = "capture", rewardFamily = "conquest"))
        sample(-3, alice)
        sample(-2, alice)
        sample(-1)
        assertTrue(event.scores.isEmpty())
        sample(0, alice, bob)
        sample(1, alice, bob)
        sample(90, bob, alice)
        assertEquals(a.id, terminal().snapshot.winner?.id)
        assertEquals("CONTROL", terminal().snapshot.reason)
        assertTrue(terminal().snapshot.scores.isEmpty())
        verify(exactly = 1) { guilds.depositToVault(a.id, 1000.0, any()) }
    }

    @Test fun `scoreless solo tiebreak uses confirmed entry without an offline identity lookup`() {
        earnedFinish()
        start(teamMode = TeamMode.SOLO)
        sample(-1)
        val from = Location(world, 20.0, 75.0, 0.0)
        val to = Location(world, 0.0, 75.0, 0.0)
        service.objectiveCrossing(bob.uniqueId, from, to)
        service.objectiveCrossing(alice.uniqueId, from, to)
        sample(0, alice, bob)
        sample(1, alice, bob)
        online = listOf(alice)
        sample(90)
        assertEquals(bob.uniqueId, terminal().snapshot.winner?.id)
        assertTrue(terminal().snapshot.scores.isEmpty())
        verify(exactly = 0) { Bukkit.getOfflinePlayer(any<UUID>()); guilds.depositToVault(any(), any(), any()) }
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("Bob wins WinterFell") }) }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = [true, false])
    fun `no eligible play and truly simultaneous evidence cancel instead of a manufactured completed match`(contested: Boolean) {
        earnedFinish()
        start()
        val players = if (contested) arrayOf(alice, bob) else emptyArray()
        sample(0, *players)
        sample(1, *players)
        sample(90, *players)
        assertEquals(KothLifecycle.CANCELLED, terminal().lifecycle)
        assertEquals(if (contested) "INDISTINGUISHABLE" else "NO_PLAY", terminal().snapshot.reason)
        assertNull(terminal().snapshot.winner)
        assertNull(service.activeEvent)
        verify(exactly = 1) { webhook.sendCancelled(event.id, any(), any()) }
        verify(exactly = 0) { stats.recordCandidate(any()); webhook.sendNoWinner(any(), any()); webhook.sendCapture(any(), any(), any(), any()) }
        noPayout()
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = [true, false])
    fun `unranked result names the victor only in presentation and never leaks a Guilds XP event`(opposition: Boolean) {
        earnedFinish()
        cfg = cfg.copy(rewardProtection = RewardProtectionConfig(enabled = true, requireOpposition = opposition),
            fairness = FairnessConfig(minimumParticipatingTeams = if (opposition) 0 else 2))
        val sink = mockk<MatchProgressionSink>(relaxed = true)
        start(sink = sink)
        sample(-1, alice)
        sample(0, alice)
        assertEquals(KothLifecycle.COMPLETED, terminal().lifecycle)
        assertNull(terminal().snapshot.winner)
        assertEquals(if (opposition) "UNRANKED:INSUFFICIENT_OPPOSITION" else "UNRANKED:INSUFFICIENT_SIDES",
            terminal().snapshot.reason)
        val rejection = if (opposition) "INSUFFICIENT_OPPOSITION" else "INSUFFICIENT_SIDES"
        verify(exactly = 1) { store.reject(event.id, arena.id, any(), match { it.startsWith(rejection + ";") }) }
        assertFalse(history.any { it.lifecycle == KothLifecycle.COMPLETED && !it.snapshot.privateTest &&
            it.snapshot.winner?.mode == "GUILD" })
        verify(exactly = 1) { sink.complete(match { it.winner == null && it.contributions.none { entry -> entry.eligible } }, any()) }
        verify(exactly = 1) { webhook.sendUnranked(event.id, any(), "Enthusiast") }
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("Enthusiast wins WinterFell on the hill. Unranked:") }) }
        verify(exactly = 0) { stats.recordCandidate(any()); webhook.sendCapture(any(), any(), any(), any()); webhook.sendNoWinner(any(), any()) }
        noPayout()
    }

    @Test fun `failed protection reservation cancels without winner, legacy payout, XP event or server first`() {
        earnedFinish()
        cfg = cfg.copy(rewardProtection = RewardProtectionConfig(enabled = true, requireOpposition = false))
        every { store.reserve(any(), any(), any(), any(), any(), any(), any()) } returns false
        start()
        sample(-1, alice)
        sample(0)
        assertEquals(KothLifecycle.CANCELLED, terminal().lifecycle)
        assertEquals("INVALID_EVIDENCE", terminal().snapshot.reason)
        assertNull(terminal().snapshot.winner)
        verify(exactly = 0) { stats.recordCandidate(any()); webhook.sendUnranked(any(), any(), any()) }
        noPayout()
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = [true, false])
    fun `confirmed repeat names the unranked winner but duplicate event cannot turn that into a credit`(presence: Boolean) {
        if (presence) cfg = cfg.copy(presenceScoring = true, matchResolution = false) else earnedFinish()
        val rules = RewardProtectionConfig(enabled = true, requireOpposition = true, minimumOppositionSeconds = 1,
            maximumRepeatedWins = 1)
        cfg = cfg.copy(rewardProtection = rules)
        val audit = SqlRewardProtectionStore(SQLiteDataSource().apply {
            url = "jdbc:sqlite:" + folder.resolve("history.db")
        }).also { it.init() }
        assertTrue(audit.reserve(UUID.randomUUID(), arena.id, setOf(a.storageKey()), setOf(b.storageKey()), now, rules, "fixture"))
        start(audit = audit)
        sample(-3, alice, bob)
        sample(-2, alice)
        sample(-1, alice)
        sample(0)
        assertEquals(KothLifecycle.COMPLETED, terminal().lifecycle)
        assertEquals("UNRANKED:REPEATED_OPPONENT", terminal().snapshot.reason)
        assertNull(terminal().snapshot.winner)
        verify(exactly = 1) { alice.sendMessage(match<Component> { plain.serialize(it).contains("opponent limit reached") }) }
        verify(exactly = 1) { webhook.sendUnranked(event.id, any(), "Enthusiast") }
        verify(exactly = 0) { stats.recordCandidate(any()); webhook.sendCapture(any(), any(), any(), any()) }
        assertEquals(ReservationOutcome.DUPLICATE, audit.reserveOutcome(event.id, arena.id,
            setOf(a.storageKey()), setOf(b.storageKey()), now, rules, "retry"))
        noPayout()
    }

    @Test fun `capture overtime cannot be controlled through a rival even if the base mode permits it`() {
        earnedFinish()
        start(arena.copy(family = "capture", contestWhenMultipleCappers = false, rewardFamily = "conquest"))
        sample(0, alice)
        sample(1, alice)
        sample(2, alice, bob)
        assertNull(event.currentController)
        assertEquals(0, event.overtime?.heldSeconds)
        verify(exactly = 1) { alice.sendActionBar(match<Component> { plain.serialize(it).contains("CONTESTED") }) }
        for (second in 3L..13L) sample(second, bob)
        assertEquals(b.id, terminal().snapshot.winner?.id)
        verify(exactly = 1) { guilds.depositToVault(b.id, 1000.0, any()) }
    }

    @Test fun `unplayed paid slot settles once without inventing a win or refund`() {
        earnedFinish()
        val journal = mockk<PaymentJournal>()
        every { journal.update(any(), any()) } returns true
        val receipt = PaymentReceipt(alice.uniqueId, 15.0, StartSource.PLAYER_COMMAND, journal = journal)
        start(receipt = receipt)
        sample(0)
        sample(90)
        sample(91, alice)
        assertEquals(PaymentReceipt.State.SETTLED, receipt.state)
        verify(exactly = 1) { journal.update(receipt.transactionId, PaymentJournalStatus.SETTLED) }
        verify(exactly = 0) { journal.update(any(), PaymentJournalStatus.REFUNDING) }
        assertEquals(KothLifecycle.CANCELLED, terminal().lifecycle)
        noPayout()
    }

    @Test fun `staff cancellation aborts a favorable board and outstanding overtime callbacks cannot pay`() {
        earnedFinish()
        start()
        tie()
        sample(0, bob)
        sample(1, bob)
        assertTrue(service.forceEnd(announce = false))
        sounds.forEach { it.second() }
        sample(90, bob)
        assertEquals(CancellationReason.ADMINISTRATIVE.name, terminal().snapshot.reason)
        assertNull(terminal().snapshot.winner)
        assertEquals(KothLifecycle.CANCELLED, terminal().lifecycle)
        noPayout()
    }

    @Test fun `an interrupted clock cannot convert stale objective evidence into a winner`() {
        earnedFinish()
        start()
        tie()
        sample(0, alice)
        sample(1, alice)
        sample(200, alice)
        assertEquals("INVALID_EVIDENCE", terminal().snapshot.reason)
        assertNull(terminal().snapshot.winner)
        assertEquals(KothLifecycle.CANCELLED, terminal().lifecycle)
        noPayout()
    }
}
