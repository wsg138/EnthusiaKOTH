package net.badgersmc.ek.application

import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.EventKind
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.TeamMode
import net.badgersmc.ek.infrastructure.persistence.ScheduleClaimStatus
import net.badgersmc.ek.infrastructure.persistence.ScheduleStateStore
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

data class ScheduledOccurrence(
    val id: String,
    val arenaId: String,
    val instant: Instant,
    val teamMode: TeamMode = TeamMode.SOLO,
)

private data class ScheduleArena(val id: String, val family: String, val ignoreFactions: Boolean, val schedule: List<String>)

class ScheduleService(
    private val cfgLoader: () -> EnthusiaKothConfig,
    private val kothService: KothService,
    private val arenas: () -> Map<String, KothArena>,
    private val stateStore: ScheduleStateStore,
    private val clock: Clock,
    private val warningSink: (arenaId: String, minutes: Int) -> Unit = { _, _ -> },
    private val logger: (String) -> Unit,
    private val discordWarningMinutes: () -> Int = { 0 },
    private val discordWarningSink: (arenaId: String, minutes: Int) -> Unit = { _, _ -> },
    private val announceCrownFinal: (ScheduledOccurrence) -> Unit = {},
    private val exactWarningSink: ((arenaId: String, remainingSeconds: Int) -> Unit)? = null,
) {
    companion object {
        /** "1 minute" or "N minutes", for the pre-start warning. */
        fun startsIn(minutes: Int): String = if (minutes == 1) "1 minute" else "$minutes minutes"

        internal fun startsInSeconds(seconds: Int): String {
            val minutes = seconds / 60
            val rest = seconds % 60
            if (rest == 0) return startsIn(minutes)
            val tail = if (rest == 1) "1 second" else "$rest seconds"
            return if (minutes == 0) tail else "${startsIn(minutes)} $tail"
        }

        internal val MAX_CATCH_UP: Duration = Duration.ofMinutes(10)
        private const val WAIT_WORLD = "wait-world:"
        private val CLAIM_RETENTION: Duration = Duration.ofDays(3)

        internal fun parseScheduleTime(value: String): LocalTime? {
            val parts = value.trim().split(':')
            if (parts.size != 2) return null
            val hour = parts[0].toIntOrNull() ?: return null
            val minute = parts[1].toIntOrNull() ?: return null
            if (hour !in 0..23 || minute !in 0..59) return null
            return LocalTime.of(hour, minute)
        }
    }

    private val invalidLogged = mutableSetOf<String>()

    fun tick() = tickAt(clock.instant())

    internal fun tickAt(now: Instant) {
        val cfg = cfgLoader()
        val previous = stateStore.lastEvaluation()
        if (!cfg.schedule.enabled) {
            stateStore.pendingClaims(WAIT_WORLD).keys.forEach(stateStore::release)
            stateStore.setLastEvaluation(now)
            return
        }

        val lowerBound = now.minus(MAX_CATCH_UP)
        val from = when {
            previous == null -> now.minusSeconds(1)
            previous.isAfter(now) -> now.minusSeconds(1)
            previous.isBefore(lowerBound) -> lowerBound
            else -> previous
        }
        val warningSeconds = cfg.schedule.preStartWarningSeconds.coerceAtLeast(0)
        val discordMinutes = discordWarningMinutes().coerceAtLeast(0)
        val discordWarningSeconds = discordMinutes.toLong() * 60L
        val warningHorizon = maxOf(warningSeconds.toLong(), discordWarningSeconds)
        val loaded = arenas()
        val occurrences = occurrencesBetween(from, now.plusSeconds(warningHorizon), cfg, loaded)

        val warned = occurrences.filter { it.arenaId in loaded && it.instant.isAfter(now) && BlitzRound.parse(it.id)?.isFirst != false }
        if (warningSeconds > 0) {
            warned.forEach { occurrence ->
                val warningAt = occurrence.instant.minusSeconds(warningSeconds.toLong())
                if (warningAt.isAfter(from) && !warningAt.isAfter(now)) {
                    val claim = "warning:${occurrence.id}"
                    if (stateStore.claim(claim, warningAt)) {
                        // A delayed tick may leave only seconds before a Blitz start. Keep the old
                        // minute callback for consumers that do not opt into precise in-game text.
                        val left = Duration.between(now, occurrence.instant)
                        val seconds = left.seconds.toInt() + if (left.nano == 0) 0 else 1
                        if (exactWarningSink != null) exactWarningSink.invoke(occurrence.arenaId, seconds)
                        else warningSink(occurrence.arenaId, (warningSeconds + 59) / 60)
                        announceCrownFinal(occurrence)
                        if (!stateStore.commit(claim)) {
                            logger("KOTH warning claim '$claim' was delivered but could not be marked committed")
                        }
                    }
                }
            }
        }

        if (discordWarningSeconds > 0) {
            warned.forEach { occurrence ->
                val warningAt = occurrence.instant.minusSeconds(discordWarningSeconds)
                if (warningAt.isAfter(from) && !warningAt.isAfter(now)) {
                    val claim = "discord-warning:${occurrence.id}:$discordMinutes"
                    if (stateStore.claim(claim, warningAt)) {
                        discordWarningSink(occurrence.arenaId, discordMinutes)
                        if (!stateStore.commit(claim)) {
                            logger("KOTH Discord warning claim '$claim' was delivered but could not be marked committed")
                        }
                    }
                }
            }
        }

        // Durable metadata wins if a restart re-evaluates this slot after an administrator edited its arena.
        val due = recoverablePendingOccurrences(cfg)
            .plus(readyWorldWaits(now, cfg, loaded))
            .plus(occurrences.filter { it.instant.isAfter(from) && !it.instant.isAfter(now) })
            .distinctBy { it.id }
            .sortedWith(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id })

        var retryCursor: Instant? = null
        due.forEach { occurrence ->
            if (!WeeklyCalendar.admits(cfg, occurrence, now)) {
                if (invalidLogged.add("fenced:${occurrence.id}")) {
                    logger("KOTH scheduled occurrence '${occurrence.id}' does not own this weekly slot; skipped")
                }
                return@forEach
            }
            val arena = loaded[occurrence.arenaId]
            if (arena == null) {
                // A late world is not a failed queue write. Persist the original slot once and keep the
                // normal evaluation cursor moving so unrelated starts and warnings are not replayed.
                val start = "start:${occurrence.id}"
                if (stateStore.claimStatus(start) == ScheduleClaimStatus.COMMITTED) return@forEach
                if (cfg.arenas[occurrence.arenaId]?.enabled == true && !worldWaitExpired(occurrence, now, cfg)) {
                    val wait = WAIT_WORLD + occurrence.id
                    if (stateStore.claimStatus(wait) == null &&
                        !stateStore.claim(wait, occurrence.instant, occurrence.arenaId, occurrence.teamMode)
                    ) retryCursor = earlierRetryCursor(retryCursor, occurrence.instant)
                } else if (stateStore.claimStatus(start) == ScheduleClaimStatus.PENDING) {
                    // Existing transaction from an earlier run whose arena was removed or never loaded.
                    stateStore.release(start)
                }
            } else if (!handOff(occurrence, arena) && stateStore.claimStatus(WAIT_WORLD + occurrence.id) == null) {
                retryCursor = earlierRetryCursor(retryCursor, occurrence.instant)
            }
        }

        stateStore.setLastEvaluation(retryCursor ?: now)
        val protectedStartClaims = kothService.queuedOccurrenceIds()
            .mapTo(mutableSetOf()) { occurrenceId -> "start:$occurrenceId" }
        stateStore.prune(now.minus(CLAIM_RETENTION), protectedStartClaims)
        kothService.processQueue()
    }

    /** World-load refresh only reconciles observed dues for the arenas just registered. No global rewind or warnings. */
    fun onArenasLoaded(ids: Set<String>) {
        val cfg = cfgLoader()
        if (!cfg.schedule.enabled || ids.isEmpty()) return
        val loaded = arenas()
        readyWorldWaits(clock.instant(), cfg, loaded, ids)
            .sortedWith(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id })
            .forEach { handOff(it, loaded.getValue(it.arenaId)) }
    }

    private fun worldWaitExpired(occurrence: ScheduledOccurrence, now: Instant, cfg: EnthusiaKothConfig): Boolean =
        occurrence.instant.isBefore(now.minus(MAX_CATCH_UP)) ||
            (BlitzRound.parse(occurrence.id) != null && !now.isBefore(occurrence.instant.plusSeconds(cfg.schedule.blitz.slotSeconds)))

    private fun readyWorldWaits(
        now: Instant, cfg: EnthusiaKothConfig, loaded: Map<String, KothArena>, only: Set<String>? = null,
    ): List<ScheduledOccurrence> = stateStore.pendingClaims(WAIT_WORLD).mapNotNull { (key, row) ->
        val arenaId = row.arenaId ?: return@mapNotNull null
        if (only != null && arenaId !in only) return@mapNotNull null
        val occurrence = ScheduledOccurrence(key.removePrefix(WAIT_WORLD), arenaId, row.occurrence, row.teamMode ?: return@mapNotNull null)
        when {
            cfg.arenas[arenaId]?.enabled != true || worldWaitExpired(occurrence, now, cfg) ||
                (occurrence.instant <= now && !WeeklyCalendar.admits(cfg, occurrence, now)) ||
                stateStore.claimStatus("start:${occurrence.id}") == ScheduleClaimStatus.COMMITTED -> {
                stateStore.release(key)
                null
            }
            arenaId in loaded && !occurrence.instant.isAfter(now) -> occurrence
            else -> null
        }
    }

    /** True when no evaluation-cursor retry is required; the start: row is the queue's activation fence. */
    private fun handOff(occurrence: ScheduledOccurrence, arena: KothArena): Boolean {
        // Preserve the original durable normal handoff across opt-in. Do not claim it twice under a new ID.
        if (occurrence.id.startsWith("weekly:") && BlitzRound.parse(occurrence.id) == null &&
            cfgLoader().schedule.weekly?.let { occurrence.instant < it.blitzFrom } == true &&
            stateStore.priorRegularStart(occurrence.instant, occurrence.arenaId, occurrence.teamMode)) return true
        val claim = "start:${occurrence.id}"
        val status = stateStore.claimStatus(claim)
        val recoveringPending = status == ScheduleClaimStatus.PENDING
        when (status) {
            ScheduleClaimStatus.COMMITTED -> return true
            ScheduleClaimStatus.PENDING -> Unit
            null -> if (!stateStore.claim(claim, occurrence.instant, occurrence.arenaId, occurrence.teamMode)) return false
        }
        val queued = try {
            kothService.queueStart(
                arena,
                EventKind.SCHEDULED,
                occurrence.instant,
                occurrence.teamMode,
                occurrence.id,
            )
        } catch (error: Throwable) {
            logger("Scheduled occurrence ${occurrence.id} threw before its durable queue write completed: ${error.message}")
            false
        }

        if (queued) {
            if (!stateStore.commit(claim)) {
                logger(
                    "Scheduled occurrence ${occurrence.id} is durably queued but its claim could not be committed; " +
                        "queue activation will wait while pending-claim recovery reconciles it",
                )
            }
        } else if (recoveringPending) {
            logger(
                "Recovered scheduled occurrence ${occurrence.id} was not durably queued; " +
                    "its pending durable claim is retained for retry until handoff succeeds or is explicitly cancelled",
            )
        } else if (stateStore.release(claim)) {
            logger("Scheduled occurrence ${occurrence.id} was not durably queued; its claim was released for retry")
            return false
        } else {
            logger(
                "Scheduled occurrence ${occurrence.id} was not durably queued and its claim release also failed; " +
                    "the pending durable claim will be recovered after restart without duplicating the occurrence",
            )
        }
        if (queued && stateStore.claimStatus(claim) == ScheduleClaimStatus.COMMITTED &&
            stateStore.claimStatus(WAIT_WORLD + occurrence.id) != null
        ) stateStore.release(WAIT_WORLD + occurrence.id)
        return true
    }

    private fun recoverablePendingOccurrences(cfg: EnthusiaKothConfig): List<ScheduledOccurrence> =
        stateStore.pendingClaims("start:").mapNotNull { (claim, pending) ->
            val occurrenceId = claim.removePrefix("start:")
            val persistedArenaId = pending.arenaId
            val persistedTeamMode = pending.teamMode
            if (persistedArenaId != null && persistedTeamMode != null) {
                ScheduledOccurrence(
                    id = occurrenceId,
                    arenaId = persistedArenaId,
                    instant = pending.occurrence,
                    teamMode = persistedTeamMode,
                )
            } else {
                // Backward compatibility for short-lived transactional rows written before
                // immutable recovery metadata was added. New rows never depend on live config.
                occurrencesBetween(pending.occurrence.minusNanos(1), pending.occurrence, cfg)
                    .firstOrNull { it.id == occurrenceId }
                    .also { occurrence ->
                        if (occurrence == null && invalidLogged.add("pending:$claim")) {
                            logger(
                                "Legacy pending scheduled occurrence '$occurrenceId' cannot be reconstructed from the current schedule; " +
                                    "retaining its claim for explicit reconciliation",
                            )
                        }
                    }
            }
        }

    private fun earlierRetryCursor(current: Instant?, occurrence: Instant): Instant {
        val candidate = occurrence.minusNanos(1)
        return if (current == null || candidate.isBefore(current)) candidate else current
    }

    fun previewUpcoming(cfg: EnthusiaKothConfig, candidates: Map<String, KothArena>, count: Int = 8): List<ScheduledOccurrence> {
        val now = clock.instant()
        return occurrencesBetween(now, now.plus(Duration.ofDays(8)), cfg, candidates)
            .filter { it.instant.isAfter(now) }.sortedWith(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id }).take(count)
    }

    fun nextScheduledStart(): Instant? = nextOccurrenceAfter(clock.instant())?.instant

    fun nextEventInfo(): Pair<String, String>? {
        val now = clock.instant()
        val next = nextOccurrenceAfter(now) ?: return null
        return next.arenaId to formatDuration(Duration.between(now, next.instant).seconds.coerceAtLeast(0))
    }

    /** The exact occurrences the scheduler will resolve for a calendar date. */
    fun occurrencesForDate(date: LocalDate): List<ScheduledOccurrence> {
        val cfg = cfgLoader()
        if (!cfg.schedule.enabled) return emptyList()
        if (cfg.schedule.weekly != null) return WeeklyCalendar.occurrences(cfg, date)
        val result = mutableListOf<ScheduledOccurrence>()
        val roster = scheduleRoster(cfg, arenas())
        addArenaOccurrences(date, cfg.schedule.zone, result, roster)
        addLegacyOccurrences(date, cfg.schedule.zone, cfg, result, roster)
        addBlitzOccurrences(date, cfg.schedule.zone, cfg, result, roster)
        return result.sortedWith(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id })
    }

    internal fun nextOccurrenceAfter(now: Instant): ScheduledOccurrence? {
        val cfg = cfgLoader()
        if (!cfg.schedule.enabled) return null
        fun firstWithin(days: Long) = occurrencesBetween(now, now.plus(Duration.ofDays(days)), cfg)
            .filter { it.instant.isAfter(now) }
            .minWithOrNull(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id })
        return firstWithin(2) ?: if (cfg.schedule.blitz.enabled) firstWithin(8) else null
    }

    /** Static opportunities, not a promise that a match will have enough qualifying players. */
    internal fun upcomingRewardArenas(policy: ProgressionPolicy): Set<String> {
        val cfg = cfgLoader()
        if (!cfg.schedule.enabled || !cfg.locks.state.allows(EventKind.SCHEDULED)) return emptySet()
        val now = clock.instant()
        val loaded = arenas()
        val opposition = maxOf(policy.minimumOppositionSeconds, cfg.rewardProtection.minimumOppositionSeconds)
        return occurrencesBetween(now, now.plus(Duration.ofDays(8)), cfg, loaded).asSequence()
            .filter { it.instant.isAfter(now) }
            .filter { occurrence ->
                val arena = loaded[occurrence.arenaId] ?: return@filter false
                val seconds = if (BlitzRound.parse(occurrence.id) != null) cfg.schedule.blitz.roundSeconds else arena.durationSeconds
                seconds >= policy.minimumScoringSeconds && seconds >= opposition
            }.map { it.arenaId }.toSet()
    }

    /** The next start in one arena, from the full schedule so rotations stay as they really run. */
    fun nextStartFor(arenaId: String): ScheduledOccurrence? {
        val now = clock.instant()
        return occurrencesBetween(now, now.plus(Duration.ofDays(8)))
            .filter { it.arenaId == arenaId && it.instant.isAfter(now) }
            .minWithOrNull(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id })
    }

    internal fun occurrencesBetween(from: Instant, to: Instant, cfg: EnthusiaKothConfig = cfgLoader(), candidates: Map<String, KothArena> = arenas()): List<ScheduledOccurrence> {
        if (!cfg.schedule.enabled || to.isBefore(from)) return emptyList()
        val zone = cfg.schedule.zone
        val blitz = cfg.schedule.blitz
        val blitzSpanDays = if (blitz.enabled) (blitz.rounds.toLong() * blitz.slotSeconds + 86_399) / 86_400 else 0L
        val startDate = from.atZone(zone).toLocalDate().minusDays(1 + blitzSpanDays)
        val endDate = to.atZone(zone).toLocalDate().plusDays(1)
        val result = mutableListOf<ScheduledOccurrence>()
        val roster = scheduleRoster(cfg, candidates)
        var date = startDate
        while (!date.isAfter(endDate)) {
            if (cfg.schedule.weekly != null) {
                result += WeeklyCalendar.occurrences(cfg, date)
            } else {
                addArenaOccurrences(date, zone, result, roster)
                addLegacyOccurrences(date, zone, cfg, result, roster)
                addBlitzOccurrences(date, zone, cfg, result, roster)
            }
            date = date.plusDays(1)
        }
        val warningSeconds = maxOf(
            cfg.schedule.preStartWarningSeconds.coerceAtLeast(0).toLong(),
            discordWarningMinutes().coerceAtLeast(0).toLong() * 60L,
        )
        return result.filter { !it.instant.isBefore(from.minusSeconds(warningSeconds)) && !it.instant.isAfter(to) }
    }

    /** A Bukkit world is required to start an event, not to decide which arena owns a slot. */
    private fun scheduleRoster(cfg: EnthusiaKothConfig, loaded: Map<String, KothArena>): Collection<ScheduleArena> =
        buildMap {
            cfg.arenas.forEach { (id, a) -> if (a.enabled) put(id, ScheduleArena(id, a.family, a.ignoreFactions, a.schedule)) }
            // The preview may supply edited schedule values for an already loaded arena.
            loaded.forEach { (id, a) -> if (cfg.arenas[id]?.enabled != false) put(id, ScheduleArena(id, a.family, a.ignoreFactions, a.schedule)) }
        }.values

    private fun addArenaOccurrences(
        date: LocalDate,
        zone: ZoneId,
        result: MutableList<ScheduledOccurrence>,
        candidates: Collection<ScheduleArena>,
    ) {
        candidates.sortedBy { it.id }.forEach { arena ->
            arena.schedule.forEachIndexed { index, configured ->
                val time = parseOrLog("arena:${arena.id}:$index", configured) ?: return@forEachIndexed
                val instant = ZonedDateTime.of(date, time, zone).toInstant()
                result += ScheduledOccurrence(
                    id = "arena:${arena.id}:$index:${date}:$configured:${instant.toEpochMilli()}",
                    arenaId = arena.id,
                    instant = instant,
                    teamMode = scheduledTeamMode(arena, date, index, configured),
                )
            }
        }
    }

    private fun addLegacyOccurrences(
        date: LocalDate,
        zone: ZoneId,
        cfg: EnthusiaKothConfig,
        result: MutableList<ScheduledOccurrence>,
        candidates: Collection<ScheduleArena>,
    ) {
        val order = dailyOrder(date, candidates)
        if (order.isEmpty()) return
        cfg.schedule.times.forEachIndexed { index, configured ->
            val time = parseOrLog("legacy:$index", configured) ?: return@forEachIndexed
            val arena = order[index % order.size]
            val instant = ZonedDateTime.of(date, time, zone).toInstant()
            result += ScheduledOccurrence(
                id = "legacy:$index:${arena.id}:${date}:$configured:${instant.toEpochMilli()}",
                arenaId = arena.id,
                instant = instant,
                teamMode = scheduledTeamMode(arena, date, index, configured),
            )
        }
    }

    private fun addBlitzOccurrences(
        date: LocalDate,
        zone: ZoneId,
        cfg: EnthusiaKothConfig,
        result: MutableList<ScheduledOccurrence>,
        candidates: Collection<ScheduleArena>,
    ) {
        val blitz = cfg.schedule.blitz
        if (!blitz.enabled || date.dayOfWeek !in blitz.days) return
        blitz.startTimes.forEachIndexed { index, configured ->
            val time = parseOrLog("blitz:$index", configured) ?: return@forEachIndexed
            val order = BlitzRound.rotationBy(blitz, candidates, date, index, ScheduleArena::id)
            if (order.isEmpty()) return@forEachIndexed
            val first = ZonedDateTime.of(date, time, zone).toInstant()
            repeat(blitz.rounds) { offset ->
                val arena = order[offset % order.size]
                val instant = first.plusSeconds(offset * blitz.slotSeconds)
                val round = BlitzRound(date, index, time, offset + 1, blitz.rounds, arena.id)
                result += ScheduledOccurrence(
                    id = BlitzRound.id(round, instant.toEpochMilli()),
                    arenaId = arena.id,
                    instant = instant,
                    teamMode = scheduledTeamMode(arena, date, offset, "blitz:$configured"),
                )
            }
        }
    }

    /** The scheduled rounds of the blitz [round] belongs to, in order. */
    fun blitzRounds(round: BlitzRound): List<ScheduledOccurrence> =
        occurrencesForDate(round.date).filter { BlitzRound.parse(it.id)?.let { it.startIndex == round.startIndex } == true }

    /** The next blitz that has not finished: its rounds in order, or empty when none is scheduled within a week. */
    fun nextBlitz(): List<ScheduledOccurrence> {
        val now = clock.instant()
        val cfg = cfgLoader()
        if (!cfg.schedule.enabled || !cfg.schedule.blitz.enabled) return emptyList()
        val upcoming = occurrencesBetween(now.minusSeconds(cfg.schedule.blitz.slotSeconds), now.plus(Duration.ofDays(8)), cfg)
            .filter { BlitzRound.parse(it.id) != null && it.instant.plusSeconds(cfg.schedule.blitz.roundSeconds.toLong()).isAfter(now) }
            .minWithOrNull(compareBy<ScheduledOccurrence> { it.instant }.thenBy { it.id }) ?: return emptyList()
        return blitzRounds(BlitzRound.parse(upcoming.id)!!)
    }

    private fun scheduledTeamMode(arena: ScheduleArena, date: LocalDate, index: Int, configured: String): TeamMode {
        return scheduledMode(arena.id, arena.family, arena.ignoreFactions, date, index, configured)
    }

    private fun dailyOrder(date: LocalDate, available: Collection<ScheduleArena>): List<ScheduleArena> {
        val candidates = available.filter { it.schedule.isEmpty() }.sortedBy { it.id }
        if (candidates.isEmpty()) return emptyList()
        val shift = Math.floorMod(date.toEpochDay(), candidates.size.toLong()).toInt()
        return candidates.drop(shift) + candidates.take(shift)
    }

    private fun parseOrLog(key: String, value: String): LocalTime? {
        val parsed = parseScheduleTime(value)
        if (parsed == null && invalidLogged.add("$key=$value")) {
            logger("Ignoring invalid KOTH schedule time '$value' at $key; expected HH:mm")
        }
        return parsed
    }

    fun reload() {
        invalidLogged.clear()
    }

    fun reset() = reload()

    fun flush() = stateStore.flush()

    private fun formatDuration(totalSeconds: Long): String {
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
    }
}
