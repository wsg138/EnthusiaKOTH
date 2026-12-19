package net.badgersmc.ek.di

import net.badgersmc.ek.infrastructure.i18n.arenaComponent
import net.badgersmc.ek.infrastructure.i18n.nextBlitzVenue
import net.badgersmc.ek.infrastructure.i18n.arenaMsg
import net.enthusia.loreitems.api.v1.CrownFirstAwardV1
import net.badgersmc.ek.infrastructure.i18n.registerKothTags
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import net.badgersmc.ek.EnthusiaKothPlugin
import net.badgersmc.ek.application.CancellationReason
import net.badgersmc.ek.application.DisplayService
import net.badgersmc.ek.application.EventStarter
import net.badgersmc.ek.application.FireworkCelebrationService
import net.badgersmc.ek.application.FlareService
import net.badgersmc.ek.application.KothService
import net.badgersmc.ek.application.ObjectiveMarkerService
import net.badgersmc.ek.application.PaymentJournalEntry
import net.badgersmc.ek.application.PaymentJournalStatus
import net.badgersmc.ek.application.PaymentRecoveryAction
import net.badgersmc.ek.application.PaymentRecoveryPolicy
import net.badgersmc.ek.application.PendingRefundRecovery
import net.badgersmc.ek.application.PendingRefundRecoveryAttempt
import net.badgersmc.ek.application.PendingRefundRecoveryResult
import net.badgersmc.ek.application.ScheduleService
import net.badgersmc.ek.application.StartService
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.config.LockConfig
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.LockState
import net.badgersmc.ek.infrastructure.bukkit.ConfigLoader
import net.badgersmc.ek.infrastructure.bukkit.KothCommand
import net.badgersmc.ek.infrastructure.bukkit.KothListeners
import net.badgersmc.ek.infrastructure.discord.DiscordWebhookService
import net.badgersmc.ek.infrastructure.display.ZoneBorderService
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.badgersmc.ek.infrastructure.papi.KothPlaceholderExpansion
import net.badgersmc.ek.infrastructure.persistence.FileOperationalStateStore
import net.badgersmc.ek.infrastructure.persistence.FilePaymentJournal
import net.badgersmc.ek.infrastructure.persistence.SqlStatsRepository
import net.badgersmc.ek.infrastructure.protection.RegionProtectionListener
import net.badgersmc.ek.infrastructure.protection.NewbieArenaEntryListener
import net.badgersmc.ek.infrastructure.protection.NewbieCapturePoints
import net.badgersmc.ek.infrastructure.protection.NewbieProtectionLookup
import net.badgersmc.ek.infrastructure.protection.NewbieProtectionState
import net.badgersmc.ek.infrastructure.protection.RegionProtectionService
import net.badgersmc.ek.infrastructure.protection.WorldGuardRegionService
import net.badgersmc.ek.infrastructure.restriction.RestrictionListener
import net.badgersmc.ek.infrastructure.restriction.RestrictionService
import net.badgersmc.ek.infrastructure.restriction.RuleSet
import net.badgersmc.ek.infrastructure.vault.VaultEconomyAdapter
import net.badgersmc.nexus.i18n.LangService
import net.badgersmc.nexus.i18n.Locale as NexusLocale
import org.bukkit.Bukkit
import org.bukkit.Location
import java.io.File
import java.time.Clock
import javax.sql.DataSource

class ServiceModule(private val plugin: EnthusiaKothPlugin) {
    private val configLoader = ConfigLoader(plugin)
    private val clock: Clock = Clock.systemUTC()
    private val progressionSettings = net.badgersmc.ek.infrastructure.bukkit.ProgressionSettings(plugin)
    private val notificationPreferences = net.badgersmc.ek.infrastructure.bukkit.PlayerNotificationPreferences(org.bukkit.NamespacedKey(plugin, "notifications-disabled"))
    @Volatile private var _config: EnthusiaKothConfig = configLoader.load()
    @Volatile private var _arenas: Map<String, KothArena> = configLoader.loadArenas()

    fun config(): EnthusiaKothConfig = _config
    fun arenas(): Map<String, KothArena> = _arenas

    private fun countOnlineSides(mode: net.badgersmc.ek.domain.TeamMode): Int {
        val players = Bukkit.getOnlinePlayers().filter { it.isValid && !it.isDead && it.gameMode != org.bukkit.GameMode.SPECTATOR }
        if (!config().rewardProtection.enabled) return players.mapNotNull {
            if (mode == net.badgersmc.ek.domain.TeamMode.SOLO) it.uniqueId else lumaGuildsAdapter.playerGuildId(it)
        }.distinct().size
        val roster = lumaGuildsAdapter.protectionRoster()
        val match = net.badgersmc.ek.application.ProtectedMatch(config().rewardProtection, mode, roster)
        return match.sideCount(players.mapNotNull { player ->
            val evidence = net.badgersmc.ek.application.AccountEvidence(java.time.Instant.ofEpochMilli(player.firstPlayed),
                player.getStatistic(org.bukkit.Statistic.PLAY_ONE_MINUTE).toLong() / 20)
            if (!match.accountEligible(evidence, clock.instant())) null
            else match.team(player.uniqueId, lumaGuildsAdapter.playerGuildIds(player.uniqueId))
        })
    }

    fun setLockState(state: LockState) {
        plugin.config.set("locks.state", state.name)
        plugin.saveConfig()
        _config = _config.copy(locks = LockConfig(state))
    }

    fun bindArenaRegion(arenaId: String, worldName: String, regionId: String): String {
        if (kothService.activeEvent != null || kothService.queuedEvents().isNotEmpty()) return plainSetupBusy()
        if (arenaId !in config().arenas) return "Unknown KOTH arena '$arenaId'."
        if (!worldGuardRegionService.exists(worldName, regionId)) {
            return "WorldGuard region '$regionId' does not exist in world '$worldName'."
        }
        plugin.config.set("arenas.$arenaId.world", worldName)
        plugin.config.set("arenas.$arenaId.worldguard-region", regionId)
        plugin.saveConfig()
        reload()
        return "Bound KOTH arena '$arenaId' to WorldGuard region '$regionId' in '$worldName'."
    }

