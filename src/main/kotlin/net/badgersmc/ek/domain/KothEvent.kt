package net.badgersmc.ek.domain

import net.badgersmc.ek.application.PaymentReceipt
import net.badgersmc.ek.config.BlitzRule
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Display only. A positive fraction is the last visible second, not an expired match. */
internal fun Instant.countdownSeconds(now: Instant): Long {
    if (now >= this) return 0
    val left = Duration.between(now, this)
    return left.seconds + if (left.nano == 0) 0L else 1L
}

enum class PrivateTestAccess { OWNER_ONLY, PERMISSION_JOIN }

enum class PrivateJoinResult {
    JOINED,
    NOT_PRIVATE,
    EXPIRED,
    OWNER,
    OWNER_ONLY,
    ALREADY_JOINED,
}

data class KothEvent(
    val id: UUID,
    val arena: KothArena,
    val startsAt: Instant,
    val endsAt: Instant,
    @Volatile var state: EventState = EventState.STARTING,
    val owner: UUID? = null,
    val isPrivateTest: Boolean = false,
    val lobbySeconds: Int = 0,
    val paymentReceipt: PaymentReceipt? = null,
    val teamMode: TeamMode = TeamMode.SOLO,
    val privateTestAccess: PrivateTestAccess? = null,
    val source: EventKind = EventKind.ADMIN,
    /** The scheduled occurrence this event was started for, when it came from the schedule. */
    val occurrenceId: String? = null,
    /** When capturing opens. Later than [startsAt] while the arena builds itself; the match runs from here to [endsAt]. */
    val liveAt: Instant = startsAt,
) {
    /** Set once the KOTH has been announced as live, so the opening plays exactly once. */
    @Volatile var liveAnnounced: Boolean = false
    /** Regulation endsAt never moves. Active views include a single bounded tiebreak if one opens. */
    internal var overtimeEnabled: Boolean = false
    internal var presenceScoring: Boolean = false
    internal var blitzRule: BlitzRule? = null
    internal val guildScoring get() = teamMode == TeamMode.GUILD && !arena.ignoreFactions
    internal val scoringLabel get() = when {
        blitzRule != null -> checkNotNull(blitzRule).label
        arena.teamObjective -> if (guildScoring) "Guild Conquest" else "Solo Capture"
        guildScoring -> "Guild KOTH"
        else -> "Solo KOTH"
    }
    internal val openingLabel: String get() {
        val type = if (arena.teamObjective || blitzRule != null) scoringLabel else {
            val family = arena.family.replace('-', ' ').replace('_', ' ').trim().replaceFirstChar { it.uppercaseChar() }
            "$scoringLabel • $family"
        }
        if (!guildScoring) return type
        return "$type • Allies " + if (arena.alliesHelp && !presenceScoring) "enabled" else "disabled"
    }
    internal val soloNames = ConcurrentHashMap<UUID, String>()
    internal fun standings() = scores.entries.sortedWith(
        compareByDescending<Map.Entry<TeamId, Double>> { it.value }.thenBy { it.key.id }
    ).take(3).map { it.key to it.value.toInt() }
    internal var resolution: MatchResolution? = null
    @Volatile internal var overtime: ConquestOvertime? = null
    val effectiveEndsAt: Instant get() = overtime?.deadline ?: endsAt
    val scores: MutableMap<TeamId, Double> = ConcurrentHashMap()
    val scoringParticipation = ScoringParticipation()
    val participants: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
    @Volatile var currentController: TeamId? = null
    @Volatile var previousControllerTime: Double = 0.0
    @Volatile var movingPoint: Triple<Double, Double, Double>? = null
    @Volatile var movingStartEpoch: Long = 0
    @Volatile var leaveAnnouncedFor: TeamId? = null

    fun isParticipant(playerId: UUID): Boolean = !isPrivateTest || playerId in participants || playerId == owner
    fun join(playerId: UUID): Boolean = participants.add(playerId)
    fun leave(playerId: UUID): Boolean = participants.remove(playerId)
    fun isOwner(playerId: UUID): Boolean = owner == playerId

    fun joinPrivate(playerId: UUID): PrivateJoinResult {
        if (!isPrivateTest) return PrivateJoinResult.NOT_PRIVATE
        if (state !in setOf(EventState.STARTING, EventState.ACTIVE)) return PrivateJoinResult.EXPIRED
        if (isOwner(playerId)) return PrivateJoinResult.OWNER
        if (privateTestAccess != PrivateTestAccess.PERMISSION_JOIN) return PrivateJoinResult.OWNER_ONLY
        return if (join(playerId)) PrivateJoinResult.JOINED else PrivateJoinResult.ALREADY_JOINED
    }

    fun resolveTeam(playerId: UUID, guildId: UUID?): TeamId? {
        if (teamMode == TeamMode.SOLO || arena.ignoreFactions) return TeamId(TeamMode.SOLO, playerId)
        return guildId?.let { TeamId(TeamMode.GUILD, it) }
    }

    fun clearScores() { scores.clear() }
    fun addScore(team: TeamId, amount: Double) { scores.merge(team, amount, Double::plus) }
    fun setScore(team: TeamId, score: Double) { scores[team] = score }
}

data class KothArena(
    val id: String,
    val family: String,
    val zone: CaptureZone,
    val protectedRegion: CaptureZone? = null,
    val worldGuardRegion: String? = null,
    val durationSeconds: Int,
    val captureSeconds: Int,
    val leaveBehavior: CaptureLeaveBehavior = CaptureLeaveBehavior.RESET,
    val decayPerSecond: Double = 1.0,
    val movingSquareSize: Double = 20.0,
    val movingSpeedBlocksPerSecond: Double = 1.0,
    val ignoreFactions: Boolean = false,
    val contestWhenMultipleCappers: Boolean = true,
    /** Allied guilds on the point stand with each other as one side instead of contesting. */
    val alliesHelp: Boolean = false,
    val flaresMustBePlacedOnCap: Boolean = true,
    val schedule: List<String> = emptyList(),
    val rewards: List<String> = emptyList(),
    val chancedRewards: Map<String, Double> = emptyMap(),
    val captureSpeedBonuses: Map<Int, Double> = emptyMap(),
    val keepInventory: Boolean = false,
    val keepExperience: Boolean = true,
    val rewardFamily: String? = null,
    val displayName: String? = null,
    val teamObjective: Boolean = false,
) {
    val name: String get() = ArenaName.resolve(id, displayName)
}

data class TeamId(
    val mode: TeamMode,
    val id: UUID,
) {
    fun storageKey(): String = "${mode.name.lowercase()}:$id"
}
