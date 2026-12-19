package net.badgersmc.ek.application

import net.badgersmc.ek.infrastructure.i18n.OvertimeMessages
import net.badgersmc.ek.infrastructure.i18n.arenaComponent
import net.badgersmc.ek.infrastructure.i18n.arenaMsg
import net.badgersmc.ek.infrastructure.i18n.serverFirstAnnouncement
import net.badgersmc.ek.infrastructure.i18n.pioneerAnnouncement
import net.badgersmc.ek.infrastructure.lumaguilds.winnerName
import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.config.ProgressBarConfig
import net.badgersmc.ek.domain.CaptureLeaveBehavior
import net.badgersmc.ek.domain.CaptureZone
import net.badgersmc.ek.domain.ConquestOvertime
import net.badgersmc.ek.domain.FinishReason
import net.badgersmc.ek.domain.MatchResolution
import net.badgersmc.ek.domain.EventKind
import net.badgersmc.ek.domain.EventState
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.KothEvent
import net.badgersmc.ek.domain.PrivateTestAccess
import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import net.badgersmc.ek.infrastructure.discord.DiscordWebhookService
import net.badgersmc.ek.infrastructure.display.ZoneBorderService
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.badgersmc.ek.infrastructure.persistence.EventQueueStore
import net.badgersmc.ek.infrastructure.persistence.ScheduleClaimStatus
import net.badgersmc.ek.infrastructure.persistence.ScheduleStateStore
import net.badgersmc.ek.infrastructure.persistence.SqlStatsRepository
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.entity.Player
import java.time.Clock
import java.time.Duration
import java.time.Instant
import net.badgersmc.ek.domain.countdownSeconds
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.min

enum class QueuedEventState { READY, ACTIVATING, COMPLETED, DISCARDED }

data class QueuedEvent(
    val arenaId: String,
    val startSource: EventKind,
    val scheduledAt: Instant,
    val attempts: Int = 0,
    val nextAttemptAt: Instant = scheduledAt,
    val teamMode: TeamMode = TeamMode.SOLO,
    val state: QueuedEventState = QueuedEventState.READY,
    val occurrenceId: String? = null,
    val activationId: UUID? = null,
    val blitzRule: net.badgersmc.ek.config.BlitzRule? = null,
)

internal data class CaptureControlStep(
    val left: TeamId? = null,
    val entered: TeamId? = null,
    val progressCurrent: Boolean = false,
)

enum class CancellationReason {
    ADMINISTRATIVE,
    PRIVATE_OWNER,
    RELOAD,
    PLUGIN_DISABLE,
    STARTUP_DELAY_CANCELLED,
    ACTIVATION_FAILURE,
}