    fun setArenaCenter(arenaId: String, location: Location): String {
        if (kothService.activeEvent != null || kothService.queuedEvents().isNotEmpty()) return plainSetupBusy()
        if (arenaId !in config().arenas) return "Unknown KOTH arena '$arenaId'."
        val world = location.world ?: return "Unable to resolve your current world."
        val x = location.blockX + 0.5
        val y = location.y
        val z = location.blockZ + 0.5
        plugin.config.set("arenas.$arenaId.world", world.name)
        plugin.config.set("arenas.$arenaId.center.x", x)
        plugin.config.set("arenas.$arenaId.center.y", y)
        plugin.config.set("arenas.$arenaId.center.z", z)
        plugin.saveConfig()
        reload()
        return "Set KOTH arena '$arenaId' capture center to $x, ${"%.2f".format(y)}, $z in '${world.name}'."
    }

    fun setArenaEnabled(arenaId: String, enabled: Boolean): String {
        if (kothService.activeEvent != null || kothService.queuedEvents().isNotEmpty()) return plainSetupBusy()
        if (arenaId !in config().arenas) return "Unknown KOTH arena '$arenaId'."
        plugin.config.set("arenas.$arenaId.enabled", enabled)
        plugin.saveConfig()
        reload()
        return "KOTH arena '$arenaId' is now ${if (enabled) "enabled" else "disabled"}."
    }

    /** Reloads everything. A running KOTH is ended; with [announceEnded] its players are told. */
    fun reload(announceEnded: Boolean = false) {
        scheduleService.flush()
        kothService.shutdown(CancellationReason.RELOAD, announce = announceEnded)
        scheduleService.reload()
        restrictionService.clear()
        configLoader.reload()
        _config = configLoader.load()
        _arenas = configLoader.loadArenas()
        preparePioneer(statsRepository)
        progressionSettings.reload()
        progressionClaims.clearReadiness()
        registerArenaIdentities()
        langService.reload()
        hologramService.reload()
        kothService.processQueue()
    }

    /**
     * Adds arenas whose world has loaded since the config was read, leaving loaded arenas and any running KOTH alone,
     * and finishes restoring any of them that a crash left built. Returns the arenas added.
     */
    fun addLateArenas(): Set<String> {
        val added = configLoader.loadArenas().filterKeys { it !in _arenas }
        if (added.isEmpty()) return emptySet()
        _arenas = _arenas + added
        registerArenaIdentities()
        arenaBuildService.recover(only = added.keys)
        scheduleService.onArenasLoaded(added.keys)
        hologramService.reload()
        kothService.processQueue()
        return added.keys
    }

    private fun plainSetupBusy() = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
        .serialize(langService.msg("setup.error.busy"))

    private val dataSource: DataSource by lazy {
        val cfg = HikariConfig().apply {
            jdbcUrl = "jdbc:sqlite:${File(plugin.dataFolder, "koth_stats.db").absolutePath}"
            driverClassName = "org.sqlite.JDBC"
            maximumPoolSize = 2
            connectionTestQuery = "SELECT 1"
            poolName = "EnthusiaKOTH-Pool"
        }
        HikariDataSource(cfg)
    }

    private val crownEnabled = CrownRelease.requested(
        quest = plugin.config.getBoolean("crown-quest.enabled"),
        recovery = plugin.config.getBoolean("crown-recovery.enabled"),
    )
    private val operationalState = FileOperationalStateStore(
        crownEvidence = crownEnabled,
        scheduleFile = File(plugin.dataFolder, "schedule-state.dat"),
        queueFile = File(plugin.dataFolder, "event-queue.dat"),
        logger = { message, error ->
            plugin.logger.severe(message)
            error?.let { plugin.logger.severe(it.stackTraceToString()) }
        },
    )
    private val paymentJournal = FilePaymentJournal(
        file = File(plugin.dataFolder, "payment-journal.dat"),
        logger = { message, error ->
            plugin.logger.severe(message)
            error?.let { plugin.logger.severe(it.stackTraceToString()) }
        },
    )

    val lumaGuildsAdapter = LumaGuildsAdapter()
    val langService = LangService(plugin, NexusLocale("en_US"), net.badgersmc.ek.infrastructure.i18n.KothLang::class.java)
        .also { it.registerKothTags() }
    val statsRepository = SqlStatsRepository(
        dataSource = dataSource,
        familyResolver = { arenaId -> arenas()[arenaId]?.family ?: arenaId },
        legacyStatsFile = File(plugin.dataFolder, "stats.yml"),
        logger = { message, error ->
            if (error == null) plugin.logger.info(message) else {
                plugin.logger.severe(message)
                plugin.logger.severe(error.stackTraceToString())
            }
        },
    ).also { stats ->
        // Run before loading the win journal, lifetime honors and counters into memory.
        runCatching {
            net.badgersmc.ek.infrastructure.persistence.OpeningCredit.run(
                dataSource, File(plugin.dataFolder, "first-standard-20261212.txt"), clock.instant()
            )
        }.onSuccess { applied ->
            if (applied) plugin.logger.info("WinterFell opening win and First Standard corrected. No rewards replayed.")
        }.onFailure { plugin.logger.severe("WinterFell First Standard correction failed: " + it.message) }
        stats.init()
        preparePioneer(stats)
    }

    private fun preparePioneer(stats: SqlStatsRepository) {
        val weekly = config().schedule.weekly ?: return
        if (weekly.pioneerMode == null) return
        runCatching { stats.blitzPioneer.arm(weekly.blitzFrom, clock.instant()) }
            .onSuccess { armed ->
                if (!armed) plugin.logger.severe("Blitz Pioneer not armed before launch or cutoff changed; no title until reviewed")
            }.onFailure { plugin.logger.severe("Blitz Pioneer unavailable; review the stats ledger: ${it.message}") }
    }

