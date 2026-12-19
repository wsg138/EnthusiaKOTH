package net.badgersmc.ek.application

import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.EventKind
import net.badgersmc.ek.domain.EventState
import net.badgersmc.ek.domain.KothEvent
import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.domain.TeamMode
import net.badgersmc.ek.infrastructure.persistence.ScheduleClaimStatus
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/** A series ends at the last round, even when the overall winner's last win was much earlier. */
internal data class BlitzPioneer(
    val champion: ServerFirst,
    val finalEvent: UUID,
    val completedAt: Instant,
    val wins: Int,
    val rounds: Int,
    val tieBroken: Boolean,
) {
    companion object {
        /** Input is in verified round order, never SQL insertion order or wall-clock callback order. */
        fun decide(results: List<ServerFirst>): BlitzPioneer {
            require(results.size in 2..48 && results.map { it.eventId }.toSet().size == results.size)
            require(results.all { it.winner.mode == results.first().winner.mode && it.winner.id != UUID(0, 0) })
            val counts = results.groupingBy { it.winner }.eachCount()
            val most = counts.values.max()
            val leader = results.last { counts.getValue(it.winner) == most }
            return BlitzPioneer(leader, results.last().eventId, results.last().wonAt, most, results.size,
                counts.values.count { it == most } > 1)
        }
    }
}

/** The start instant identifies the series. The plan commits to *all* locations, not just this round's. */
internal class OfficialBlitzRound private constructor(
    val launch: Instant,
    val seriesStart: Instant,
    val number: Int,
    val total: Int,
    val slot: ScheduledOccurrence,
    val plan: String,
    val eventId: UUID,
    val started: Instant,
    val ends: Instant,
) {
    companion object {
        fun from(cfg: EnthusiaKothConfig, event: KothEvent, claim: ScheduleClaimStatus?): OfficialBlitzRound? {
            val weekly = cfg.schedule.weekly ?: return null
            val mode = weekly.pioneerMode ?: return null
            val blitz = cfg.schedule.blitz
            val protection = cfg.rewardProtection
            if (event.source != EventKind.SCHEDULED || event.state != EventState.ACTIVE || event.isPrivateTest ||
                event.teamMode != mode || claim != ScheduleClaimStatus.COMMITTED || !cfg.matchResolution ||
                !protection.enabled || !protection.requireOpposition || protection.minimumOppositionSeconds <= 0 ||
                event.occurrenceId?.startsWith("weekly:blitz:") != true || event.id == UUID(0, 0)) return null
            val round = BlitzRound.parse(event.occurrenceId) ?: return null
            if (round.rounds != blitz.rounds || round.rounds !in 2..48 || round.arenaId != event.arena.id) return null
            val plan = WeeklyCalendar.occurrences(cfg, round.date).filter {
                BlitzRound.parse(it.id)?.startIndex == round.startIndex
            }
            if (plan.size != round.rounds || plan.any { it.teamMode != mode }) return null
            for (entry in plan) {
                val a = cfg.arenas[entry.arenaId] ?: return null
                if (a.family.lowercase() !in setOf("score", "capture", "conquest", "moving") ||
                    (mode == TeamMode.SOLO && a.family.equals("conquest", true)) ||
                    (mode == TeamMode.GUILD && a.ignoreFactions)) return null
            }
            // Mixed modes and mixed objectives are exhibition series, never a first-title race.
            val declared = weekly.blitzPlan(round.date)
            val uniform = declared?.distinct()?.singleOrNull()
            if (declared != null && uniform?.team != mode) return null
            val slot = plan[round.round - 1]
            val arena = cfg.arenas.getValue(slot.arenaId)
            val expectedFamily = if (uniform != null) {
                if (event.blitzRule != uniform || event.presenceScoring != uniform.presence) return null
                val expected = BlitzRound.objective(BlitzRound.apply(event.arena, blitz), uniform)
                if (event.arena.teamObjective != expected.teamObjective || event.arena.alliesHelp) return null
                if (uniform.presence) arena.family else if (mode == TeamMode.GUILD) "conquest" else "capture"
            } else if (cfg.teamObjectives && arena.family.lowercase() in setOf("capture","conquest"))
                if (mode == TeamMode.GUILD) "conquest" else "capture"
            else arena.family
            if (slot.id != event.occurrenceId || slot.arenaId != event.arena.id ||
                !expectedFamily.equals(event.arena.family, true) || arena.ignoreFactions != event.arena.ignoreFactions ||
                !WeeklyCalendar.admits(cfg, slot, event.startsAt) || event.liveAt < event.startsAt ||
                event.liveAt >= event.endsAt || event.endsAt != slot.instant.plusSeconds(blitz.roundSeconds.toLong())
            ) return null
            // A reload cannot combine different rosters, rules, physical centers or lengths into a single result.
            val text = buildString {
                appendLine("v1/$mode/${cfg.schedule.zone}/${blitz.roundSeconds}/${blitz.captureSeconds}/${blitz.breakSeconds}")
                if (cfg.teamObjectives) appendLine("team-objectives-v1")
                if (uniform != null) appendLine("explicit-blitz-rule-v1/$uniform")
                appendLine(protection)
                appendLine(cfg.fairness)
                for (entry in plan) {
                    val a = cfg.arenas.getValue(entry.arenaId)
                    appendLine("${entry.id}/${a.family}/${a.world}/${a.center}/${a.radius}/${a.captureShape}/${a.alliesHelp}/${a.ignoreFactions}")
                    // A wall or rule change between rounds must not count as the same contest.
                    appendLine("${a.captureFootprint}/${a.leaveBehavior}/${a.decayPerSecond}/${a.contestWhenMultipleCappers}")
                    appendLine("${a.movingSquareSize}/${a.movingSpeedBlocksPerSecond}/${a.captureSpeedBonuses.toSortedMap()}")
                }
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            return OfficialBlitzRound(weekly.blitzFrom, plan.first().instant, round.round, round.rounds,
                slot, hash, event.id, event.startsAt, event.endsAt)
        }
    }
}
