package net.badgersmc.ek.application

import io.mockk.*
import net.badgersmc.ek.config.*
import net.badgersmc.ek.domain.*
import net.badgersmc.ek.infrastructure.bukkit.TextWidth
import net.badgersmc.ek.infrastructure.i18n.serverFirstLine
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.badgersmc.ek.infrastructure.persistence.*
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import net.lumalyte.lg.api.GuildSummary
import org.bukkit.*
import org.bukkit.command.ConsoleCommandSender
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.time.*
import java.util.UUID

class ServerFirstCompletionTest {
    @TempDir lateinit var directory: File
    private val ds by lazy { SQLiteDataSource().apply { url = "jdbc:sqlite:" + directory.resolve("koth.db") } }
    private val stats by lazy { SqlStatsRepository(ds).apply { init() } }
    private val guild = TeamId(TeamMode.GUILD, UUID.randomUUID())
    private val solo = TeamId(TeamMode.SOLO, UUID.randomUUID())
    private val guilds = mockk<LumaGuildsAdapter>(relaxed = true)
    private val messages = mutableListOf<Component>()
    private val plain = PlainTextComponentSerializer.plainText()
    private val world = mockk<World>()
    private val arena by lazy {
        KothArena("koth2", "conquest", CaptureZone("koth2", "world", Location(world, 0.0, 75.0, 0.0),
            Location(world, 10.0, 85.0, 10.0)), durationSeconds = 900, captureSeconds = 30,
            rewardFamily = "editor_4b4f544832", displayName = "WinterFell")
    }
    private var now = Instant.parse("2026-12-12T20:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
        override fun instant() = now
    }

    @BeforeEach fun setup() {
        mockkStatic(Bukkit::class)
        val console = mockk<ConsoleCommandSender>(relaxed = true)
        every { console.sendMessage(capture(messages)) } just Runs
        every { Bukkit.getConsoleSender() } returns console
        every { Bukkit.getOnlinePlayers() } returns emptyList()
        every { Bukkit.getWorld(any<String>()) } returns null
        every { world.name } returns "world"
        every { Bukkit.getPlayer(any<UUID>()) } returns null
        every { Bukkit.getOfflinePlayer(solo.id) } returns mockk { every { name } returns "Vale" }
        every { guilds.getGuildSummary(guild.id) } returns GuildSummary(guild.id, "Evergreen", "EG", null)
        every { guilds.guildName(guild.id) } returns "EG"
        every { guilds.depositToVault(any(), any(), any()) } returns true
    }

    @AfterEach fun close() = unmockkAll()

    private fun game(enabled: Boolean = true, protection: Boolean = false) = KothService(
        cfgLoader = { EnthusiaKothConfig(serverFirstsEnabled = enabled, display = DisplayConfig(false),
            rewardProtection = RewardProtectionConfig(enabled = protection),
            rewards = mapOf("editor_4b4f544832" to RewardConfig(guildVaultMoney = 1000.0))) },
        stats = stats, economy = mockk(relaxed = true), guilds = guilds,
        displayService = mockk(relaxed = true), fireworkService = mockk(relaxed = true),
        discordWebhook = mockk(relaxed = true), zoneBorderService = mockk(relaxed = true),
        lang = mockk<LangService>(relaxed = true).also { every { it.msg(any(), *anyVararg()) } returns Component.empty() },
        arenaResolver = { arena }, queueStore = InMemoryEventQueueStore(), clock = clock, logger = { _, _ -> },
        legacyRewards = SqlLegacyRewardJournal(ds).also { it.init() },
    )

    private fun play(service: KothService, side: TeamId, score: Double = 1.0): UUID {
        assertTrue(service.startEvent(arena, kind = EventKind.ADMIN, teamMode = side.mode))
        val event = checkNotNull(service.activeEvent)
        event.scores[side] = score
        now = now.plusSeconds(900)
        service.tick()
        assertNull(service.activeEvent)
        return event.id
    }

    private fun announcements() = messages.map(plain::serialize).filter { it.contains("SERVER FIRST") }