    val fireworkService = FireworkCelebrationService(plugin)
    val discordWebhook = DiscordWebhookService(
        plugin,
        { config().discord.webhookUrl },
        { config().discord.enabled },
        lumaGuildsAdapter,
        templates = { config().discord.embeds },
        startRoleId = { config().discord.startRoleId },
    )
    val zoneBorderService = ZoneBorderService(plugin)
    val restrictionService = RestrictionService(
        rulesForArena = { arenaId ->
            val family = arenas()[arenaId]?.family?.lowercase() ?: arenaId.lowercase()
            if (config().followWarzoneCombat) RuleSet.PERMISSIVE else config().rules.rules[family] ?: RuleSet.PERMISSIVE
        },
    )
    val worldGuardRegionService = WorldGuardRegionService()
    private fun captureAudience(event: net.badgersmc.ek.domain.KothEvent, player: org.bukkit.entity.Player): Boolean =
        config().captureNotificationRegions.any { region ->
            worldGuardRegionService.contains(event.arena.zone.worldName, region, player.location)
        }
    val displayService: DisplayService = DisplayService(plugin, langService, canonicalGuildName = lumaGuildsAdapter::guildHudName) { player ->
        notificationPreferences.enabled(player) && kothService.activeEvent?.let { captureAudience(it, player) } == true
    }.also {
        plugin.server.pluginManager.registerEvents(it, plugin)
    }
    val objectiveMarkerService = ObjectiveMarkerService()
    val vaultEconomy = VaultEconomyAdapter(plugin)
    private val pendingRefundRecovery = PendingRefundRecovery(
        journal = paymentJournal,
        economy = vaultEconomy,
        logger = { message, error ->
            plugin.logger.severe(message)
            error?.let { plugin.logger.severe(it.stackTraceToString()) }
        },
    )
    private var refundProviderUnavailableLogged = false
    private val progressionStore = net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore(dataSource,progressionSettings::policy).also {
        it.init()
        plugin.server.servicesManager.register(net.badgersmc.ek.api.KothProgressionV1::class.java,it,plugin,org.bukkit.plugin.ServicePriority.Normal)
    }
    // Keep the optional provider and every Crown database/worker behind the same release boundary.
    private inner class CrownModule {
        val crownEvents = net.badgersmc.ek.infrastructure.persistence.SqlCrownEventStore(dataSource).also { it.init() }
        val crownCredits = net.badgersmc.ek.infrastructure.persistence.SqlCrownQuestCredits(dataSource).also { it.init() }
        val crownRecovery = net.badgersmc.ek.infrastructure.bukkit.CrownRecoveryRuntime(plugin,dataSource,crownEvents)
        val matchCompletion: net.badgersmc.ek.application.MatchProgressionSink = object : net.badgersmc.ek.application.MatchProgressionSink {
            override fun complete(match: net.badgersmc.ek.application.VerifiedMatch) = complete(match, progressionSettings.policy())

            override fun complete(match: net.badgersmc.ek.application.VerifiedMatch, frozenPolicy: net.badgersmc.ek.application.ProgressionPolicy) {
                progressionStore.complete(match, frozenPolicy)
                crownRecovery.complete(match.eventId)
                val settings = plugin.config.getConfigurationSection("crown-quest") ?: return
                if (!settings.getBoolean("enabled")) return
                val revision = settings.getString("revision") ?: return
                val cutover = settings.getString("cutover")?.let(java.time.Instant::parse) ?: return
                val creditRules = net.badgersmc.ek.infrastructure.persistence.CrownCreditRules(true, cutover, revision)
                val requirements = net.badgersmc.ek.application.CrownQuestRequirements(true, settings.getInt("wins"),
                    settings.getLong("scoring-seconds"), settings.getInt("distinct-days"))
                if (match.at.isBefore(cutover)) return
                val intent = crownEvents.processProtectedResult(match.eventId, creditRules, requirements, crownCredits) ?: return
                val provider = try {
                    plugin.server.servicesManager.load(CrownFirstAwardV1::class.java)
                } catch (_: NoClassDefFoundError) { null }
                if (provider == null) {
                    plugin.logger.warning("First Crown award " + intent.match + " needs a configured LoreItems first-award provider.")
                    return
                }
                provider.stageVerifiedWinner(intent.match, intent.winner).whenComplete { staged, error ->
                    if (error != null || staged != true) plugin.logger.log(java.util.logging.Level.WARNING,
                        "First Crown award " + intent.match + " requires custody review.", error)
                }
            }
        }
    }

    private val crown = if (crownEnabled) CrownModule() else null

    private val progressionClaims = net.badgersmc.ek.infrastructure.bukkit.ProgressionClaims(plugin,progressionStore,vaultEconomy)

    fun refreshRewardReadiness() {
        val policy = progressionSettings.policy()
        if (policy.enabled && policy.integrity.requireReadiness) progressionClaims.definitionIssues(policy)
        else progressionClaims.clearReadiness()
    }

    private fun rewardedStartIssues(arena: KothArena): List<String> {
        val p=progressionSettings.policy()
        if (!p.enabled || !p.integrity.requireReadiness) return emptyList()
        val issues=buildList {
            if (Bukkit.getWorld(arena.zone.worldName)==null) add("World is unavailable")
            arena.worldGuardRegion?.let { region ->
                if (worldGuardRegionService.bounds(arena.zone.worldName,region)==null) add("WorldGuard region is unavailable")
            }
            if (runCatching { lumaGuildsAdapter.protectionRoster()!=null }.getOrDefault(false).not()) add("Guild alliance roster is unavailable")
            if (p.poolCents>0 && !vaultEconomy.isAvailable()) add("Reward economy is unavailable")
            addAll(progressionClaims.definitionIssues(p))
        }
        return net.badgersmc.ek.application.RewardedStartReadiness.issues(p,arena.id,config().rewardProtection.enabled,issues)
    }