class KothService(
    private val cfgLoader: () -> EnthusiaKothConfig,
    private val stats: SqlStatsRepository,
    private val economy: PlayerEconomy,
    private val guilds: LumaGuildsAdapter,
    private val displayService: DisplayService,
    private val objectiveMarkerService: ObjectiveMarkerService = ObjectiveMarkerService(),
    private val fireworkService: FireworkCelebrationService,
    private val discordWebhook: DiscordWebhookService,
    private val zoneBorderService: ZoneBorderService,
    private val lang: net.badgersmc.nexus.i18n.LangService,
    private val arenaResolver: (String) -> KothArena?,
    private val queueStore: EventQueueStore,
    private val clock: Clock,
    private val logger: (String, Throwable?) -> Unit,
    private val eventTerminated: (UUID) -> Unit = {},
    private val notificationsEnabled: (Player) -> Boolean = { true },
    private val toggleNotifications: (Player) -> Boolean = { true },
    private val lifecycleSink: (net.badgersmc.ek.api.KothLifecycleEvent) -> Unit = {},
    private val arenasOverlap: (KothArena, KothArena) -> Boolean = EventConcurrency::overlaps,
    private val protectionStore: RewardProtectionStore? = null,
    private val progressionSink: MatchProgressionSink? = null,
    private val progressionPolicy: () -> ProgressionPolicy = { ProgressionPolicy() },
    private val captureAudience: (KothEvent, Player) -> Boolean = { _, _ -> false },
    private val rewardedStartIssues: (KothArena) -> List<String> = { emptyList() },
    private val arenaIdentity: (KothArena) -> String = { it.id },
    private val scheduleSound: (Long, () -> Unit) -> Unit = { _, _ -> },
    private val bindScheduledMatch: ((QueuedEvent, UUID) -> Boolean)? = null,
    private val acknowledgeDiscarded: ((QueuedEvent) -> Boolean)? = null,
    /** Runs once a blitz round goes live, after its normal start announcement. */
    private val blitzRoundStarted: (BlitzRound, KothEvent) -> Unit = { _, _ -> },
    /** Seconds an arena spends building itself before its KOTH goes live; 0 when it has no recorded build. */
    private val arenaWarmup: (KothArena) -> Int = { 0 },
    /** The dramatic opening when a KOTH goes live: title, sounds and effects for [audience]. */
    private val liveEffects: (KothEvent, List<Player>) -> Unit = { _, _ -> },
    val legacyRewards: LegacyRewardJournal? = null,
) {
    private val overtimeMessages = OvertimeMessages(lang)
    private val captureSoundLimiter = CaptureSoundLimiter()
    /** The lost note's own cooldown, so a point flipping between teams every second doesn't play it every second. */
    private val lostSoundLimiter = CaptureSoundLimiter()
    private val captureSoundGeneration = mutableMapOf<UUID, Long>()
    private val protectedMatches = mutableMapOf<UUID, ProtectedMatch>()
    private val pioneerRounds = mutableMapOf<UUID, OfficialBlitzRound>()
    /** Why reward protection turned a completed capture into no winner, so players are told instead of guessing. */
    private val withheldReasons = mutableMapOf<UUID, String>()
    private val recipientBudgets = mutableMapOf<UUID, Int>()
    private val progressionMatches = mutableMapOf<UUID, ProgressionPolicy>()
    private val matchArenaIdentities = mutableMapOf<UUID, String>()
    private val matchParticipants = mutableMapOf<UUID, MutableMap<UUID, String>>()

    private fun checkRewardedStart(arena: KothArena, kind: EventKind): Boolean {
        if (kind == EventKind.ADMIN) return true
        val issues = runCatching { rewardedStartIssues(arena) }.getOrElse { logger("KOTH readiness unavailable", it); return false }
        if (issues.isNotEmpty()) logger("KOTH '${arena.id}' start blocked: ${issues.joinToString("; ")}", null)
        return issues.isEmpty()
    }

    /** Monitor only; no guild/provider lookup on movement. The normal scoring pass validates each crossing. */
    internal fun objectiveCrossing(player: UUID, from: org.bukkit.Location, to: org.bukkit.Location) {
        if (events.isEmpty()) return
        val now = clock.instant()
        for (event in events.values) {
            val resolution = event.resolution ?: continue
            if (event.state != EventState.ACTIVE || now < event.liveAt || now > event.effectiveEndsAt) continue
            val zone = event.arena.zone
            val moving = event.arena.family.equals("moving", true)
            val point = event.movingPoint
            if (moving && point == null) continue
            fun contains(loc: org.bukkit.Location): Boolean = if (!moving) zone.contains(loc) else
                loc.world?.name == zone.worldName && isMovingCaptureEligible(zone, loc.x, loc.y, loc.z, point!!.first, point.third)
            val entered = contains(to)
            if (entered != contains(from)) resolution.crossing(player, entered)
        }
    }

    /** Monitor-only evidence; combat rules continue to come from MaceGuard's current rotation. */
    fun recordCombat(attacker: Player, victim: Player) {
        allEvents().filter { !it.isPrivateTest && it.state == EventState.ACTIVE }.forEach { event ->
            val match = protectedMatches[event.id] ?: return@forEach
            val players = if (event.arena.family.equals("moving", true)) playersNearMovingPoint(event) else playersInStaticCaptureZone(event)
            if (attacker !in players || victim !in players) return@forEach
            refreshProtection(match)
            val a = teamFor(attacker, event) ?: return@forEach
            val b = teamFor(victim, event) ?: return@forEach
            match.combat(a, b, clock.instant().epochSecond)
        }
    }

    fun membershipChanged(player: UUID) { protectedMatches.values.forEach { it.invalidPlayers.add(player) } }
    fun relationChanged() { protectedMatches.values.forEach { it.relationChanged() } }

    private fun initializeMatch(event: KothEvent, cfg: EnthusiaKothConfig) {
        // Blitz has fixed-length slots; a tiebreak must never push out the next round.
        if (cfg.matchResolution && !event.isPrivateTest && event.source != EventKind.PRIVATE_TEST &&
            event.arena.family.lowercase() in setOf("capture", "conquest", "score", "moving")) {
            event.resolution = MatchResolution()
        }
        val blitz = BlitzRound.parse(event.occurrenceId) != null
        event.presenceScoring = event.blitzRule?.presence ?: (!event.arena.teamObjective && (cfg.presenceScoring || (cfg.guildPresence && !blitz && !event.isPrivateTest &&
            event.source != EventKind.PRIVATE_TEST && event.guildScoring)))
        event.overtimeEnabled = (event.presenceScoring || event.resolution != null || cfg.conquestOvertime) && !blitz
        val policy = cfg.rewardProtection.ordinaryRound()
        // The opposition switch also frees progression from its opposition minimum, frozen with the match.
        progressionMatches.putIfAbsent(event.id, progressionPolicy()
            .let { if (it.cosmeticTrack || policy.requireOpposition) it else it.copy(minimumOppositionSeconds = 0) }
            .also { it.validate() })
        if (!event.isPrivateTest && progressionMatches[event.id]?.enabled == true)
            matchArenaIdentities.putIfAbsent(event.id, arenaIdentity(event.arena))
        if (!policy.enabled || event.isPrivateTest || event.id in protectedMatches) return
        val mode = if (event.arena.ignoreFactions) TeamMode.SOLO else event.teamMode
        val roster = runCatching { guilds.protectionRoster() }
            .onFailure { logger("KOTH alliance roster unavailable; rewards disabled for ${event.id}", it) }.getOrNull()
        protectedMatches[event.id] = ProtectedMatch(policy, mode, roster)
    }

    private fun accountEvidence(player: Player): AccountEvidence? = runCatching {
        AccountEvidence(Instant.ofEpochMilli(player.firstPlayed), player.getStatistic(org.bukkit.Statistic.PLAY_ONE_MINUTE).toLong() / 20)
    }.getOrNull()

    private fun refreshProtection(match: ProtectedMatch) {
        match.reconcile(runCatching { guilds.allianceGraph() }.getOrNull())
    }

    private fun protectedWinner(event: KothEvent, candidate: TeamId?): TeamId? {
        val match = protectedMatches[event.id] ?: return candidate
        refreshProtection(match)
        // Validate online identities again before selecting recipients/settlement.
        Bukkit.getOnlinePlayers().forEach { teamFor(it, event) }
        val opponents = candidate?.let(match::qualifyingOpponents).orEmpty()
        val reason = when {
            !match.available -> "ALLIANCE_DATA_UNAVAILABLE"
            candidate == null -> withheldReasons[event.id] ?: "NO_WINNER"
            opponents.isEmpty() && match.config.requireOpposition -> "INSUFFICIENT_OPPOSITION"
            match.qualifyingSideCount(candidate) < cfgLoader().fairness.minimumParticipatingTeams -> "INSUFFICIENT_SIDES"
            else -> null
        }
        return try {
            if (reason != null) {
                protectionStore?.reject(event.id, event.arena.id, clock.instant(), "$reason; ${match.audit()}")
                logger("KOTH ${event.id} reward withheld: $reason", null)
                if (candidate != null) withheldReasons[event.id] = reason
                null
            } else {
                val side = match.side(checkNotNull(candidate))
                val detail = "recipientCommandBudget=${match.config.maximumRecipientCommands}; ${match.audit()}"
                val outcome = if (protectionStore is DetailedRewardProtectionStore)
                    protectionStore.reserveOutcome(event.id, event.arena.id, side, opponents, clock.instant(), match.config, detail)
                else if (protectionStore?.reserve(event.id, event.arena.id, side, opponents, clock.instant(), match.config, detail) == true)
                    ReservationOutcome.ACCEPTED
                else null
                if (outcome == ReservationOutcome.ACCEPTED) candidate else {
                    val rejection = if (outcome == ReservationOutcome.REPEATED_OPPONENT) "REPEATED_OPPONENT" else "UNVERIFIED"
                    logger("KOTH ${event.id} reward withheld: $rejection; no credit issued", null)
                    withheldReasons[event.id] = rejection
                    null
                }
            }
        } catch (error: Exception) {
            withheldReasons[event.id] = "UNVERIFIED"
            logger("KOTH ${event.id} reward history failed; no rewards or win credit issued", error); null
        }
    }
    fun notificationEnabled(player: Player): Boolean = notificationsEnabled(player)
    fun toggleNotification(player: Player): Boolean = toggleNotifications(player)
    companion object {
        private const val QUEUE_RETRY_SECONDS = 10L
        private const val LOST_SOUND_DISTANCE = 32.0
        private const val MOVING_MARKER_DISTANCE = 64.0
        private const val OPENING_DISTANCE = 96.0

        internal fun movingPointAt(
            elapsedSeconds: Double,
            squareSize: Double,
            speedBlocksPerSecond: Double,
            centerX: Double,
            centerZ: Double,
        ): Pair<Double, Double> {
            val size = squareSize.coerceAtLeast(0.1)
            val half = size / 2.0
            val perimeter = size * 4.0
            val distance = (elapsedSeconds.coerceAtLeast(0.0) * speedBlocksPerSecond) % perimeter
            return when {
                distance < size -> (centerX - half + distance) to (centerZ - half)
                distance < size * 2.0 -> (centerX + half) to (centerZ - half + distance - size)
                distance < size * 3.0 -> (centerX + half - (distance - size * 2.0)) to (centerZ + half)
                else -> (centerX - half) to (centerZ + half - (distance - size * 3.0))
            }
        }

        internal fun displayProgress(event: KothEvent, now: Instant): Float {
            event.overtime?.let { return (it.remaining(now).toFloat() / ConquestOvertime.WINDOW_SECONDS).coerceIn(0f, 1f) }
            if (event.presenceScoring || event.arena.family.equals("conquest", ignoreCase = true) ||
                event.arena.family.equals("moving", ignoreCase = true) || event.arena.family.equals("score", true)
            ) {
                val duration = event.arena.durationSeconds.coerceAtLeast(1).toDouble()
                val remaining = event.endsAt.countdownSeconds(now).toDouble()
                return (remaining / duration).coerceIn(0.0, 1.0).toFloat()
            }
            val controller = event.currentController ?: return 0.0f
            val target = event.arena.captureSeconds.coerceAtLeast(1).toDouble()
            return ((event.scores[controller] ?: 0.0) / target).coerceIn(0.0, 1.0).toFloat()
        }

        internal fun applyMovingScore(event: KothEvent, teamsInZone: List<TeamId>) {
            val controller = teamsInZone.singleOrNull()
            event.currentController = controller
            event.leaveAnnouncedFor = null
            if (controller != null) event.addScore(controller, 1.0)
        }

        internal fun isMovingCaptureEligible(
            zone: CaptureZone,
            playerX: Double,
            playerY: Double,
            playerZ: Double,
            objectiveX: Double,
            objectiveZ: Double,
        ): Boolean {
            if (playerY !in zone.minY..zone.maxY) return false
            val dx = playerX - objectiveX
            val dz = playerZ - objectiveZ
            return zone.shape.covers(dx, dz, zone.radius)
        }

        /**
         * Maps each guild on the point to the guild it stands with. The holder leads first, so its allies keep its capture
         * going; any other guild joins the first side whose leader it is directly allied with, or leads a side of its own.
         */
        internal fun allySides(teams: List<TeamId>, holder: TeamId?, allied: (TeamId, TeamId) -> Boolean): Map<TeamId, TeamId> {
            // The incumbent can still lead its direct allies after its last member leaves. It is
            // only a candidate leader, never an occupant: an empty or unrelated point cannot keep it.
            val leaders = listOfNotNull(holder?.takeIf { it.mode == TeamMode.GUILD }).toMutableList()
            val sides = linkedMapOf<TeamId, TeamId>()
            teams.distinct().forEach { team ->
                val leader = leaders.firstOrNull {
                    it == team || (it.mode == TeamMode.GUILD && team.mode == TeamMode.GUILD && allied(it, team))
                } ?: team.also { leaders += it }
                sides[team] = leader
            }
            return sides
        }

        internal fun supportsPrivateTesting(arena: KothArena, presenceScoring: Boolean = false): Boolean =
            presenceScoring || !arena.family.equals("conquest", ignoreCase = true)

        internal fun applyCaptureControl(event: KothEvent, teamsInZone: List<TeamId>): CaptureControlStep {
            val arena = event.arena
            val previous = event.currentController
            val soloCapture = arena.teamObjective && !event.guildScoring
            if (soloCapture) TeamObjectives.decayAbsent(event, teamsInZone)
            if (previous != null) {
                val contested = arena.contestWhenMultipleCappers && teamsInZone.size > 1
                if (previous in teamsInZone) {
                    if (!contested) return CaptureControlStep(progressCurrent = true)
                    // Retain the Solo holder without scoring or emitting leave/enter cues.
                    if (soloCapture) return CaptureControlStep()
                }

                if (!soloCapture) when (arena.leaveBehavior) {
                    CaptureLeaveBehavior.RESET -> event.scores.remove(previous)
                    CaptureLeaveBehavior.DECAY -> {
                        val next = ((event.scores[previous] ?: 0.0) - arena.decayPerSecond).coerceAtLeast(0.0)
                        if (next <= 0.0) event.scores.remove(previous) else event.scores[previous] = next
                    }
                    CaptureLeaveBehavior.PAUSE -> Unit
                }
                event.currentController = null
            }

            val entered = teamsInZone.singleOrNull()
            if (entered != null) event.currentController = entered
            return CaptureControlStep(left = previous, entered = entered)
        }
    }

    private val events = linkedMapOf<UUID, KothEvent>()
    /** Compatibility primary view. Use allEvents/eventForArena for multiple events. */
    var activeEvent: KothEvent?
        get() = synchronized(this) { events.values.firstOrNull() }
        private set(value) { if (value != null) events[value.id] = value }
    @Synchronized fun allEvents(): List<KothEvent> = events.values.toList()
    fun eventForArena(id: String): KothEvent? = allEvents().firstOrNull { it.arena.id == id }

    /** Whether the event started for this scheduled occurrence is running now; another event in the same arena does not count. */
    fun isOccurrenceLive(occurrenceId: String): Boolean =
        allEvents().any { it.occurrenceId == occurrenceId && !it.isPrivateTest && it.state == EventState.ACTIVE }
    fun conflicts(arena: KothArena): Boolean {
        val current = allEvents()
        return current.isNotEmpty() && EventConcurrency.conflicts(arena, current, cfgLoader().maxConcurrentEvents, arenasOverlap)
    }
    fun eventAt(location: org.bukkit.Location, playerId: UUID? = null): KothEvent? = allEvents().firstOrNull {
        (playerId == null || it.isParticipant(playerId)) && (it.arena.zone.contains(location) || it.arena.protectedRegion?.contains(location) == true)
    }
    fun privateEvent(playerId: UUID? = null): KothEvent? = allEvents().firstOrNull {
        it.isPrivateTest && (playerId == null || it.isParticipant(playerId))
    }
    private var processingQueue = false
    private fun lifecycle(event: KothEvent, kind: net.badgersmc.ek.api.KothLifecycle, winner: TeamId? = null, reason: String? = null) {
        fun snapshot(team: TeamId?) = team?.let { net.badgersmc.ek.api.KothTeamSnapshot(it.mode.name, it.id) }
        runCatching { lifecycleSink(net.badgersmc.ek.api.KothLifecycleEvent(kind, net.badgersmc.ek.api.KothLifecycleSnapshot(
            event.id, event.arena.id, event.arena.family, event.isPrivateTest, event.startsAt, event.effectiveEndsAt,
            snapshot(event.currentController), snapshot(winner), java.util.Collections.unmodifiableMap(event.scores.mapKeys { snapshot(it.key)!! }), reason,
        ))) }.onFailure { logger("KOTH lifecycle observer failed for " + event.id, it) }
    }
    private val reminderCounters = mutableMapOf<String, Int>()
    private val eventQueue = queueStore.load().toMutableList()
    private var queueDirty = false
    private var suppressNextQueueProcess = false
    private val discordLastUpdates = mutableMapOf<UUID, Long>()
    @Volatile var lastCancellationRefundPending: Boolean = false
        private set

    fun tick() {
        if (queueDirty) persistQueue()
        val now = clock.instant()
        val cfg = cfgLoader()
        allEvents().forEach { event ->
            when (event.state) {
                EventState.STARTING -> if (!now.isBefore(event.startsAt)) {
                    try { activateEvent(event, cfg) } catch (error: Throwable) {
                        logger("KOTH delayed activation failed for " + event.arena.id, error)
                        cancelEvent(event, CancellationReason.ACTIVATION_FAILURE, announce = false)
                    }
                }
                EventState.ACTIVE -> tickActive(event, cfg)
                else -> Unit
            }
        }
        restoreDepartedPlayers()
        processQueue()
    }

    private fun activateEvent(event: KothEvent, cfg: EnthusiaKothConfig) {
        check(event.isPrivateTest || checkRewardedStart(event.arena, event.source)) { "Rewarded start readiness changed" }
        event.state = EventState.ACTIVE
        initializeMatch(event, cfg)
        lifecycle(event, net.badgersmc.ek.api.KothLifecycle.STARTED)
        if (events[event.id] !== event || event.state != EventState.ACTIVE) return
        discordLastUpdates.remove(event.id)
        announceStartOrBuild(event)
        if (!event.isPrivateTest) {
            discordWebhook.sendStart(event.id, event.arena.name, locString(event.arena.zone))
            if (cfg.display.zoneBorder && showsCaptureOutline(event)) zoneBorderService.show(event.arena.zone, event.id.toString())
        }
    }

    private fun warmupFor(arena: KothArena): Long = runCatching { arenaWarmup(arena) }.getOrDefault(0).coerceIn(0, 120).toLong()

    /** At activation: the KOTH is live at once, or its arena is building and the opening waits for it. */
    private fun announceStartOrBuild(event: KothEvent) {
        val now = clock.instant()
        if (!now.isBefore(event.liveAt)) { goLive(event); return }
        // Rounded up, so a 5 second build reads 5s even though a moment has already passed since it started.
        val seconds = ((Duration.between(now, event.liveAt).toMillis() + 999) / 1000).coerceAtLeast(1)
        sendEventMessage(event, lang.arenaMsg("koth.rising", "koth_name" to event.arena.name.arenaComponent(), "seconds" to seconds.toString()))
    }

    /** The KOTH opens: the usual start line, then the dramatic opening for everyone following it. */
    private fun goLive(event: KothEvent) {
        if (event.liveAnnounced) return
        event.liveAnnounced = true
        if (event.arena.teamObjective) sendEventMessage(event, TeamObjectives.rules(event))
        if (event.presenceScoring) {
            sendEventMessage(event, overtimeMessages.rules(event.guildScoring, event.overtimeEnabled))
        }
        sendEventMessage(
            event,
            lang.arenaMsg("koth.begin", "koth_name" to event.arena.name.arenaComponent(), "location" to locString(event.arena.zone))
                .append(net.kyori.adventure.text.Component.text(" • " + event.openingLabel,
                    net.kyori.adventure.text.format.NamedTextColor.GOLD)),
        )
        runCatching { liveEffects(event, openingAudience(event)) }.onFailure { logger("KOTH '${event.arena.id}' opening effects failed", it) }
    }

    /** Who sees the build countdown and the opening: the event's audience plus anyone at the arena. */
    private fun openingAudience(event: KothEvent): List<Player> {
        val zone = event.arena.zone
        val cx = (zone.minX + zone.maxX) / 2
        val cz = (zone.minZ + zone.maxZ) / 2
        val nearby = Bukkit.getOnlinePlayers().filter { player ->
            player.world.name == zone.worldName && event.isParticipant(player.uniqueId) &&
                (event.isPrivateTest || notificationsEnabled(player)) &&
                player.location.let { (it.x - cx) * (it.x - cx) + (it.z - cz) * (it.z - cz) } <= OPENING_DISTANCE * OPENING_DISTANCE
        }
        return (eventRecipients(event, captureOnly = false) + nearby).distinctBy { it.uniqueId }
    }

    private fun activateQueuedEvent(event: KothEvent, cfg: EnthusiaKothConfig, recovered: Boolean) {
        check(checkRewardedStart(event.arena, event.source)) { "Rewarded queued start readiness changed" }
        event.state = EventState.ACTIVE
        initializeMatch(event, cfg)
        if (!recovered && event.occurrenceId?.startsWith("weekly:blitz:") == true &&
            BlitzRound.parse(event.occurrenceId)?.pioneerSeries(cfg.schedule.weekly) == true) {
            runActivationStep(event, "Blitz Pioneer registration") {
                if (stats.blitzPioneer.title == null) {
                    val state = queueStore as? ScheduleStateStore
                    val claim = state?.claimStatus("start:${event.occurrenceId}")
                    val round = OfficialBlitzRound.from(cfg, event, claim)
                    if (round != null && state?.officialStart(round.slot) == true &&
                        event.resolution != null && protectedMatches[event.id] != null &&
                        stats.blitzPioneer.open(round)) {
                        pioneerRounds[event.id] = round
                    } else logger("Blitz Pioneer not registered for ${event.id}; check calendar, claim and unfinished rounds", null)
                }
            }
        }
        lifecycle(event, net.badgersmc.ek.api.KothLifecycle.STARTED)
        if (events[event.id] !== event || event.state != EventState.ACTIVE) return
        discordLastUpdates.remove(event.id)
        runActivationStep(event, if (recovered) "recovery start announcement" else "start announcement") {
            announceStartOrBuild(event)
        }
        if (!recovered && !event.isPrivateTest) {
            runActivationStep(event, "Discord start notification") {
                discordWebhook.sendStart(event.id, event.arena.name, locString(event.arena.zone))
            }
        } else if (recovered) {
            logger(
                "Recovering durable KOTH activation ${event.id} for '${event.arena.id}' with a player-visible recovery announcement; " +
                    "Discord start delivery is not replayed",
                null,
            )
        }
        if (!event.isPrivateTest && cfg.display.zoneBorder && showsCaptureOutline(event)) {
            runActivationStep(event, "zone border display") { zoneBorderService.show(event.arena.zone, event.id.toString()) }
        }
    }

    private inline fun runActivationStep(event: KothEvent, label: String, block: () -> Unit) {
        runCatching(block).onFailure { error ->
            logger("KOTH '${event.arena.id}' $label failed during durable activation; the event remains active", error)
        }
    }

    private fun tickActive(event: KothEvent, cfg: EnthusiaKothConfig) {
        val arena = event.arena
        val now = clock.instant()
        if (now.isBefore(event.liveAt)) {
            // The arena is still building itself: nothing can be captured yet.
            val seconds = ((Duration.between(now, event.liveAt).toMillis() + 999) / 1000).coerceAtLeast(1)
            val bar = lang.arenaMsg("koth.rising_actionbar", "koth_name" to arena.name.arenaComponent(), "seconds" to seconds.toString())
            openingAudience(event).forEach { it.sendActionBar(bar) }
            return
        }
        if (!event.liveAnnounced) goLive(event)
        if (event.overtime == null && now >= event.endsAt) {
            if (TeamObjectives.incompleteHold(event)) {
                closeUnplayed(event, FinishReason.NO_PLAY)
                return
            }
            val winner = resolveWinner(event)
            val extra = if (winner == null) ConquestOvertime.open(event, now) else null
            if (extra == null) {
                if (event.presenceScoring && event.scores.isEmpty()) {
                    closeUnplayed(event, FinishReason.NO_PLAY)
                } else if (winner == null && event.overtimeEnabled && event.resolution != null) {
                    // Stalled past the usable tiebreak window: do not invent a result from a missing phase.
                    closeUnplayed(event, FinishReason.INVALID_EVIDENCE)
                } else finishEvent(event, winner)
                return
            }
            event.overtime = extra
            captureSoundGeneration.remove(event.id) // cancel the tail of any regulation chime
            announceOvertime(event, extra, cfg, now)
            if (events[event.id] !== event || event.state != EventState.ACTIVE) return
        }
        val overtime = event.overtime
        if (overtime != null && (now > overtime.deadline || now < event.endsAt)) {
            if (event.resolution != null && (now < event.endsAt || now > overtime.deadline.plusMillis(1500)))
                closeUnplayed(event, FinishReason.INVALID_EVIDENCE)
            else finishEvent(event, null)
            return
        }
        val occupants = if (arena.family.equals("moving", true)) playersNearMovingPoint(event) else playersInStaticCaptureZone(event)
        val playersInZone = if (event.presenceScoring) occupants.filter(::visibleCompetitor) else occupants

        val reminder = cfg.reminders
        if (reminder.enabled && overtime == null) {
            val counter = reminderCounters.getOrPut(event.arena.id) { reminder.intervalSeconds }
            if (counter <= 0) {
                reminderCounters[event.arena.id] = reminder.intervalSeconds
                sendEventMessage(
                    event,
                    lang.arenaMsg(
                        "koth.reminder",
                        "koth_name" to event.arena.name.arenaComponent(),
                        "capper" to (capperName(event) ?: "None"),
                        "time_left" to formatTime(event.endsAt.countdownSeconds(now)),
                    ),
                    captureOnly = true,
                )
            } else reminderCounters[event.arena.id] = counter - 1
        }

        protectedMatches[event.id]?.let(::refreshProtection)
        if (progressionMatches[event.id]?.enabled == true && !event.isPrivateTest) {
            val participants=matchParticipants.getOrPut(event.id) { mutableMapOf() }
            playersInZone.forEach { player -> participants.putIfAbsent(player.uniqueId,teamFor(player,event)?.storageKey() ?: "unknown") }
        }
        val observed = playersInZone.associateWith { teamFor(it, event) }
        val represented = observed.values.filterNotNull().distinct()
            .filter { !event.presenceScoring || overtime?.eligible(it) != false }
        val sides = if (event.presenceScoring) represented.associateWith { it } else alliedSides(event, represented)
        val sideOf = { player: Player -> observed[player]?.let { sides[it] ?: it } }
        val teamsInZone = sides.values.distinct()
        event.scoringParticipation.observe(teamsInZone)
        val previousScores = event.scores.toMap()
        val previousController = event.currentController
        var heldSecond = false
        when {
            overtime != null -> {
                heldSecond = overtime.sample(now, teamsInZone)
                event.currentController = overtime.holder
            }
            event.presenceScoring -> {
                teamsInZone.forEach { event.addScore(it, 1.0) }
                event.currentController = teamsInZone.singleOrNull()
            }
            arena.family.equals("score", true) -> applyMovingScore(event, teamsInZone)
            arena.family.equals("moving", true) -> applyMovingScore(event, teamsInZone)
            arena.family.equals("conquest", true) -> tickConquest(event, arena, teamsInZone, playersInZone, sideOf)
            else -> tickCaptureFamily(event, arena, teamsInZone)
        }
        if (previousController != event.currentController) lifecycle(event, net.badgersmc.ek.api.KothLifecycle.CONTROL_CHANGED)
        if (events[event.id] !== event || event.state != EventState.ACTIVE) return
        // Leave the horn and bells clear of control chimes during the tiebreak.
        if (overtime == null) {
            // Whoever held the point and no longer does hears the lost note, along with team members
            // nearby. That includes a holder pushed straight off by another team, who also hears the new holder's chime.
            CaptureSoundPolicy.lostBy(previousController, event.currentController)?.let { team ->
                runCatching { playCaptureSound(event, CaptureCue.LOST, nearbyTeamMembers(event, team)) }.onFailure { logger("KOTH capture sound failed", it) }
            }
            CaptureSoundPolicy.capturedBy(previousController, event.currentController)?.let {
                runCatching { playCaptureSound(event, CaptureCue.CAPTURE) }.onFailure { logger("KOTH capture sound failed", it) }
            }
        }
        val controller = event.currentController
        val earned = heldSecond || (controller != null && (event.scores[controller] ?: 0.0) > (previousScores[controller] ?: 0.0))
        val scorers = if (event.presenceScoring && overtime == null) teamsInZone else listOfNotNull(controller?.takeIf { earned })
        protectedMatches[event.id]?.observe(teamsInZone, controller, earned, scorers)
        val actors = teamsInZone.associateWith { mutableSetOf<UUID>() }
        observed.forEach { (player, team) ->
            if (team != null && sides[team] == team) {
                actors[team]?.add(player.uniqueId)
                if (team.mode == TeamMode.SOLO) {
                    if (event.presenceScoring) event.soloNames[player.uniqueId] = player.name
                    event.resolution?.rememberSolo(player.uniqueId, player.name)
                }
            }
        }
        scorers.forEach { event.scoringParticipation.record(it, actors[it].orEmpty()) }
        event.resolution?.observe(now, actors, controller?.takeIf { earned && teamsInZone.size == 1 })
        // The final observed second may complete a hold exactly at the deadline, never after it.
        if (overtime != null && (overtime.winner != null || now >= overtime.deadline)) {
            finishEvent(event, overtime.winner)
            return
        }
        overtime?.requestFinalRecheck(now)?.let { due -> recheckHold(event, overtime, due) }
        if (event.blitzRule == null && !event.presenceScoring && overtime == null && !arena.family.equals("score", true) && !arena.family.equals("moving", true) && !arena.family.equals("conquest", true) &&
            controller != null && (event.scores[controller] ?: 0.0) >= arena.captureSeconds) {
            finishEvent(event, controller)
            return
        }

        val contested = teamsInZone.size > 1
        if (cfg.display.actionbar) showCaptureStatus(event, playersInZone,
            contested && (overtime != null || arena.family.lowercase() in setOf("score", "moving", "conquest") || arena.contestWhenMultipleCappers), cfg, sideOf)
        val timeLeft = if (overtime != null) "OVERTIME • " + formatTime(overtime.remaining(now))
            else formatTime(event.endsAt.countdownSeconds(now))
        val recipients = eventRecipients(event)
        objectiveMarkerService.show(
            event,
            markerAudience(event, recipients),
            showStaticObjective = event.isPrivateTest && cfg.privateTesting.showObjectiveParticles,
            movingFloor = cfg.display.movingFloor,
        )
        displayService.showKoth(
            arena.id,
            capperName(event),
            timeLeft,
            contested,
            displayProgress(event, now),
            recipients,
            !event.isPrivateTest,
            cfg.display,
            event,
            arena.name,
            if (event.presenceScoring || (event.arena.teamObjective && event.guildScoring)) event.standings().map { (team, score) -> finishName(event, team) to score } else emptyList(),
        )

        if (!event.isPrivateTest && cfg.discord.enabled && cfg.discord.liveUpdateSeconds > 0) {
            val last = discordLastUpdates[event.id]
            if (last == null || now.epochSecond - last >= cfg.discord.liveUpdateSeconds) {
                discordLastUpdates[event.id] = now.epochSecond
                discordWebhook.sendLiveUpdate(event.id, event.arena.name, event.currentController, contested, timeLeft)
            }
        }
    }

    /** Use the same server-thread scheduler as the delayed cues. Re-read players, not a cached winner.
     * Two ticks suffice for ordinary jitter. If the clock stalls, the normal one-second loop takes over. */
    private fun recheckHold(event: KothEvent, overtime: ConquestOvertime, due: Instant, retry: Boolean = true) {
        scheduleSound(1L) {
            if (events[event.id] === event && event.state == EventState.ACTIVE &&
                event.overtime === overtime && overtime.awaitingRecheck(due)) {
                if (clock.instant() >= due) tickActive(event, cfgLoader())
                else if (retry) recheckHold(event, overtime, due, retry = false)
            }
        }
    }

    private fun tickCaptureFamily(event: KothEvent, arena: KothArena, teamsInZone: List<TeamId>) {
        val step = applyCaptureControl(event, teamsInZone)
        step.left?.let { controller -> announceLeave(event, controller) }
        step.entered?.let { team ->
            event.leaveAnnouncedFor = null
            sendEventMessage(
                event,
                lang.arenaMsg(
                    "koth.enter",
                    "entered" to PresenceHud.teamLabel(teamName(team), event.guildScoring),
                    "koth_name" to arena.name.arenaComponent(),
                    "captime" to formatTime(captureTimeLeft(event, team)),
                ),
                captureOnly = true,
            )
        }
        if (step.progressCurrent) tickCaptureProgress(event, arena)
    }

    private fun captureTimeLeft(event: KothEvent, team: TeamId): Long {
        val held = if (event.arena.teamObjective) event.scores[team]?.toLong() ?: 0L else 0L
        return (event.arena.captureSeconds - held).coerceAtLeast(0L)
    }

    private fun announceLeave(event: KothEvent, controller: TeamId) {
        if (event.leaveAnnouncedFor == controller) return
        event.leaveAnnouncedFor = controller
        // The lost note itself is played by tick(), the same way for every arena type.
        sendEventMessage(
            event,
            lang.arenaMsg(
                "koth.leave",
                "left" to PresenceHud.teamLabel(teamName(controller), event.guildScoring),
                "koth_name" to event.arena.name.arenaComponent(),
                "time_left" to formatTime(captureTimeLeft(event, controller)),
            ),
            captureOnly = true,
        )
    }

    private fun tickConquest(event: KothEvent, arena: KothArena, teamsInZone: List<TeamId>, players: List<Player>,
                             sideOf: (Player) -> TeamId?) {
        if (arena.teamObjective) {
            val holder = teamsInZone.singleOrNull()
            val count = if (holder == null) 0 else players.count { sideOf(it) == holder }
            return TeamObjectives.score(event,teamsInZone,count)
        }
        if (teamsInZone.size != 1) {
            event.currentController = null
            return
        }
        val team = teamsInZone.first()
        event.currentController = team
        // Allies standing with the holder count toward the capture speed bonus.
        val capperCount = players.count { player -> sideOf(player) == team }
        val multiplier = arena.captureSpeedBonuses[capperCount] ?: 1.0
        event.addScore(team, multiplier)
    }

    private fun tickCaptureProgress(event: KothEvent, arena: KothArena) {
        val controller = event.currentController ?: return
        val gained = (event.scores[controller] ?: 0.0) + 1.0
        val next = if (event.blitzRule == net.badgersmc.ek.config.BlitzRule.SOLO_HOLD) gained
            else min(arena.captureSeconds.toDouble(), gained)
        event.scores[controller] = next
        val secondsLeft = arena.captureSeconds - next.toInt()
        if (secondsLeft > 0 && secondsLeft % 30 == 0) {
            sendEventMessage(
                event,
                lang.arenaMsg(
                    "koth.capping",
                    "capping" to PresenceHud.teamLabel(teamName(controller), event.guildScoring),
                    "koth_name" to arena.name.arenaComponent(),
                    "time_left" to formatTime(secondsLeft.toLong()),
                ),
                captureOnly = true,
            )
        }
    }

    private val suppressed = HillInvisibility<org.bukkit.potion.PotionEffect>()

    internal fun discardInvisibility(player: Player) = suppressed.discard(player.uniqueId)

    internal fun restoreInvisibility(player: Player) {
        val (original, remaining) = suppressed.take(player.uniqueId, Bukkit.getCurrentTick()) ?: return
        if (!player.isDead && !player.hasInvisibility()) {
            player.addPotionEffect(original.withDuration(remaining))
        }
    }

    private fun restoreDepartedPlayers() {
        for (id in suppressed.players()) {
            val player = Bukkit.getPlayer(id)
            if (player == null || player.isDead) suppressed.discard(id)
            else if (!onScoringHill(player)) restoreInvisibility(player)
        }
    }

    internal fun onScoringHill(player: Player): Boolean {
        if (!player.subjectToHillVisibility()) return false
        val loc = player.location
        return allEvents().any { match ->
            if (!match.presenceScoring || !match.liveAnnounced || match.state != EventState.ACTIVE ||
                !match.isParticipant(player.uniqueId)) return@any false
            val zone = match.arena.zone
            if (!match.arena.family.equals("moving", true)) return@any zone.contains(loc)
            val point = match.movingPoint ?: return@any false
            loc.world?.name == zone.worldName &&
                KothService.isMovingCaptureEligible(zone, loc.x, loc.y, loc.z, point.first, point.third)
        }
    }

    private fun visibleCompetitor(player: Player): Boolean {
        if (!player.subjectToHillVisibility()) return false
        player.removeHillInvisibility()?.let { effect ->
            suppressed.save(player.uniqueId, effect, effect.duration, Bukkit.getCurrentTick())
        }
        return !player.isInvisible
    }

    private fun playersInStaticCaptureZone(event: KothEvent): List<Player> =
        Bukkit.getOnlinePlayers().filter { player ->
            player.isValid && !player.isDead && player.gameMode != GameMode.SPECTATOR &&
                event.isParticipant(player.uniqueId) && event.arena.zone.contains(player.location)
        }

    /** A moving point has its own marker that follows it; a fixed outline would sit where the point started. */
    private fun showsCaptureOutline(event: KothEvent) = !event.arena.family.equals("moving", true)

    /**
     * Who sees the moving point's marker: the usual event audience, plus anyone close enough to chase it, since the
     * moving arena is rarely inside the regions that receive capture notifications.
     */
    private fun markerAudience(event: KothEvent, recipients: List<Player>): List<Player> {
        if (!event.arena.family.equals("moving", true)) return recipients
        val point = event.movingPoint ?: return recipients
        val range = MOVING_MARKER_DISTANCE * MOVING_MARKER_DISTANCE
        val nearby = Bukkit.getOnlinePlayers().filter { player ->
            player.world.name == event.arena.zone.worldName && event.isParticipant(player.uniqueId) &&
                (event.isPrivateTest || notificationsEnabled(player)) &&
                player.location.let { (it.x - point.first) * (it.x - point.first) + (it.z - point.third) * (it.z - point.third) } <= range
        }
        return (recipients + nearby).distinctBy { it.uniqueId }
    }

    private fun playersNearMovingPoint(event: KothEvent): List<Player> {
        val arena = event.arena
        val point = calculateMovingPoint(event)
        event.movingPoint = point
        if (Bukkit.getWorld(arena.zone.worldName) == null) return emptyList()
        val (x, _, z) = point
        return Bukkit.getOnlinePlayers().filter { player ->
            val location = player.location
            player.isValid && !player.isDead && player.gameMode != GameMode.SPECTATOR &&
                event.isParticipant(player.uniqueId) && player.world.name == arena.zone.worldName &&
                isMovingCaptureEligible(arena.zone, location.x, location.y, location.z, x, z)
        }
    }

    private fun calculateMovingPoint(event: KothEvent): Triple<Double, Double, Double> {
        val world = Bukkit.getWorld(event.arena.zone.worldName) ?: return Triple(0.0, 80.0, 0.0)
        val center = event.arena.zone.center(world)
        val elapsed = (clock.millis() - event.startsAt.toEpochMilli()).coerceAtLeast(0) / 1000.0
        val (x, z) = movingPointAt(
            elapsed,
            event.arena.movingSquareSize,
            event.arena.movingSpeedBlocksPerSecond,
            center.x,
            center.z,
        )
        return Triple(x, center.y, z)
    }

    private fun resolveWinner(event: KothEvent): TeamId? {
        val (winner, score) = event.scores.maxByOrNull { it.value } ?: return null
        if (score <= 0.0 || event.scores.count { it.value == score } > 1) return null
        return winner
    }

    /** The slot was consumed; closing it as a no-contest must not refund a delivered paid start. */
    private fun closeUnplayed(event: KothEvent, reason: FinishReason) {
        if (events[event.id] !== event || event.state != EventState.ACTIVE) return
        event.state = EventState.CANCELLED
        val description = if (TeamObjectives.incompleteHold(event)) "Solo Capture ended without a full hold" else when (reason) {
            FinishReason.NO_PLAY -> "No qualifying objective play"
            FinishReason.INDISTINGUISHABLE -> "No supported distinction between finalists"
            else -> "Objective verification interrupted"
        }
        lifecycle(event, net.badgersmc.ek.api.KothLifecycle.CANCELLED, reason = reason.name)
        try {
            settleConsumedStart(event)
            runCompletionStep(event, "no-contest announcement") {
                sendEventMessage(event, if (TeamObjectives.incompleteHold(event))
                    TeamObjectives.label(event).append(net.kyori.adventure.text.Component.text(" • Time expired without a full hold. No winner."))
                else overtimeMessages.cancelled(event.arena.name, reason))
            }
            if (!event.isPrivateTest) runCompletionStep(event, "Discord no-contest notification") {
                discordWebhook.sendCancelled(event.id, event.arena.name, description)
            }
        } finally {
            cleanupEvent(event)
        }
        processQueue()
    }

    private fun settleConsumedStart(event: KothEvent) {
        event.paymentReceipt?.let { receipt ->
            runCompletionStep(event, "payment settlement") {
                if (!receipt.settle()) {
                    logger("KOTH '${event.arena.id}' start could not be marked SETTLED; manual reconciliation required", null)
                }
            }
        }
    }

    private fun finishEvent(event: KothEvent, direct: TeamId?) {
        if (events[event.id] !== event || event.state != EventState.ACTIVE) return
        val ledger = event.resolution
        val decision = if (direct == null) ledger?.resolve(event.scores) else null
        val candidate = direct ?: decision?.winner
        if (ledger != null) {
            val protection = protectedMatches[event.id]
            if (protection != null) {
                refreshProtection(protection)
                Bukkit.getOnlinePlayers().forEach { teamFor(it, event) }
            }
            if (protection?.available == false) return closeUnplayed(event, FinishReason.INVALID_EVIDENCE)
            if (candidate == null) return closeUnplayed(event, checkNotNull(decision).reason)
            if (!ledger.hasEligibleActor(candidate) { id -> protection == null ||
                    (id !in protection.invalidPlayers && id !in protection.ineligibleAccounts) })
                return closeUnplayed(event, FinishReason.INVALID_EVIDENCE)
        }
        val enoughSides = event.isPrivateTest || event.scoringParticipation.teamCount() >= cfgLoader().fairness.minimumParticipatingTeams
        if (candidate != null && !enoughSides) withheldReasons[event.id] = "INSUFFICIENT_SIDES"
        val frozenProgression = progressionMatches[event.id]
        // Precede protection's irreversible winner reservation with a durable reconciliation handle.
        val keepLegacy = frozenProgression?.enabled != true || frozenProgression.cosmeticTrack
        val legacyCandidate = candidate?.takeIf { enoughSides && !event.isPrivateTest && keepLegacy }
        val ownsLegacyPayout = legacyCandidate != null && try {
            checkNotNull(legacyRewards) { "Legacy reward journal not installed" }
                .begin(event.id, event.arena.id, legacyCandidate.storageKey(), clock.instant())
        } catch (e: Exception) {
            logger("KOTH ${event.id} legacy payout journal unavailable; no payout will be dispatched", e); false
        }
        val winner = protectedWinner(event, candidate.takeIf { enoughSides })
        // Freeze qualifying opposition before completion listeners run. An accepted round payout
        // can use the ordinary unopposed exception, but the one-time Pioneer honor cannot.
        val pioneerQualified = winner != null && event.id in pioneerRounds &&
            protectedMatches[event.id]?.qualifyingOpponents(winner)?.isNotEmpty() == true
        // Snapshot the winning contributors before lifecycle listeners run. This also works on
        // a public manual opener, where ordinary cosmetic progression is deliberately disabled.
        val witnesses = if (winner?.mode == TeamMode.GUILD && !event.isPrivateTest &&
            (event.id in pioneerRounds || (cfgLoader().serverFirstsEnabled && stats.serverFirst(TeamMode.GUILD) == null))) {
            protectedMatches[event.id]?.honorContributors(winner,
                event.scoringParticipation.eligible(winner, cfgLoader().fairness.contributorMinimumPercent)).orEmpty()
        } else emptySet()
        if (ownsLegacyPayout && winner == null) runCompletionStep(event, "legacy payout withheld") { legacyRewards!!.withhold(event.id) }
        val withheld = withheldReasons[event.id]
        val unranked = candidate != null && winner == null && (
            withheld == "REPEATED_OPPONENT" ||
                (ledger != null && withheld in setOf("INSUFFICIENT_SIDES", "INSUFFICIENT_OPPOSITION"))
            )
        if (ledger != null && winner == null && !unranked) return closeUnplayed(event, FinishReason.INVALID_EVIDENCE)
        event.state = EventState.COMPLETED
        // Snapshot recipients/chance draws before notifying observers or announcing the win.
        val prepared = if (ownsLegacyPayout && winner != null) try {
            val ops = legacyPayoutPlan(event,winner)
            if (legacyRewards!!.plan(event.id,ops)) ops else null
        } catch (e: Exception) {
            logger("KOTH ${event.id} payout planning failed; no dispatch; check /ekoth payouts",e); null
        } else null
        val wasContested = event.scores.size > 1 || ((event.overtime != null || ledger != null) && event.scoringParticipation.teamCount() > 1)
        // Existing Guilds listeners grant XP on a non-null COMPLETED winner, regardless of reason.
        // An unranked on-field result is presentation only; never leak it into a credit channel.
        val resultReason = if (unranked) "UNRANKED:${withheldReasons[event.id]}" else decision?.reason?.name
        lifecycle(event, net.badgersmc.ek.api.KothLifecycle.COMPLETED, winner, resultReason)
        try {
            frozenProgression?.takeIf { it.enabled }?.let { policy ->
                runCompletionStep(event, "verified progression") {
                    val protection = protectedMatches[event.id]
                    val qualified = winner?.let { event.scoringParticipation.eligible(it, policy.contributionPercent) }.orEmpty()
                    val scored = event.scoringParticipation.snapshot().flatMap { (team, ledger) -> ledger.map { (id, seconds) ->
                        MatchContribution(id, team.storageKey(), seconds, team == winner && id in qualified &&
                            protection != null && id !in protection.invalidPlayers && id !in protection.ineligibleAccounts)
                    } }
                    val scoredIds=scored.map { it.player }.toSet()
                    val contributions=scored + matchParticipants[event.id].orEmpty().filterKeys { it !in scoredIds }
                        .map { (id,team) -> MatchContribution(id,team,0,false) }
                    progressionSink?.complete(VerifiedMatch(event.id, event.arena.id, event.arena.family, event.source.name,
                        clock.instant(), winner?.storageKey(), winner?.let { protection?.opponentGroups(it) }.orEmpty(),
                        // Keep measured play even when protection vetoes a payout. Eligibility stays winner-only.
                        contributions, candidate?.let { protection?.oppositionSeconds(it) } ?: 0,
                        protection?.allianceChanged ?: true, (resultReason?.let { "result=$it; " } ?: "") +
                            "protectionPolicy=${protection?.config}; ${protection?.audit() ?: "PROTECTION_REQUIRED"}",
                        candidate?.let { protection?.evidence(it) } ?: ContestEvidence(),
                        winner?.let { protection?.side(it) }.orEmpty(), matchArenaIdentities[event.id] ?: event.arena.id), policy)
                    contributions.map { it.player }.distinct().forEach { id -> Bukkit.getPlayer(id)?.sendMessage("Your KOTH result is available in /ekoth results.") }
                }
            }
            settleConsumedStart(event)
            if (winner != null) {
                runCompletionStep(event, "winner announcement") {
                    sendEventMessage(
                        event,
                        when {
                            decision != null -> overtimeMessages.judged(event.arena.name, finishName(event, winner), decision.reason, event.guildScoring)
                            event.overtime != null -> overtimeMessages.victory(event.arena.name, finishName(event, winner), event.guildScoring)
                            else -> lang.arenaMsg("koth.capture", "captured" to
                                PresenceHud.teamLabel(if (ledger != null || event.presenceScoring) finishName(event, winner) else teamName(winner), event.guildScoring),
                                "koth_name" to event.arena.name.arenaComponent())
                        },
                    )
                }
                runCompletionStep(event, "capture victory sound") { playCaptureSound(event, CaptureCue.WIN) }
                if (!event.isPrivateTest) {
                    // If stats fail, keep its durable LIVE row unresolved. Never infer another series was first.
                    val official = pioneerRounds.remove(event.id)
                    runCompletionStep(event, "statistics update") {
                        val wonAt = clock.instant()
                        // Use the final, accepted winner (including overtime), not regulation scores or challenge eligibility.
                        val firstAvailable = cfgLoader().serverFirstsEnabled && stats.serverFirst(winner.mode) == null
                        val result = if (firstAvailable || (official != null && pioneerQualified))
                            ServerFirst.candidate(event, winner, wonAt) {
                                if (ledger != null && winner.mode == TeamMode.SOLO) ledger.soloName(winner.id)
                                else guilds.winnerName(winner)
                            }
                        else null
                        if (result == null) stats.recordWin(event.id, winner.storageKey(), event.arena.id, wonAt)
                        else if (stats.recordRecognition(result, firstAvailable, witnesses)) {
                            runCompletionStep(event, "server-first announcement") {
                                sendEventMessage(event, result.serverFirstAnnouncement(event.arena.name))
                            }
                        }
                        if (official != null) runCompletionStep(event, "Blitz Pioneer settlement") {
                            if (!pioneerQualified) {
                                check(stats.blitzPioneer.excludeUnopposedWin(official, winner, wonAt)) {
                                    "Unopposed Blitz round needs reconciliation"
                                }
                            } else if (result != null) {
                                stats.blitzPioneer.finish(official, result)?.let { award ->
                                    sendEventMessage(event, award.pioneerAnnouncement())
                                }
                            }
                        }
                    }
                    if (prepared != null && event.arena.id == "koth2" && event.source == EventKind.ADMIN) {
                        runCompletionStep(event, "WinterFell opening evidence") {
                            stats.sealWinterFellOpening(event, winner, event.id in protectedMatches)
                        }
                    }
                    runCompletionStep(event, "reward execution") {
                        if (prepared != null) dispatchPlannedLegacyRewards(event.id,checkNotNull(legacyRewards),prepared,logger)
                    }
                }
            } else {
                runCompletionStep(event, "no-winner announcement") {
                    val reason = withheldReasons[event.id]
                    val held = candidate?.takeIf { reason != null }
                    val message = when {
                        unranked -> overtimeMessages.unranked(event.arena.name, finishName(event, checkNotNull(candidate)),
                            checkNotNull(reason), event.guildScoring)
                        held != null -> lang.arenaMsg(withheldMessage(reason!!),
                            "captured" to PresenceHud.teamLabel(if (event.overtime != null) overtimeTeamName(held) else teamName(held), event.guildScoring),
                            "koth_name" to event.arena.name.arenaComponent())
                        candidate == null && event.overtime != null -> overtimeMessages.timeout(event.arena.name)
                        else -> lang.arenaMsg("koth.no_winner", "koth_name" to event.arena.name.arenaComponent())
                    }
                    sendEventMessage(event, message)
                }
            }
        } finally {
            cleanupEvent(event)
        }

        if (winner != null && !event.isPrivateTest) {
            runCompletionStep(event, "Discord capture notification") {
                discordWebhook.sendCapture(event.id, event.arena.name, winner, wasContested)
            }
            runCompletionStep(event, "firework celebration") {
                fireworkService.celebrate(event.arena.zone)
            }
        }
        if (winner == null && !event.isPrivateTest) {
            runCompletionStep(event, "Discord outcome notification") {
                if (unranked) discordWebhook.sendUnranked(event.id, event.arena.name, finishName(event, checkNotNull(candidate)))
                else discordWebhook.sendNoWinner(event.id, event.arena.name)
            }
        }
        processQueue()
    }

    private inline fun runCompletionStep(event: KothEvent, label: String, block: () -> Unit) {
        runCatching(block).onFailure { error ->
            logger("KOTH '${event.arena.id}' $label failed during completion", error)
        }
    }

    private fun withheldMessage(reason: String) = when (reason) {
        "INSUFFICIENT_OPPOSITION" -> "koth.no_winner_unopposed"
        "INSUFFICIENT_SIDES" -> "koth.no_winner_sides"
        else -> "koth.no_winner_unverified"
    }

    private fun cleanupEvent(event: KothEvent) {
        // Only cancellations / withheld outcomes remain here. Paid rounds settle through their verified history.
        if (pioneerRounds.remove(event.id) != null) runCompletionStep(event, "Blitz Pioneer cancellation") {
            check(stats.blitzPioneer.cancel(event.id)) { "Blitz round ${event.id} needs reconciliation" }
        }
        withheldReasons.remove(event.id)
        captureSoundLimiter.remove(event.id)
        lostSoundLimiter.remove(event.id)
        captureSoundGeneration.remove(event.id)
        protectedMatches.remove(event.id)
        progressionMatches.remove(event.id)
        matchArenaIdentities.remove(event.id)
        matchParticipants.remove(event.id)
        recipientBudgets.remove(event.id)
        event.clearScores()
        event.currentController = null
        events.remove(event.id)
        restoreDepartedPlayers()
        discordLastUpdates.remove(event.id)
        reminderCounters.remove(event.arena.id)
        runCatching { eventTerminated(event.id) }
            .onFailure { logger("KOTH '${event.arena.id}' restriction cleanup failed", it) }
        runCatching { displayService.clear(event.arena.id) }
            .onFailure { logger("KOTH '${event.arena.id}' display cleanup failed", it) }
        runCatching { zoneBorderService.hide(event.id.toString()) }
            .onFailure { logger("KOTH '${event.arena.id}' zone-border cleanup failed", it) }
        runCatching { objectiveMarkerService.clear(event.id, event.arena.zone.worldName) }
            .onFailure { logger("KOTH '${event.arena.id}' moving floor cleanup failed", it) }
    }

    private fun legacyPayoutPlan(event: KothEvent, winner: TeamId): List<LegacyReward> {
        protectedMatches[event.id]?.let { recipientBudgets[event.id] = it.config.maximumRecipientCommands }
        val arena = event.arena
        // A judge may choose a prior participant who left. Vault uses the UUID. A name-targeted
        // command is not allowed to follow that old name to a different account.
        val soloDecision = (event.presenceScoring || event.resolution != null) && winner.mode == TeamMode.SOLO
        val name = sanitizeName(when {
            soloDecision -> checkNotNull(event.soloNames[winner.id] ?: event.resolution?.soloName(winner.id))
            event.overtime != null && winner.mode == TeamMode.SOLO ->
                checkNotNull(Bukkit.getPlayer(winner.id)) { "Overtime winner disconnected before payout planning" }.name
            else -> teamName(winner)
        })
        val guildId = winner.id.takeIf { winner.mode == TeamMode.GUILD }
        val ops = mutableListOf<LegacyReward>()
        val rewards = cfgLoader().rewards[(arena.rewardFamily ?: if (arena.keepInventory) "keep-inventory" else arena.family).lowercase()]
        if (rewards != null) {
            if (guildId != null && rewards.guildVaultMoney > 0.0) {
                ops += LegacyReward("GUILD_BANK", winner.storageKey(), rewards.guildVaultMoney.toString()) {
                    guilds.depositToVault(guildId, rewards.guildVaultMoney, "KOTH win reward")
                }
            } else if (winner.mode == TeamMode.SOLO && rewards.soloVaultMoney > 0.0) {
                ops += LegacyReward("VAULT", winner.storageKey(), rewards.soloVaultMoney.toString()) {
                    economy.deposit(winner.id, rewards.soloVaultMoney)
                }
            }
        }
        fun console(target: String, command: String, allowed: () -> Boolean = { true }) {
            ops += LegacyReward("CONSOLE",target,command) { allowed() && Bukkit.dispatchCommand(Bukkit.getConsoleSender(),command) }
        }
        fun recipient(player: Player, command: String, mustBeWinner: Boolean) {
            val id = player.uniqueId
            val originalName = player.name
            console(id.toString(),command) {
                // Never retarget a frozen grant after a disconnect, identity or guild change.
                Bukkit.getPlayer(id)?.let { live ->
                    live.name == originalName && (!mustBeWinner || teamFor(live,event) == winner)
                } == true
            }
        }
        fun expand(command: String) {
            if (command.startsWith("bank", ignoreCase = true)) {
                if (guildId == null) return
                val amount = command.split("\\s+".toRegex()).getOrNull(1)?.toDoubleOrNull()
                ops += LegacyReward("GUILD_BANK",winner.storageKey(),amount?.toString() ?: command) {
                    amount != null && guilds.depositToVault(guildId, amount, "KOTH guild reward")
                }
                return
            }
            var resolved = command.replace("{PLAYER}",name).replace("{FACTION}",name).replace("{KOTH}",arena.id)
            if (event.id in protectedMatches) resolved = resolved.replace("{ALL_ONLINE}","{CONTRIBUTORS}")
            if ("{CONTRIBUTORS}" in resolved) {
                event.scoringParticipation.eligible(winner, cfgLoader().fairness.contributorMinimumPercent)
                    .mapNotNull { Bukkit.getPlayer(it) }.filter { teamFor(it,event) == winner }
                    .sortedWith(compareByDescending<Player> { event.scoringParticipation.playerSeconds(winner,it.uniqueId) }.thenBy { it.uniqueId.toString() })
                    .filter { consumeRecipientBudget(event) }.forEach {
                        recipient(it,resolved.replace("{CONTRIBUTORS}",it.name).replace("{ALL_ONLINE}",it.name),true)
                    }
            } else if ("{ALL_ONLINE}" in resolved) {
                val recipients = guildId?.let { guilds.onlineMembers(it) } ?: Bukkit.getOnlinePlayers()
                recipients.sortedBy { it.uniqueId.toString() }.forEach { recipient(it,resolved.replace("{ALL_ONLINE}",it.name),guildId != null) }
            } else if (soloDecision && ("{PLAYER}" in command || "{FACTION}" in command)) {
                console(winner.storageKey(), resolved) { Bukkit.getPlayer(winner.id)?.name == name }
            } else console(winner.storageKey(),resolved)
        }
        arena.rewards.forEach(::expand)
        arena.chancedRewards.forEach { (command, chance) ->
            if (ThreadLocalRandom.current().nextDouble() * 100.0 < chance) expand(command)
        }
        return ops
    }

    @Synchronized
    fun startEvent(
        arena: KothArena,
        durationOverride: Int? = null,
        kind: EventKind = EventKind.PLAYER_COMMAND,
        delaySeconds: Int = 0,
        paymentReceipt: PaymentReceipt? = null,
        teamMode: TeamMode = TeamMode.SOLO,
    ): Boolean {
        if (conflicts(arena)) return false
        if (!checkRewardedStart(arena, kind)) return false
        val cfg = cfgLoader()
        if (!cfg.locks.state.allows(kind)) return false
        if (cfg.schedule.weekly?.permits(arena.id, arena.family) == false) return false
        val now = clock.instant()
        val start = now.plusSeconds(delaySeconds.coerceAtLeast(0).toLong())
        val live = start.plusSeconds(warmupFor(arena))
        val event = KothEvent(
            id = UUID.randomUUID(),
            arena = TeamObjectives.route(arena, teamMode, cfg.teamObjectives && kind != EventKind.PRIVATE_TEST),
            startsAt = start,
            endsAt = live.plusSeconds((durationOverride ?: arena.durationSeconds).toLong()),
            liveAt = live,
            state = if (delaySeconds > 0) EventState.STARTING else EventState.ACTIVE,
            teamMode = if (arena.ignoreFactions) TeamMode.SOLO else teamMode,
            paymentReceipt = paymentReceipt,
            source = kind,
        )
        activeEvent = event
        if (event.state == EventState.ACTIVE) {
            try {
                activateEvent(event, cfg)
            } catch (error: Throwable) {
                logger("KOTH '${arena.id}' failed during activation", error)
                cancelEvent(
                    event,
                    CancellationReason.ACTIVATION_FAILURE,
                    announce = false,
                    advanceQueue = false,
                )
                return false
            }
        }
        return true
    }

    @Synchronized
    fun queueStart(
        arena: KothArena,
        kind: EventKind = EventKind.SCHEDULED,
        scheduledAt: Instant = clock.instant(),
        teamMode: TeamMode = TeamMode.SOLO,
        occurrenceId: String? = null,
    ): Boolean {
        if (queueDirty && !persistQueue()) return false
        if (occurrenceId != null && eventQueue.any { it.occurrenceId == occurrenceId }) return true

        val queued = QueuedEvent(
            arenaId = arena.id,
            startSource = kind,
            scheduledAt = scheduledAt,
            teamMode = if (arena.ignoreFactions) TeamMode.SOLO else teamMode,
            occurrenceId = occurrenceId,
            blitzRule = if (kind == EventKind.SCHEDULED) BlitzRound.parse(occurrenceId)?.rule(cfgLoader().schedule.weekly)
                else null,
        )
        eventQueue += queued
        if (!persistQueue()) {
            eventQueue.remove(queued)
            queueDirty = false
            return false
        }
        return true
    }

    @Synchronized
    fun processQueue() {
        if (suppressNextQueueProcess) { suppressNextQueueProcess = false; return }
        if (processingQueue || (queueDirty && !persistQueue())) return
        processingQueue = true
        try {
            while (true) {
                val next = eventQueue.firstOrNull() ?: return
                val arena = arenaResolver(next.arenaId)
                val snapshot = if (next.state != QueuedEventState.COMPLETED && next.state != QueuedEventState.DISCARDED &&
                    next.startSource == EventKind.SCHEDULED) cfgLoader() else null
                if (snapshot != null && fenced(next, clock.instant(), arena, snapshot)) {
                    if (eventQueue.firstOrNull() == next) return
                    continue
                }
                if (next.state != QueuedEventState.COMPLETED && next.state != QueuedEventState.DISCARDED && arena != null && conflicts(arena)) return
                val before = next
                when (next.state) {
                    QueuedEventState.COMPLETED -> if (!compactCompleted(next)) return
                    QueuedEventState.DISCARDED -> if (!reconcileDiscarded(next)) return
                    QueuedEventState.ACTIVATING -> resumeActivating(next, snapshot)
                    QueuedEventState.READY -> processReady(next, snapshot)
                }
                if (eventQueue.firstOrNull() == before || eventQueue.firstOrNull()?.arenaId == before.arenaId) return
            }
        } finally { processingQueue = false }
    }

    private fun processReady(next: QueuedEvent, snapshot: EnthusiaKothConfig?) {
        val now = clock.instant()
        if (now.isBefore(next.nextAttemptAt)) return
        if (!scheduledClaimAllowsActivation(next)) return
        if (blitzSlotPassed(next, now)) {
            logger("Skipping blitz round ${next.occurrenceId} in '${next.arenaId}': it could not start before its slot ended", null)
            removeInvalidQueued(next)
            return
        }

        val arena = arenaResolver(next.arenaId)
        if (arena == null) {
            removeInvalidQueued(next)
            return
        }
        val cfg = snapshot ?: cfgLoader()
        if (!cfg.locks.state.allows(next.startSource)) {
            eventQueue[0] = retryLater(next, now)
            if (!persistQueue()) {
                logger("Failed to persist retry timing for queued KOTH '${next.arenaId}'; the prior durable READY state is still recoverable", null)
            }
            return
        }

        val activating = next.copy(
            state = QueuedEventState.ACTIVATING,
            activationId = next.activationId ?: UUID.randomUUID(),
        )
        eventQueue[0] = activating
        if (!persistQueue()) {
            eventQueue[0] = next
            queueDirty = false
            logger("Deferred queued KOTH '${next.arenaId}' because READY -> ACTIVATING could not be persisted", null)
            return
        }

        if (!startDurableActivation(activating, arena, recovered = false)) {
            retryActivation(activating, now)
        }
    }

    /**
     * A blitz round that still has not started once its slot (round plus break) is over is dropped. Otherwise a round
     * that can never start, for example one blocked by start readiness, would hold the queue and every round after it.
     */
    private fun blitzSlotPassed(next: QueuedEvent, now: Instant): Boolean {
        if (next.startSource != EventKind.SCHEDULED || BlitzRound.parse(next.occurrenceId) == null) return false
        return !now.isBefore(next.scheduledAt.plusSeconds(cfgLoader().schedule.blitz.slotSeconds))
    }

    private fun fenced(next: QueuedEvent, now: Instant, arena: KothArena?, cfg: EnthusiaKothConfig): Boolean {
        if (next.startSource != EventKind.SCHEDULED) return false
        if (cfg.schedule.weekly == null && next.occurrenceId?.startsWith("weekly:") != true) return false
        if (now < next.scheduledAt) return true
        val item = ScheduledOccurrence(next.occurrenceId.orEmpty(), next.arenaId, next.scheduledAt, next.teamMode)
        val preset = BlitzRound.parse(item.id)?.rule(cfg.schedule.weekly)
        if (preset == next.blitzRule && WeeklyCalendar.admits(cfg, item, now) &&
            (arena == null || cfg.schedule.weekly?.permits(arena.id, arena.family) != false)) return false
        logger("Skipping fenced KOTH slot ${next.occurrenceId} at ${next.scheduledAt}", null)
        removeInvalidQueued(next)
        return true
    }

    private fun resumeActivating(next: QueuedEvent, snapshot: EnthusiaKothConfig?) {
        val now = clock.instant()
        if (!scheduledClaimAllowsActivation(next)) return
        val arena = arenaResolver(next.arenaId)
        if (arena == null) {
            removeInvalidQueued(next)
            return
        }
        val cfg = snapshot ?: cfgLoader()
        if (!cfg.locks.state.allows(next.startSource) || next.activationId == null) {
            retryActivation(next, now)
            return
        }
        if (!startDurableActivation(next, arena, recovered = true)) {
            retryActivation(next, now)
        }
    }

    private fun startDurableActivation(next: QueuedEvent, configured: KothArena, recovered: Boolean): Boolean {
        val blitzRound = next.occurrenceId?.takeIf { next.startSource == EventKind.SCHEDULED }?.let(BlitzRound::parse)
        val arena = blitzRound?.let { BlitzRound.apply(configured, cfgLoader().schedule.blitz) } ?: configured
        if (conflicts(arena)) return false
        if (!checkRewardedStart(arena, next.startSource)) return false
        val cfg = cfgLoader()
        if (!cfg.locks.state.allows(next.startSource)) return false
        val activationId = next.activationId ?: return false
        if (bindScheduledMatch != null && next.startSource == EventKind.SCHEDULED) {
            val allowed = runCatching { bindScheduledMatch(next, activationId) }.getOrElse {
                logger("Scheduled match binding unavailable for " + next.occurrenceId, it)
                return false
            }
            if (!allowed) {
                // This entry conflicts with a durable final. Retrying it would block the rest of the queue.
                removeInvalidQueued(next)
                return true
            }
        }
        val now = clock.instant()
        val live = now.plusSeconds(warmupFor(arena))
        // A delayed exclusive Blitz round may use only the remainder of its fixed play window.
        val end = if (cfg.schedule.weekly != null && blitzRound != null)
            next.scheduledAt.plusSeconds(arena.durationSeconds.toLong())
        else live.plusSeconds(arena.durationSeconds.toLong())
        if (live >= end) return false
        val objective = next.blitzRule?.let { BlitzRound.objective(arena, it) }
            ?: TeamObjectives.route(arena, next.teamMode, cfg.teamObjectives && next.startSource != EventKind.PRIVATE_TEST)
        val regular = next.startSource == EventKind.SCHEDULED && blitzRound == null
        val event = KothEvent(
            id = activationId,
            arena = if (regular && (objective.teamObjective || !(cfg.presenceScoring || cfg.guildPresence)))
                TeamObjectives.regularAllies(objective, next.teamMode, next.scheduledAt.atZone(cfg.schedule.zone).toLocalDate())
            else objective,
            startsAt = now,
            endsAt = end,
            liveAt = live,
            state = EventState.ACTIVE,
            teamMode = if (arena.ignoreFactions) TeamMode.SOLO else next.teamMode,
            source = next.startSource,
            occurrenceId = next.occurrenceId,
        )
        event.blitzRule = next.blitzRule
        activeEvent = event
        activateQueuedEvent(event, cfg, recovered)
        if (blitzRound != null && event.state == EventState.ACTIVE && !recovered) {
            runCatching { blitzRoundStarted(blitzRound, event) }.onFailure { logger("KOTH blitz round announcement failed", it) }
        }

        val completed = next.copy(state = QueuedEventState.COMPLETED)
        eventQueue[0] = completed
        if (!persistQueue()) {
            logger(
                "KOTH '${next.arenaId}' activation ${event.id} is active but COMPLETED could not be persisted; " +
                    "the durable ACTIVATING record will resume the same activation id after a hard crash",
                null,
            )
            return true
        }
        compactCompleted(completed)
        return true
    }

    private fun retryActivation(next: QueuedEvent, now: Instant) {
        eventQueue[0] = retryLater(next, now)
        if (!persistQueue()) {
            logger(
                "Failed to persist ACTIVATING -> READY retry for KOTH '${next.arenaId}'; " +
                    "the durable ACTIVATING record remains recoverable and will retry the same occurrence after restart",
                null,
            )
        }
    }

    private fun compactCompleted(completed: QueuedEvent): Boolean {
        if (eventQueue.firstOrNull() != completed) return true
        eventQueue.removeAt(0)
        if (persistQueue()) return true
        eventQueue.add(0, completed)
        logger(
            "Could not compact completed queued KOTH '${completed.arenaId}'; its durable COMPLETED marker will prevent replay after restart",
            null,
        )
        return false
    }

    private fun removeInvalidQueued(next: QueuedEvent) {
        if (acknowledgeDiscarded == null) {
            eventQueue.removeAt(0)
            if (!persistQueue()) {
                eventQueue.add(0, next)
                logger("Could not durably remove invalid queued KOTH '${next.arenaId}'; keeping it until the removal can be persisted", null)
                return
            }
            logger("Removing permanently invalid queued KOTH '${next.arenaId}'", null)
            return
        }
        val discarded=next.copy(state=QueuedEventState.DISCARDED)
        eventQueue[0]=discarded
        if (!persistQueue()) {
            eventQueue[0]=next
            queueDirty=false
            logger("Could not durably mark invalid queued KOTH '${next.arenaId}'; keeping it until the marker can be persisted", null)
            return
        }
        logger("Removing permanently invalid queued KOTH '${next.arenaId}'", null)
        reconcileDiscarded(discarded)
    }

    private fun reconcileDiscarded(entry: QueuedEvent): Boolean {
        // Never replay a foreign preview record as a new match or silently acknowledge it.
        if (acknowledgeDiscarded == null) return false
        val acknowledged=runCatching { acknowledgeDiscarded(entry) }.getOrElse {
            logger("Could not reconcile discarded KOTH '${entry.arenaId}'",it);false
        }
        if (!acknowledged) return false
        return compactCompleted(entry)
    }

    private fun scheduledClaimAllowsActivation(event: QueuedEvent): Boolean {
        if (event.startSource != EventKind.SCHEDULED || event.occurrenceId == null) return true
        val scheduleStore = queueStore as? ScheduleStateStore ?: return true
        return runCatching {
            when (scheduleStore.claimStatus("start:${event.occurrenceId}")) {
                ScheduleClaimStatus.PENDING -> false
                ScheduleClaimStatus.COMMITTED, null -> true
            }
        }.getOrElse { error ->
            logger("Could not verify schedule claim for queued KOTH '${event.arenaId}'; activation remains deferred", error)
            false
        }
    }

    private fun retryLater(event: QueuedEvent, now: Instant): QueuedEvent = event.copy(
        attempts = if (event.attempts == Int.MAX_VALUE) Int.MAX_VALUE else event.attempts + 1,
        nextAttemptAt = now.plusSeconds(QUEUE_RETRY_SECONDS),
        state = QueuedEventState.READY,
        activationId = if (bindScheduledMatch == null) null else event.activationId,
    )

    fun nextQueued(): QueuedEvent? = synchronized(this) { eventQueue.firstOrNull { it.state != QueuedEventState.COMPLETED } }
    fun queuedEvents(): List<QueuedEvent> = synchronized(this) { eventQueue.filter { it.state != QueuedEventState.COMPLETED } }
    internal fun queuedOccurrenceIds(): Set<String> = synchronized(this) { eventQueue.mapNotNull { it.occurrenceId }.toSet() }

    /** Runs [block] under the queue lock so no handoff interleaves; null while the queue is unsaved. */
    @Synchronized
    internal fun <T> withQueueEvidence(block: (Set<String>?) -> T): T =
        block(if (queueDirty) null else eventQueue.mapNotNull { it.occurrenceId }.toSet())

    @Synchronized
    fun clearQueue(): Boolean {
        // A discarded row is the durable retry record for an unacknowledged cancellation.
        if (eventQueue.any { it.state == QueuedEventState.DISCARDED }) return false
        if (acknowledgeDiscarded == null) {
            val previous = eventQueue.toList()
            eventQueue.clear()
            if (persistQueue()) return true
            eventQueue.addAll(previous)
            return false
        }
        if (queueDirty && !persistQueue()) return false
        // An activation that is already live must finish through the normal lifecycle.
        if (eventQueue.any { queued -> queued.state == QueuedEventState.ACTIVATING &&
                    queued.activationId != null && events.containsKey(queued.activationId) }) return false
        val previous = eventQueue.toList()
        eventQueue.clear()
        eventQueue.addAll(previous.filter { it.state != QueuedEventState.COMPLETED &&
            it.startSource == EventKind.SCHEDULED && it.occurrenceId != null }
            .map { it.copy(state = QueuedEventState.DISCARDED) })
        if (!persistQueue()) {
            eventQueue.clear();eventQueue.addAll(previous);queueDirty=false
            return false
        }
        while (eventQueue.isNotEmpty()) {
            if (!reconcileDiscarded(eventQueue.first())) return false
        }
        return true
    }

    private fun persistQueue(): Boolean {
        return try {
            queueStore.save(eventQueue)
            queueDirty = false
            true
        } catch (error: Throwable) {
            queueDirty = true
            logger("Failed to persist KOTH queue; durable state was not advanced", error)
            false
        }
    }

    @Synchronized
    fun startPrivateTest(
        arena: KothArena,
        ownerId: UUID,
        cfg: EnthusiaKothConfig,
        teamMode: TeamMode,
        access: PrivateTestAccess,
        quickTiming: Boolean,
    ): Boolean {
        if (!supportsPrivateTesting(arena, cfg.presenceScoring)) return false
        if (activeEvent != null || !cfg.locks.state.allows(EventKind.PRIVATE_TEST)) return false
        val testing = cfg.privateTesting
        val lobbySeconds = testing.lobbySeconds.coerceAtLeast(0)
        val duration = if (quickTiming) {
            testing.quickMatchDurationSeconds.takeIf { it > 0 } ?: arena.durationSeconds
        } else {
            arena.durationSeconds
        }
        val capture = if (quickTiming) {
            testing.quickCaptureSeconds.takeIf { it > 0 } ?: arena.captureSeconds
        } else {
            arena.captureSeconds
        }
        val now = clock.instant()
        val event = KothEvent(
            id = UUID.randomUUID(),
            arena = arena.copy(durationSeconds = duration, captureSeconds = capture),
            startsAt = now.plusSeconds(lobbySeconds.toLong()),
            endsAt = now.plusSeconds(lobbySeconds + warmupFor(arena) + duration),
            liveAt = now.plusSeconds(lobbySeconds + warmupFor(arena)),
            state = if (lobbySeconds > 0) EventState.STARTING else EventState.ACTIVE,
            teamMode = if (arena.ignoreFactions) TeamMode.SOLO else teamMode,
            owner = ownerId,
            isPrivateTest = true,
            privateTestAccess = access,
            lobbySeconds = lobbySeconds,
        )
        event.join(ownerId)
        if (event.state == EventState.ACTIVE && cfg.presenceScoring) {
            event.presenceScoring = true
            event.overtimeEnabled = true
        }
        activeEvent = event
        if (event.state == EventState.ACTIVE) lifecycle(event, net.badgersmc.ek.api.KothLifecycle.STARTED)
        Bukkit.getPlayer(ownerId)?.let { owner ->
            if (lobbySeconds > 0) {
                val key = if (access == PrivateTestAccess.PERMISSION_JOIN) "private.lobby_open_staff" else "private.lobby_open_self"
                owner.sendMessage(lang.msg(key, "seconds" to lobbySeconds.toString()))
            } else if (event.presenceScoring) {
                owner.sendMessage(net.kyori.adventure.text.Component.text("Private ${event.scoringLabel} • ${duration}s • 1 point/s on the hill"))
            } else {
                owner.sendMessage(lang.msg("private.started", "duration" to duration.toString(), "capture" to capture.toString()))
            }
        }
        return true
    }

    @Synchronized
    fun forceEnd(
        reason: CancellationReason = CancellationReason.ADMINISTRATIVE,
        announce: Boolean = reason == CancellationReason.ADMINISTRATIVE,
        arenaId: String? = null,
    ): Boolean {
        val selected = if (arenaId == null) allEvents().take(1) else allEvents().filter { it.arena.id == arenaId }
        return selected.firstOrNull()?.let { cancelEvent(it, reason, announce) } ?: false
    }

    private fun cancelEvent(
        event: KothEvent,
        reason: CancellationReason,
        announce: Boolean,
        advanceQueue: Boolean = reason != CancellationReason.RELOAD && reason != CancellationReason.PLUGIN_DISABLE,
    ): Boolean {
        if (events[event.id] !== event || event.state in setOf(EventState.COMPLETED, EventState.CANCELLED, EventState.ENDING)) return false
        lastCancellationRefundPending = false
        if (announce) {
            runCatching { sendEventMessage(event, lang.arenaMsg("koth.ended", "koth_name" to event.arena.name.arenaComponent())) }
                .onFailure { logger("KOTH '${event.arena.id}' cancellation announcement failed", it) }
        }
        val refunded = refundPayment(event, reason)
        lastCancellationRefundPending = !refunded
        event.state = EventState.CANCELLED
        lifecycle(event, net.badgersmc.ek.api.KothLifecycle.CANCELLED, reason = reason.name)
        if (!event.isPrivateTest) {
            runCompletionStep(event, "Discord cancellation notification") {
                discordWebhook.sendCancelled(event.id, event.arena.name, when (reason) {
                    CancellationReason.ADMINISTRATIVE -> "Stopped by staff"
                    CancellationReason.RELOAD -> "Plugin reloaded"
                    CancellationReason.PLUGIN_DISABLE -> "Server or plugin stopped"
                    CancellationReason.ACTIVATION_FAILURE -> "Unable to start the event"
                    else -> "Event cancelled"
                })
            }
        }
        cleanupEvent(event)
        if (advanceQueue) processQueue()
        return true
    }

    private fun refundPayment(event: KothEvent, reason: CancellationReason): Boolean {
        val receipt = event.paymentReceipt ?: return true
        if (!receipt.beginRefund()) {
            val complete = receipt.isRefunded() || !receipt.isOutstanding()
            if (!complete) notifyPendingRefund(receipt, reason)
            return complete
        }
        val refunded = try {
            economy.deposit(receipt.payerId, receipt.amount)
        } catch (error: Throwable) {
            logger(
                "KOTH ${reason.name.lowercase()} refund threw for ${receipt.payerId} amount ${receipt.amount}; journal remains REFUNDING for manual reconciliation",
                error,
            )
            notifyPendingRefund(receipt, reason)
            return false
        }
        if (!receipt.completeRefund(refunded)) {
            logger(
                "KOTH ${reason.name.lowercase()} refund result could not be persisted for ${receipt.payerId} amount ${receipt.amount}; durable state remains REFUNDING for manual reconciliation",
                null,
            )
            notifyPendingRefund(receipt, reason)
            return false
        }
        if (!refunded) notifyPendingRefund(receipt, reason)
        return refunded
    }

    private fun notifyPendingRefund(receipt: PaymentReceipt, reason: CancellationReason) {
        logger(
            "KOTH ${reason.name.lowercase()} refund remains unresolved for ${receipt.payerId} amount ${receipt.amount}; durable payment-journal recovery or manual reconciliation is required",
            null,
        )
        runCatching { Bukkit.getPlayer(receipt.payerId) }
            .onFailure { logger("Could not notify ${receipt.payerId} about the pending KOTH refund", it) }
            .getOrNull()
            ?.sendMessage(lang.msg("command.error.refund_failed"))
    }

    private var allianceCache: Pair<Instant, Map<UUID, Set<UUID>>?>? = null

    /** Each team on the point mapped to the side it plays for; without allies-help every team is its own side. */
    private fun alliedSides(event: KothEvent, teams: List<TeamId>): Map<TeamId, TeamId> {
        if (!event.arena.alliesHelp) return teams.associateWith { it }
        val overtime = event.overtime
        val holder = event.currentController?.takeIf { it.mode == TeamMode.GUILD && overtime?.eligible(it) != false }
        // A lone guild may be helping an absent holder.
        val needsAllianceCheck = if (holder != null) teams.any { it.mode == TeamMode.GUILD && it != holder }
            else teams.count { it.mode == TeamMode.GUILD } >= 2
        if (!needsAllianceCheck) return teams.associateWith { it }
        val now = clock.instant()
        // Alliances change rarely; reading them at most every five seconds keeps the per-second tick cheap.
        val graph = allianceCache?.takeIf { Duration.between(it.first, now).seconds < 5 }?.second
            ?: runCatching { guilds.allianceGraph() }.getOrNull().also { allianceCache = now to it }
            ?: return teams.associateWith { it }
        // An eliminated ally standing beside a finalist must not take the lead by login order.
        val ordered = if (overtime != null && !overtime.openRace) teams.sortedByDescending { overtime.eligible(it) } else teams
        return allySides(ordered, holder) { a, b -> graph[a.id]?.contains(b.id) == true || graph[b.id]?.contains(a.id) == true }
    }

    private fun consumeRecipientBudget(event: KothEvent): Boolean {
        val remaining = recipientBudgets[event.id] ?: return true
        if (remaining <= 0) return false
        recipientBudgets[event.id] = remaining - 1
        return true
    }

    private fun teamFor(player: Player, event: KothEvent): TeamId? {
        val match = protectedMatches[event.id] ?: return event.resolveTeam(player.uniqueId, guilds.playerGuildId(player))
        if (!match.accountEligible(accountEvidence(player), clock.instant())) {
            match.ineligibleAccounts.add(player.uniqueId)
            return null
        }
        return runCatching { match.team(player.uniqueId, guilds.playerGuildIds(player.uniqueId)) }
            .getOrElse { match.reconcile(null); null }
    }

    private fun teamName(team: TeamId): String = if (team.mode == TeamMode.GUILD) {
        guilds.guildName(team.id) ?: team.id.toString().take(8)
    } else Bukkit.getOfflinePlayer(team.id).name ?: team.id.toString().take(8)

    private fun sanitizeName(raw: String): String = raw
        .replace(Regex("§[0-9a-fk-orA-FK-OR]"), "")
        .replace(Regex("<[^>]*>"), "")
        .filter { it.isLetterOrDigit() || it == '_' }

    private fun finishName(event: KothEvent, team: TeamId): String =
        if (team.mode == TeamMode.SOLO) event.soloNames[team.id] ?: event.resolution?.soloName(team.id) ?: overtimeTeamName(team)
        else overtimeTeamName(team)

    private fun overtimeTeamName(team: TeamId): String = when (team.mode) {
        TeamMode.GUILD -> guilds.guildName(team.id)?.takeIf { it.isNotBlank() } ?: "Unknown guild"
        TeamMode.SOLO -> Bukkit.getPlayer(team.id)?.name ?: "Unknown player"
    }

    fun capperName(event: KothEvent): String? = event.currentController?.let {
        if (event.presenceScoring) finishName(event, it)
        else if (event.overtime != null) overtimeTeamName(it) else teamName(it)
    }

    private fun locString(zone: CaptureZone): String {
        val world = Bukkit.getWorld(zone.worldName) ?: return "?,?,?"
        val center = zone.center(world)
        return "${center.blockX}, ${center.blockY}, ${center.blockZ}"
    }

    /** Tells each player on the point, above their hotbar, whether they are capturing, contested or still being held off. */
    private fun showCaptureStatus(event: KothEvent, playersInZone: List<Player>, contested: Boolean, cfg: EnthusiaKothConfig,
                                  sideOf: (Player) -> TeamId?) {
        event.overtime?.let { overtime ->
            if (playersInZone.isEmpty()) return
            val message = overtimeMessages.action(overtime, overtime.remaining(clock.instant()), contested, capperName(event), event.guildScoring)
            playersInZone.filter(notificationsEnabled).forEach { it.sendActionBar(message) }
            return
        }
        val controller = event.currentController
        if (event.presenceScoring) {
            playersInZone.filter { event.isPrivateTest || notificationsEnabled(it) }.forEach { player ->
                val team = sideOf(player)
                val points = team?.let { event.scores[it]?.toInt() ?: 0 }
                player.sendActionBar(PresenceHud.score(event.guildScoring, points))
            }
            return
        }
        if (event.arena.teamObjective) {
            val clockText = formatTime(event.endsAt.countdownSeconds(clock.instant()))
            playersInZone.filter(notificationsEnabled).forEach { player ->
                player.sendActionBar(TeamObjectives.action(event,sideOf(player),contested,clockText))
            }
            return
        }
        val left = if (event.arena.family.equals("capture", true)) {
            (event.arena.captureSeconds - (controller?.let { event.scores[it] } ?: 0.0)).toLong().coerceAtLeast(0)
        } else event.endsAt.countdownSeconds(clock.instant())
        val values = arrayOf("koth_name" to event.arena.name.arenaComponent(), "progress_bar" to progressBarText(event, cfg.progressBar),
            "time_left" to formatTime(left), "capper" to PresenceHud.teamLabel(capperName(event) ?: "Someone", event.guildScoring))
        // This is feedback for the player standing on the point, not a broadcast, so the capture-region audience does not apply.
        playersInZone.filter { event.isPrivateTest || notificationsEnabled(it) }.forEach { player ->
            val key = when {
                contested -> "koth.actionbar.contested"
                controller == null -> "koth.actionbar.starting"
                sideOf(player) == controller -> "koth.actionbar.capturing"
                else -> "koth.actionbar.held"
            }
            player.sendActionBar(lang.arenaMsg(key, *values))
        }
    }

    private fun progressBarText(event: KothEvent, cfg: ProgressBarConfig): String {
        val progress = if (event.arena.family.equals("moving", true) || event.arena.family.equals("conquest", true) || event.arena.family.equals("score", true)) {
            displayProgress(event, clock.instant()).toDouble()
        } else {
            val maximum = event.arena.captureSeconds.coerceAtLeast(1).toDouble()
            ((event.scores.values.maxOrNull() ?: 0.0) / maximum).coerceIn(0.0, 1.0)
        }
        val filled = (progress * cfg.length).toInt()
        return cfg.character.repeat(filled) + lang.raw("progress_bar.empty_color") +
            cfg.character.repeat((cfg.length - filled).coerceAtLeast(0))
    }

    private fun eventRecipients(event: KothEvent, captureOnly: Boolean = true): List<Player> = if (event.isPrivateTest) {
        event.participants.mapNotNull { Bukkit.getPlayer(it) }
    } else Bukkit.getOnlinePlayers().filter { notificationsEnabled(it) && (!captureOnly || captureAudience(event, it)) }

    /** The regional capture audience plus anyone standing on the point, who should always hear their own capture. */
    private fun captureSoundRecipients(event: KothEvent): List<Player> {
        val onPoint = if (event.arena.family.equals("moving", true)) playersNearMovingPoint(event) else playersInStaticCaptureZone(event)
        return (eventRecipients(event, captureOnly = true) + onPoint.filter { event.isPrivateTest || notificationsEnabled(it) })
            .distinctBy { it.uniqueId }
    }

    /** Online members of [team] within hearing distance of the point, such as a holder who just stepped off. */
    private fun nearbyTeamMembers(event: KothEvent, team: TeamId): List<Player> {
        val zone = event.arena.zone
        // A moving point is measured from where it is now, not from the middle of the square it travels.
        val moving = event.movingPoint?.takeIf { event.arena.family.equals("moving", true) }
        val centerX = moving?.first ?: ((zone.minX + zone.maxX) / 2.0)
        val centerZ = moving?.third ?: ((zone.minZ + zone.maxZ) / 2.0)
        val halfWidth = if (moving != null) zone.radius else maxOf(zone.maxX - zone.minX, zone.maxZ - zone.minZ) / 2.0
        val reach = (LOST_SOUND_DISTANCE + halfWidth).let { it * it }
        return Bukkit.getOnlinePlayers().filter { player ->
            event.isParticipant(player.uniqueId) && player.world.name == zone.worldName && teamFor(player, event) == team &&
                (player.location.x - centerX).let { it * it } + (player.location.z - centerZ).let { it * it } <= reach
        }
    }

    /** One event-wide chat line. Only capture-region listeners and players on the point get the title and sound. */
    private fun announceOvertime(event: KothEvent, overtime: ConquestOvertime, cfg: EnthusiaKothConfig, now: Instant) {
        runActivationStep(event, "overtime announcement") {
            sendEventMessage(event, overtimeMessages.opening(event.arena.name, overtime.openRace, overtime.remaining(now), event.resolution != null))
        }
        runActivationStep(event, "overtime effects") {
            val listeners = captureSoundRecipients(event).filter { it.isOnline }
            if (listeners.isEmpty()) return@runActivationStep
            if (cfg.display.startTitle) {
                val title = overtimeMessages.title(event.arena.name)
                listeners.forEach { it.showTitle(title) }
            }
            if (!cfg.display.startEffects || !cfg.captureSounds.enabled) return@runActivationStep
            val audience = listeners.mapTo(mutableSetOf()) { it.uniqueId }
            KothSounds.OVERTIME.forEach { layer ->
                val play = {
                    if (events[event.id] === event && event.state == EventState.ACTIVE && event.overtime === overtime &&
                        clock.instant() < overtime.deadline && cfgLoader().captureSounds.enabled && cfgLoader().display.startEffects) {
                        captureSoundRecipients(event).filter { it.isOnline && it.uniqueId in audience }.forEach { player ->
                            runCatching { player.playSound(player.location, layer.sound, org.bukkit.SoundCategory.PLAYERS, layer.volume, layer.pitch) }
                                .onFailure { logger("Could not play KOTH overtime cue for a recipient", it) }
                        }
                    }
                }
                if (layer.delayTicks == 0L) play() else scheduleSound(layer.delayTicks, play)
            }
        }
    }

    private fun playCaptureSound(event: KothEvent, cue: CaptureCue, alsoTo: List<Player> = emptyList()) {
        val generation = if (cue == CaptureCue.WIN) null else
            (captureSoundGeneration.getOrDefault(event.id, 0L) + 1L).also { captureSoundGeneration[event.id] = it }
        val settings = cfgLoader().captureSounds
        if (!settings.enabled) return
        val sounds = when (cue) {
            CaptureCue.CAPTURE -> listOf(settings.capture, settings.captureAccent, settings.captureAccent2, settings.captureAccent3)
            CaptureCue.LOST -> listOf(settings.lost)
            CaptureCue.WIN -> settings.victoryNotes()
        }.filter { it.sound.isNotBlank() && it.volume > 0f }
        if (sounds.isEmpty()) return
        // The capture chime and the lost note each wait out sounds.control-cooldown-seconds; the victory sound never does.
        if (cue == CaptureCue.CAPTURE && !captureSoundLimiter.allow(event.id, clock.millis(), settings.cooldownSeconds)) return
        if (cue == CaptureCue.LOST && !lostSoundLimiter.allow(event.id, clock.millis(), settings.cooldownSeconds)) return
        val extra = alsoTo.filter { event.isPrivateTest || notificationsEnabled(it) }
        val audience = (captureSoundRecipients(event) + extra).map { it.uniqueId }.toSet()
        val controller = event.currentController
        sounds.forEach { layer ->
            val play = {
                // A delayed note must not escape a cancelled/replaced event, changed control or audience.
                val active = cue == CaptureCue.WIN || layer.delayTicks == 0L || (events[event.id] === event && event.state == EventState.ACTIVE &&
                    captureSoundGeneration[event.id] == generation &&
                    (cue != CaptureCue.CAPTURE || event.currentController == controller))
                if (active && cfgLoader().captureSounds.enabled) (captureSoundRecipients(event) + extra).distinctBy { it.uniqueId }
                    .filter { it.uniqueId in audience }.forEach { player ->
                        runCatching { player.playSound(player.location, layer.sound, org.bukkit.SoundCategory.PLAYERS, layer.volume, layer.pitch) }
                            .onFailure { logger("Could not play KOTH capture sound for a recipient", it) }
                    }
            }
            if (layer.delayTicks == 0L) play() else scheduleSound(layer.delayTicks, play)
        }
    }

    private fun sendEventMessage(event: KothEvent, message: net.kyori.adventure.text.Component, captureOnly: Boolean = false) {
        if (event.isPrivateTest) eventRecipients(event, captureOnly).forEach { it.sendMessage(message) }
        else {
            eventRecipients(event, captureOnly).forEach { it.sendMessage(message) }
            Bukkit.getConsoleSender().sendMessage(message)
        }
    }

    private fun formatTime(seconds: Long): String {
        val safe = seconds.coerceAtLeast(0)
        val minutes = safe / 60
        val remainder = safe % 60
        return if (minutes > 0) "${minutes}m ${remainder}s" else "${remainder}s"
    }

    /** Ends every running KOTH. With [announce], their players are told it has ended. */
    fun shutdown(reason: CancellationReason = CancellationReason.PLUGIN_DISABLE, announce: Boolean = false) {
        if (reason == CancellationReason.RELOAD || reason == CancellationReason.PLUGIN_DISABLE) {
            suppressNextQueueProcess = true
        }
        var refundPending = false
        allEvents().forEach { cancelEvent(it, reason, announce = announce, advanceQueue = false); refundPending = refundPending || lastCancellationRefundPending }
        lastCancellationRefundPending = refundPending
        persistQueue()
    }
}