    @Test fun `slightly delayed manual opener seals one ordinary proof without firsts or protection and normal payout stays intact`() {
        // The service module initializes both journal schemas even when the protection policy is disabled.
        SqlRewardProtectionStore(ds).init()
        now = now.plusSeconds(307)
        val service = game(enabled = false, protection = false)
        val opener = play(service, guild)
        val receipt = checkNotNull(stats.winterFellOpeningProof())
        assertEquals(opener.toString(), receipt["event"])
        assertEquals(guild.id.toString(), receipt["guild"])
        assertEquals(now.minusSeconds(900).toEpochMilli().toString(), receipt["started"])
        assertNull(stats.serverFirst(TeamMode.GUILD))
        assertTrue(announcements().isEmpty())
        // A second legitimate guild win after the opener must not create another balance or replace this one.
        play(service, guild)
        assertEquals(receipt, stats.winterFellOpeningProof())
        assertEquals(2, stats.totalWins(guild.storageKey()))
        verify(exactly = 2) { guilds.depositToVault(guild.id, 1000.0, any()) }
        verify(exactly = 0) { Bukkit.dispatchCommand(any(), any()) }
        ds.connection.use { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT COUNT(*) FROM koth_reward_audit").use { r ->
                    assertTrue(r.next()); assertEquals(0, r.getInt(1))
                }
            }
        }
    }

    @Test fun `manual WinterFell awards one first per mode without touching the ordinary bank prize`() {
        val service = game()
        val opening = play(service, guild)
        play(service, guild)
        val firstSolo = play(service, solo)
        play(service, solo)
        assertEquals(opening, stats.serverFirst(TeamMode.GUILD)?.eventId)
        assertEquals(firstSolo, stats.serverFirst(TeamMode.SOLO)?.eventId)
        assertEquals(2, stats.totalWins(guild.storageKey()))
        assertEquals(2, stats.totalWins(solo.storageKey()))
        verify(exactly = 2) { guilds.depositToVault(guild.id, 1000.0, any()) }
        verify(exactly = 0) { Bukkit.dispatchCommand(any(), any()) }
        val lines = announcements()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("First Standard") && lines[0].contains("Evergreen") && lines[0].contains("WinterFell"))
        assertTrue(lines[1].contains("First Victor") && lines[1].contains("Vale"))
    }

    @Test fun `an empty result private rehearsal and force-stop leave both slots open`() {
        val s = game()
        play(s, guild, 0.0)
        // Conquest does not support private rehearsals; use the normal private score fixture.
        assertTrue(s.startPrivateTest(arena.copy(family = "score"), UUID.randomUUID(), EnthusiaKothConfig(), TeamMode.GUILD,
            PrivateTestAccess.OWNER_ONLY, false))
        s.activeEvent!!.scores[guild] = 3.0
        now = now.plusSeconds(900)
        s.tick()
        assertTrue(s.startEvent(arena, kind = EventKind.ADMIN, teamMode = TeamMode.SOLO))
        s.activeEvent!!.scores[solo] = 1.0
        assertTrue(s.forceEnd(announce = false))
        assertTrue(announcements().isEmpty())
        assertTrue(stats.allWins().isEmpty())
        TeamMode.entries.forEach { assertNull(stats.serverFirst(it)) }
    }

    @Test fun `a protected result without verified opposition cannot claim a first`() {
        every { guilds.protectionRoster() } returns ProtectionRoster(mapOf(guild.id to emptySet()), emptyMap())
        every { guilds.allianceGraph() } returns mapOf(guild.id to emptySet())
        SqlRewardProtectionStore(ds).init()
        play(game(protection = true), guild)
        assertNull(stats.winterFellOpeningProof())
        assertTrue(stats.allWins().isEmpty())
        assertNull(stats.serverFirst(TeamMode.GUILD))
        assertTrue(announcements().isEmpty())
    }

    @Test fun `disabled setting leaves stats intact and later enable does not invent a first`() {
        play(game(enabled = false), guild)
        play(game(), guild)
        assertEquals(2, stats.totalWins(guild.storageKey()))
        assertNull(stats.serverFirst(TeamMode.GUILD))
        assertTrue(announcements().isEmpty())
    }

    @Test fun `accepted result requires matching public mode not a positive regulation score`() {
        val event = KothEvent(UUID.randomUUID(), arena, now, now.plusSeconds(900),
            state = EventState.COMPLETED, teamMode = TeamMode.GUILD, source = EventKind.ADMIN)
        assertTrue(event.scores.isEmpty())
        val first = checkNotNull(ServerFirst.candidate(event, guild, now) { "Evergreen" })
        assertEquals("Updated", first.displayName("Updated"))
        assertEquals("Evergreen", first.displayName(null))
        assertEquals("Evergreen", first.displayName("<red>markup"))
        assertNull(ServerFirst.candidate(event, solo, now) { "Vale" })
        assertNull(ServerFirst.candidate(event.copy(source = EventKind.PRIVATE_TEST), guild, now) { "Test" })
        assertNull(ServerFirst.candidate(event.copy(state = EventState.CANCELLED), guild, now) { "Test" })
        val unknown = first.copy(winner = solo, nameAtWin = null)
        assertEquals("Unknown player", unknown.displayName(solo.id.toString().take(8)))
        assertEquals("First Victor  |  Vale", plain.serialize(unknown.serverFirstLine("Vale", ZoneOffset.UTC)))
        assertTrue(TextWidth.of(first.serverFirstLine("W".repeat(64), ZoneOffset.UTC)) <= 232)
    }
}