    private fun progressionArenaIdentity(arena: KothArena): String {
        // Physical objective center, independent of names/modes/radius and shared protection regions.
        val zone=arena.zone
        val center=listOf((zone.minX+zone.maxX)/2,(zone.minY+zone.maxY)/2,(zone.minZ+zone.maxZ)/2)
            .map { java.math.BigDecimal.valueOf(it).setScale(3,java.math.RoundingMode.HALF_UP).toPlainString() }
        val geometry=(listOf(zone.worldName)+center).joinToString("|")
        return progressionStore.arenaIdentity(arena.id,geometry)
    }

    private fun registerArenaIdentities() {
        arenas().values.forEach { arena -> progressionArenaIdentity(arena) }
    }

    val kothService: KothService = KothService(
        cfgLoader = { config() },
        stats = statsRepository,
        protectionStore = net.badgersmc.ek.infrastructure.persistence.SqlRewardProtectionStore(dataSource).also { it.init() },
        legacyRewards = net.badgersmc.ek.infrastructure.persistence.SqlLegacyRewardJournal(dataSource).also { it.init() },
        progressionSink = crown?.matchCompletion ?: progressionStore,
        bindScheduledMatch = crown?.let { module ->
            { queued, match ->
                queued.occurrenceId?.let { id -> module.crownRecovery.canStart(id) && module.crownEvents.bindScheduledMatch(id, queued.arenaId,
                    queued.scheduledAt, queued.teamMode == net.badgersmc.ek.domain.TeamMode.SOLO, match) } ?: true
            }
        },
        acknowledgeDiscarded = crown?.let { module ->
            { queued ->
                queued.occurrenceId?.let { id ->
                    module.crownEvents.acknowledgeDiscard(id,queued.arenaId,queued.scheduledAt,queued.activationId).also { acknowledged ->
                        if (acknowledged) module.crownRecovery.retireEmptyBindings()
                    }
                } ?: true
            }
        },
        progressionPolicy = progressionSettings::policy,
        rewardedStartIssues = ::rewardedStartIssues,
        arenaIdentity = ::progressionArenaIdentity,
        economy = vaultEconomy,
        guilds = lumaGuildsAdapter,
        displayService = displayService,
        objectiveMarkerService = objectiveMarkerService,
        fireworkService = fireworkService,
        discordWebhook = discordWebhook,
        zoneBorderService = zoneBorderService,
        lang = langService,
        arenaResolver = { arenas()[it] },
        queueStore = operationalState,
        clock = clock,
        logger = { message, error ->
            plugin.logger.severe(message)
            error?.let { plugin.logger.severe(it.stackTraceToString()) }
        },
        eventTerminated = restrictionService::clearEvent,
        lifecycleSink = {
            if(it.lifecycle==net.badgersmc.ek.api.KothLifecycle.CANCELLED ||
                (it.lifecycle==net.badgersmc.ek.api.KothLifecycle.COMPLETED && it.snapshot.winner==null)) crown?.crownRecovery?.cancelled(it.snapshot.eventId)
            plugin.server.pluginManager.callEvent(it)
        },
        arenasOverlap = overlap@ { a, b ->
            if (a.zone.worldName != b.zone.worldName) return@overlap false
            fun bounded(arena: KothArena): KothArena? {
                val id = arena.worldGuardRegion ?: return arena
                val bounds = worldGuardRegionService.bounds(arena.zone.worldName, id) ?: return null
                return arena.copy(worldGuardRegion = null, protectedRegion = bounds)
            }
            val left = bounded(a) ?: return@overlap true
            val right = bounded(b) ?: return@overlap true
            net.badgersmc.ek.application.EventConcurrency.overlaps(left, right)
        },
        notificationsEnabled = notificationPreferences::enabled,
        toggleNotifications = notificationPreferences::toggle,
        captureAudience = ::captureAudience,
        scheduleSound = { delay, task -> plugin.server.scheduler.runTaskLater(plugin, Runnable { task() }, delay) },
        blitzRoundStarted = { round, event -> announceBlitzRound(round, event) },
        arenaWarmup = { arena -> arenaBuildService.warmupSeconds(arena.id) },
        liveEffects = { event, audience -> net.badgersmc.ek.infrastructure.bukkit.KothOpening.play(plugin, langService, config().display, event, audience) },
    )

    /** Names the round and, unless it is the last, where and when the chain moves next. */
    private fun announceBlitzRound(round: net.badgersmc.ek.application.BlitzRound, event: net.badgersmc.ek.domain.KothEvent) {
        if (event.isPrivateTest) return
        val arena = event.arena.name.arenaComponent().let { name ->
            event.blitzRule?.let { name.append(net.kyori.adventure.text.Component.text(" · ${it.label}")) } ?: name
        }
        val next = scheduleService.blitzRounds(round).getOrNull(round.round)
        val message = if (round.isLast || next == null) langService.arenaMsg("blitz.final_round", "arena" to arena, "rounds" to round.rounds.toString())
        else langService.arenaMsg("blitz.round", "arena" to arena, "round" to round.round.toString(), "rounds" to round.rounds.toString(),
            "next" to nextBlitzVenue(next.arenaId, arenas()[next.arenaId], config()).let { name ->
                net.badgersmc.ek.application.BlitzRound.parse(next.id)?.rule(config().schedule.weekly)?.let {
                    name.append(net.kyori.adventure.text.Component.text(" · ${it.label}"))
                } ?: name
            },
            "time" to formatSeconds(java.time.Duration.between(clock.instant(), next.instant).seconds.coerceAtLeast(0)))
        Bukkit.getOnlinePlayers().filter(notificationPreferences::enabled).forEach { it.sendMessage(message) }
    }

    private fun formatSeconds(total: Long): String = if (total >= 60) "${total / 60}m ${total % 60}s" else "${total}s"
    val startService = StartService(
        config = { config() },
        pluginReady = { plugin.isEnabled },
        hasConflictingEvent = { kothService.activeEvent != null },
        arenaConflict = kothService::conflicts,
        economy = vaultEconomy,
        starter = object : EventStarter {
            override fun start(
                arena: KothArena,
                kind: net.badgersmc.ek.domain.EventKind,
                delaySeconds: Int,
                payment: net.badgersmc.ek.application.PaymentReceipt?,
            ): Boolean = kothService.startEvent(
                arena = arena,
                kind = kind,
                delaySeconds = delaySeconds,
                paymentReceipt = payment,
            )

            override fun start(
                arena: KothArena,
                kind: net.badgersmc.ek.domain.EventKind,
                delaySeconds: Int,
                payment: net.badgersmc.ek.application.PaymentReceipt?,
                teamMode: net.badgersmc.ek.domain.TeamMode,
            ): Boolean = kothService.startEvent(
                arena = arena,
                kind = kind,
                delaySeconds = delaySeconds,
                paymentReceipt = payment,
                teamMode = teamMode,
            )
        },
        logError = { message, error ->
            plugin.logger.severe(message)
            error?.let { plugin.logger.severe(it.stackTraceToString()) }
        },
        paymentJournal = paymentJournal,
        clock = clock,
        cooldowns = net.badgersmc.ek.infrastructure.persistence.FileStartCooldownStore(File(plugin.dataFolder, "starter-cooldowns.dat")) { message, error ->
            plugin.logger.severe(message)
            plugin.logger.severe(error.stackTraceToString())
        },
        onlineTeamCount = { mode ->
            countOnlineSides(mode)
        },
        protectionReady = { mode -> countOnlineSides(mode) >= 2 },
        rewardedStartIssues = ::rewardedStartIssues,
    )
    val scheduleService = ScheduleService(
        cfgLoader = { config() },
        kothService = kothService,
        arenas = { arenas() },
        stateStore = operationalState,
        clock = clock,
        exactWarningSink = { arenaId, seconds ->
            val warning = langService.arenaMsg(
                "koth.warning_starts_in",
                "koth_name" to (arenas()[arenaId]?.name ?: arenaId).arenaComponent(),
                "when" to ScheduleService.startsInSeconds(seconds),
            )
            Bukkit.getOnlinePlayers().filter(notificationPreferences::enabled).forEach { it.sendMessage(warning) }
            // Like the start and winner announcements, the warning also shows in the console log.
            Bukkit.getConsoleSender().sendMessage(warning)
        },
        logger = plugin.logger::warning,
        discordWarningMinutes = {
            val discord = config().discord
            discord.preStartPingMinutes.takeIf { discord.enabled } ?: 0
        },
        announceCrownFinal = crown?.let { module ->
            { slot ->
                module.crownRecovery.announce(slot.id,slot.arenaId,slot.instant,slot.teamMode==net.badgersmc.ek.domain.TeamMode.SOLO) { key, values ->
                    broadcastCrown(key, values)
                }
                val quest = plugin.config.getConfigurationSection("crown-quest")
                if (quest?.getBoolean("enabled") == true && quest.getString("first-final-occurrence") == slot.id &&
                    slot.teamMode == net.badgersmc.ek.domain.TeamMode.SOLO) {
                    val revision = quest.getString("revision").orEmpty()
                    if (revision.matches(Regex("[a-zA-Z0-9_.-]{1,64}"))) {
                        val final = net.badgersmc.ek.infrastructure.persistence.CrownOccurrence(slot.id, slot.arenaId, slot.instant,
                            net.badgersmc.ek.domain.CrownEventPurpose.FIRST_CROWN_FINAL, revision)
                        val result = module.crownEvents.plan(final)
                        if (result != net.badgersmc.ek.infrastructure.persistence.CrownOccurrenceWrite.CONFLICT &&
                            module.crownEvents.read(slot.id) == final) {
                            broadcastCrown("crown.announce-first", listOf("arena" to slot.arenaId, "command" to "/ekoth crown accept-helmet-loss ${slot.id} $revision"))
                        }
                    }
                }
            }
        } ?: {},
        discordWarningSink = { arenaId, minutes -> discordWebhook.sendPreStart(arenas()[arenaId]?.name ?: arenaId, minutes) },
    )

    init {
        crown?.let { module ->
            // Queue lock -> store lock matches the order used by persistQueue and claim checks.
            module.crownRecovery.missedOccurrenceGate = { slot ->
                kothService.withQueueEvidence { live ->
                    val decision = net.badgersmc.ek.application.MissedOccurrencePolicy.assess(
                        slot.occurrenceId, slot.scheduledAt, clock.instant(), operationalState.verifiedSnapshot(), live)
                    decision to (decision == net.badgersmc.ek.application.MissedOccurrenceDecision.MISSED && module.crownEvents.cancelMissed(slot))
                }
            }
        }
    }
    val keepInventoryListener = net.badgersmc.ek.infrastructure.bukkit.KeepInventoryListener(
        activeEvent = { kothService.activeEvent },
        allEvents = kothService::allEvents,
        contains = { arena, location ->
            arena.worldGuardRegion?.let { worldGuardRegionService.contains(arena.zone.worldName, it, location) }
                ?: (arena.zone.contains(location) || arena.protectedRegion?.contains(location) == true)
        },
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }

    val flareService = FlareService(
        cfgLoader = { config() },
        startService = startService,
        arenas = { arenas() },
        lang = langService,
        notificationsEnabled = notificationPreferences::enabled,
    )
    private val arenaSetupStore = net.badgersmc.ek.infrastructure.persistence.FileArenaSetupStore(File(plugin.dataFolder, "config.yml"))
    private val arenaSetupService = net.badgersmc.ek.application.ArenaSetupService(
        arenaSetupStore,
        { kothService.activeEvent != null || kothService.queuedEvents().isNotEmpty() },
        { Bukkit.getWorld(it) != null },
        worldGuardRegionService::exists,
        { worldName, regionId, point -> worldGuardRegionService.contains(worldName, regionId,
            Location(Bukkit.getWorld(worldName), point.x, point.y, point.z)) },
    )
    val arenaSetupController = net.badgersmc.ek.infrastructure.bukkit.ArenaSetupController(
        plugin, arenaSetupService, arenaSetupStore::read, { reload() }, langService, worldGuardRegionService::regionIds,
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }
    private val staffSettingsStore = net.badgersmc.ek.infrastructure.persistence.FileStaffSettingsStore(File(plugin.dataFolder, "config.yml"))
    private val staffSettingsService = net.badgersmc.ek.application.StaffSettingsService(staffSettingsStore) {
        kothService.allEvents().isNotEmpty() || kothService.queuedEvents().isNotEmpty()
    }
    val staffSettingsController = net.badgersmc.ek.infrastructure.bukkit.StaffSettingsController(
        plugin, staffSettingsService, ::config, ::arenas, scheduleService, { reload() }, langService,
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }
    private val progressionController = net.badgersmc.ek.infrastructure.bukkit.ProgressionController(
        progressionStore,progressionSettings,progressionClaims,kothService,::config,::arenas,worldGuardRegionService,lumaGuildsAdapter,plugin,
        scheduledHills = scheduleService::upcomingRewardArenas,
    ).also {
        it.bindGuildEffects()
        plugin.server.pluginManager.registerEvents(it,plugin)
        plugin.server.servicesManager.register(net.badgersmc.ek.api.KothRewardsMenuV1::class.java,it,plugin,org.bukkit.plugin.ServicePriority.Normal)
        plugin.server.scheduler.runTaskTimer(plugin,Runnable { runCatching { progressionClaims.dispatchGuildClaims() }
            .onFailure { error -> plugin.logger.severe("Guild reward dispatch failed: ${error.message}") } },200L,200L)
    }
    private val advancementProjection = net.badgersmc.ek.infrastructure.bukkit.KothAdvancementProjection(
        plugin, progressionSettings, progressionStore, statsRepository, ::config,
    ).also {
        plugin.server.scheduler.runTaskTimer(plugin,Runnable { runCatching { it.tick() }.onFailure { error ->
            plugin.logger.warning("KOTH advancement projection unavailable: ${error.message}") } },40L,200L)
    }

    val kothCommand = KothCommand(
        acceptCrownSacrifice = { id, revision, player -> crown?.crownEvents?.acceptHelmetSacrifice(id, revision, player) == true },
        acceptCrownBinding = { id, revision, player -> crown?.crownEvents?.acceptRecoveryBinding(id, revision, player) == true },
        openCrownFinals = crown?.let { module ->
            { kind ->
                val purpose = if (kind == "binding") net.badgersmc.ek.domain.CrownEventPurpose.RECOVERY_CROWN_FINAL else net.badgersmc.ek.domain.CrownEventPurpose.FIRST_CROWN_FINAL
                module.crownEvents.listOpenPage(null, 200).occurrences
                    .filter { it.state == net.badgersmc.ek.infrastructure.persistence.CrownOccurrenceState.PLANNED && it.purpose == purpose }
                    .associate { it.occurrenceId to it.policyRevision }
            }
        },
        plugin = plugin,
        cfgLoader = { config() },
        kothService = kothService,
        scheduleService = scheduleService,
        stats = statsRepository,
        guilds = lumaGuildsAdapter,
        flareService = flareService,
        startService = startService,
        lang = langService,
        arenas = { arenas() },
        reloadAction = { announceEnded -> reload(announceEnded) },
        lockAction = { setLockState(it) },
        arenaRegionAction = { arenaId, worldName, regionId -> bindArenaRegion(arenaId, worldName, regionId) },
        arenaCenterAction = { arenaId, location -> setArenaCenter(arenaId, location) },
        arenaEnabledAction = { arenaId, enabled -> setArenaEnabled(arenaId, enabled) },
        arenaRegionSuggestions = worldGuardRegionService::regionIds,
        setup = arenaSetupController,
        settings = staffSettingsController,
        progression = progressionController,
        holograms = { hologramService },
        arenaBuild = { arenaBuildService },
    ).also(::registerCommand)
    val kothListeners = KothListeners(
        cfgLoader = { config() },
        kothService = kothService,
        flareService = flareService,
        arenas = { arenas() },
        command = kothCommand,
        lang = langService,
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }
    val restrictionListener = RestrictionListener(kothService, restrictionService).also {
        plugin.server.pluginManager.registerEvents(it, plugin)
    }
    val regionProtectionService = RegionProtectionService(
        arenas = { arenas() },
        worldGuardContains = worldGuardRegionService::contains,
    )
    val regionProtectionListener = RegionProtectionListener(regionProtectionService, langService).also {
        plugin.server.pluginManager.registerEvents(it, plugin)
    }
    private val newbieProtection = NewbieProtectionLookup(
        { plugin.server.pluginManager.getPlugin("osNewbie") },
        { plugin.logger.warning(it) },
    )
    private val newbieCapturePoints = NewbieCapturePoints({ arenas().values }, kothService::allEvents)
    private val newbieArenaEntryListener = NewbieArenaEntryListener(
        insideCapturePoint = newbieCapturePoints::contains,
        protection = newbieProtection::state,
        safeSpawn = { player ->
            sequenceOf(player.world.spawnLocation)
                .plus(plugin.server.worlds.asSequence().map { it.spawnLocation })
                .firstOrNull { !newbieCapturePoints.contains(it) }
        },
        nextTick = { action -> plugin.server.scheduler.runTask(plugin, Runnable { action() }) },
        notify = { player, state ->
            player.sendMessage(langService.msg(if (state == NewbieProtectionState.ACTIVE)
                "protection.newbie_entry" else "protection.newbie_unavailable"))
        },
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }
    val papiExpansion = KothPlaceholderExpansion(
        kothService,
        scheduleService,
        statsRepository,
        lumaGuildsAdapter,
        { arenas() },
        clock,
    ).also { it.register() }

    /** Schedule lookups for holograms, kept for 15 seconds rather than recomputed every second. */
    private val hologramNextStart = net.badgersmc.ek.infrastructure.display.Memo<String, java.time.Instant?>(15_000) { clock.millis() }
    private val hologramUpcoming = net.badgersmc.ek.infrastructure.display.Memo<Int, List<net.badgersmc.ek.application.ScheduledOccurrence>>(15_000) { clock.millis() }
    private val hologramBlitz = net.badgersmc.ek.infrastructure.display.Memo<Unit, List<net.badgersmc.ek.application.ScheduledOccurrence>>(15_000) { clock.millis() }
    /** Leaderboard rows for holograms, kept for 30 seconds so the wins table is not read every second. */
    private val hologramTop = net.badgersmc.ek.infrastructure.display.Memo<Pair<String, Int>, List<Pair<String, Int>>>(30_000) { clock.millis() }
    private val hologramRenderer = net.badgersmc.ek.infrastructure.display.HologramRenderer(
        clock = clock,
        zone = { config().schedule.zone },
        arenaIds = { arenas().keys },
        arenaName = { id -> (arenas()[id]?.name ?: id).arenaComponent() },
        arenaFamily = { id -> arenas()[id]?.family },
        live = live@ { id ->
            val event = kothService.eventForArena(id)?.takeIf { !it.isPrivateTest && it.state == net.badgersmc.ek.domain.EventState.ACTIVE } ?: return@live null
            val controller = event.currentController
            val percent = event.overtime?.let { it.heldSeconds * 100.0 / net.badgersmc.ek.domain.ConquestOvertime.HOLD_SECONDS }
                ?: if (event.arena.family.equals("capture", true)) {
                    ((controller?.let { event.scores[it] } ?: 0.0) / event.arena.captureSeconds.coerceAtLeast(1) * 100.0).coerceIn(0.0, 100.0)
                } else null
            net.badgersmc.ek.infrastructure.display.LiveArena(kothService.capperName(event), event.effectiveEndsAt, percent)
        },
        nextStart = { id -> hologramNextStart.get(id) { scheduleService.nextStartFor(id)?.instant } },
        upcoming = { count -> hologramUpcoming.get(count) { scheduleService.previewUpcoming(config(), arenas(), count) } },
        nextBlitz = { hologramBlitz.get(Unit) { scheduleService.nextBlitz() } },
        blitzRoundSeconds = { config().schedule.blitz.roundSeconds },
        occurrenceLive = kothService::isOccurrenceLive,
        top = { prefix, count -> hologramTop.get(prefix to count) {
            statsRepository.allWins().entries.filter { it.key.startsWith("$prefix:") }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(count)
                .map { (key, wins) ->
                    val id = runCatching { java.util.UUID.fromString(key.substringAfter(':')) }.getOrNull()
                    val name = statsRepository.displayName(key) ?: id?.let {
                        if (prefix == "guild") lumaGuildsAdapter.guildName(it) else Bukkit.getOfflinePlayer(it).name
                    } ?: key.substringAfter(':').take(8)
                    name to wins
                }
        } },
        placeholder = { key -> papiExpansion.onPlaceholderRequest(null, key) },
        custom = { line ->
            net.badgersmc.ek.infrastructure.display.customLine(line) { token ->
                if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) null
                else runCatching { me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(null as org.bukkit.OfflinePlayer?, token) }.getOrNull()
            }
        },
    )
    val hologramService = net.badgersmc.ek.infrastructure.display.KothHologramService(plugin, hologramRenderer::render).also { it.start() }
    val championBannerService = net.badgersmc.ek.infrastructure.bukkit.ChampionBannerService(
        plugin = plugin,
        store = net.badgersmc.ek.application.ChampionStore(File(plugin.dataFolder, "arena-champions.tsv")),
        arenas = { arenas() },
        enabled = { config().display.championBanners },
        regionBounds = { arena ->
            arena.worldGuardRegion?.let { worldGuardRegionService.bounds(arena.zone.worldName, it) } ?: arena.protectedRegion
        },
        guildName = { lumaGuildsAdapter.guildName(it) },
        guildBanner = { lumaGuildsAdapter.guildBanner(it) },
        buildBanners = { arenaId -> arenaBuildService.bannerPositions(arenaId) },
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }
    val arenaBuildService: net.badgersmc.ek.infrastructure.bukkit.ArenaBuildService = net.badgersmc.ek.infrastructure.bukkit.ArenaBuildService(
        plugin = plugin,
        store = net.badgersmc.ek.application.ArenaBuildStore(File(plugin.dataFolder, "arena-builds")),
        arenas = { arenas() },
        settings = { config().arenaBuild },
        regionBounds = { arena ->
            arena.worldGuardRegion?.let { worldGuardRegionService.bounds(arena.zone.worldName, it) } ?: arena.protectedRegion
        },
        arenaBusy = { id -> kothService.eventForArena(id) != null || kothService.queuedEvents().any { it.arenaId == id } },
        decorate = { arenaId, block -> championBannerService.decorate(arenaId, block) },
    ).also {
        it.recover()
        plugin.server.pluginManager.registerEvents(it, plugin)
    }

    val arenaWorldWatcher = net.badgersmc.ek.infrastructure.bukkit.ArenaWorldWatcher(
        plugin = plugin,
        configured = { config().arenas },
        loaded = { arenas().keys },
        addArenas = ::addLateArenas,
    ).also { plugin.server.pluginManager.registerEvents(it, plugin) }

    init {
        registerArenaIdentities()
        recoverOutstandingPayments()
    }

    private fun recoverOutstandingPayments() {
        paymentJournal.entries().forEach { entry ->
            when (PaymentRecoveryPolicy.actionFor(entry.status)) {
                PaymentRecoveryAction.AUTO_REFUND -> Unit
                PaymentRecoveryAction.MANUAL_RECONCILIATION -> requireManualReconciliation(entry)
                PaymentRecoveryAction.IGNORE -> Unit
            }
        }
        retryPendingPaymentRecovery()
    }

    private fun requireManualReconciliation(entry: PaymentJournalEntry) {
        val reason = when (entry.status) {
            PaymentJournalStatus.CHARGED ->
                "CHARGED does not prove the event was interrupted; a completed KOTH can remain CHARGED if its final SETTLED journal write failed"
            PaymentJournalStatus.PREPARED,
            PaymentJournalStatus.REFUNDING ->
                "the server may have stopped during an external economy operation"
            else -> "the durable payment state is ambiguous"
        }
        plugin.logger.severe(
            "KOTH payment ${entry.transactionId} for ${entry.payerId} amount ${entry.amount} is ${entry.status.name}; " +
                "$reason, so automatic recovery is unsafe and manual reconciliation is required",
        )
        Bukkit.getPlayer(entry.payerId)?.sendMessage(
            net.kyori.adventure.text.Component.text(
                "A KOTH payment of ${entry.amount} requires administrator review after the server restart.",
            ),
        )
    }

    fun retryPendingPaymentRecovery() {
        val attempts = pendingRefundRecovery.retryPending()
        if (attempts.isEmpty()) {
            refundProviderUnavailableLogged = false
            return
        }
        val unavailable = attempts.filter { it.result == PendingRefundRecoveryResult.ECONOMY_UNAVAILABLE }
        if (unavailable.isNotEmpty()) {
            if (!refundProviderUnavailableLogged) {
                plugin.logger.severe(
                    "${unavailable.size} KOTH refund(s) remain REFUND_PENDING because the Vault economy provider is unavailable; recovery will retry automatically",
                )
                unavailable.forEach { attempt ->
                    Bukkit.getPlayer(attempt.entry.payerId)?.sendMessage(langService.msg("command.error.refund_failed"))
                }
                refundProviderUnavailableLogged = true
            }
            return
        }
        refundProviderUnavailableLogged = false
        attempts.forEach(::handlePendingRefundAttempt)
    }

    private fun handlePendingRefundAttempt(attempt: PendingRefundRecoveryAttempt) {
        val entry = attempt.entry
        when (attempt.result) {
            PendingRefundRecoveryResult.REFUNDED -> {
                plugin.logger.warning(
                    "Recovered interrupted KOTH payment ${entry.transactionId}: refunded ${entry.amount} to ${entry.payerId}",
                )
                Bukkit.getPlayer(entry.payerId)?.sendMessage(
                    net.kyori.adventure.text.Component.text(
                        "Your interrupted KOTH payment of ${entry.amount} was refunded after the economy provider became available.",
                    ),
                )
            }
            PendingRefundRecoveryResult.REFUND_REJECTED -> {
                plugin.logger.severe(
                    "KOTH payment ${entry.transactionId} refund was rejected for ${entry.payerId} amount ${entry.amount}; it remains REFUND_PENDING and will retry",
                )
                Bukkit.getPlayer(entry.payerId)?.sendMessage(langService.msg("command.error.refund_failed"))
            }
            PendingRefundRecoveryResult.JOURNAL_TRANSITION_FAILED -> plugin.logger.severe(
                "KOTH payment ${entry.transactionId} could not advance its durable refund state; automatic recovery did not move money",
            )
            PendingRefundRecoveryResult.AMBIGUOUS_EXTERNAL_RESULT -> plugin.logger.severe(
                "KOTH payment ${entry.transactionId} refund call threw after entering REFUNDING; automatic retries are stopped and manual reconciliation is required",
            )
            PendingRefundRecoveryResult.REFUNDED_JOURNAL_FAILED -> plugin.logger.severe(
                "KOTH payment ${entry.transactionId} was refunded but REFUNDED could not be journaled; it remains REFUNDING and requires manual reconciliation before any further money movement",
            )
            PendingRefundRecoveryResult.ECONOMY_UNAVAILABLE -> Unit
        }
    }

    /** Crown announcements show the arena's styled name, and their accept command can be clicked to type it. */
    private fun broadcastCrown(key: String, values: List<Pair<String, String>>) {
        val rendered = values.map { (name, value) ->
            name to when (name) {
                "arena" -> (arenas()[value]?.name ?: value).arenaComponent()
                "command" -> net.kyori.adventure.text.Component.text(value, net.kyori.adventure.text.format.TextColor.color(0xFFCF1F))
                    .clickEvent(net.kyori.adventure.text.event.ClickEvent.suggestCommand(value))
                    .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(net.kyori.adventure.text.Component.text("Click to type this command")))
                else -> value
            }
        }
        val message = langService.arenaMsg(key, *rendered.toTypedArray())
        Bukkit.getOnlinePlayers().filter(notificationPreferences::enabled).forEach { it.sendMessage(message) }
    }

    private fun registerCommand(cmd: KothCommand) {
        val commandMap = Bukkit.getCommandMap() ?: run {
            plugin.logger.warning("EnthusiaKOTH: no CommandMap available — /ekoth not registered")
            return
        }
        val command = object : org.bukkit.command.Command("ekoth", "EnthusiaKOTH command", "/ekoth <subcommand>", listOf("koth")) {
            override fun execute(sender: org.bukkit.command.CommandSender, label: String, args: Array<String>): Boolean =
                cmd.onCommand(sender, this, label, args)
            override fun tabComplete(sender: org.bukkit.command.CommandSender, alias: String, args: Array<String>): MutableList<String> =
                cmd.onTabComplete(sender, this, alias, args) ?: mutableListOf()
        }
        commandMap.register("enthusiakoth", command)
    }

    fun shutdown() {
        arenaBuildService.shutdown()
        hologramService.shutdown()
        crown?.crownRecovery?.close()
        arenaSetupController.shutdown()
        staffSettingsController.shutdown()
        scheduleService.flush()
        discordWebhook.shutdown()
        statsRepository.shutdown()
        advancementProjection.close()
        plugin.server.servicesManager.unregisterAll(plugin)
        (dataSource as? HikariDataSource)?.close()
    }
}
