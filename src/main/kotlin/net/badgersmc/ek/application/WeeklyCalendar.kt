package net.badgersmc.ek.application

import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.config.ScheduleConfig
import net.badgersmc.ek.domain.TeamMode
import java.time.Instant
import java.time.LocalDate

/**
 * One local slot has one owner. Both preview and execution use this projection, including when a
 * configured arena's world has not loaded. A missing roster entry leaves a hole; it never silently
 * substitutes an unrelated arena or re-enables the legacy daily schedule.
 */
internal object WeeklyCalendar {
    private const val PREFIX = "weekly:"

    fun occurrences(cfg: EnthusiaKothConfig, date: LocalDate): List<ScheduledOccurrence> {
        val schedule = cfg.schedule
        val weekly = schedule.weekly ?: return emptyList()
        if (!schedule.enabled) return emptyList()
        val zone = schedule.zone
        val blitz = schedule.blitz
        return buildList {
            weekly.times.forEachIndexed { index, time ->
                val wall = date.atTime(time)
                // A missing spring hour has no slot. A repeated autumn hour has one, at its first offset.
                val offset = zone.rules.getValidOffsets(wall).firstOrNull() ?: return@forEachIndexed
                val start = wall.toInstant(offset)
                if (start < weekly.normalFrom) return@forEachIndexed
                val series = isBlitz(schedule, start)
                val ids = if (series) blitz.arenas else weekly.normalArenas
                if (ids.isEmpty() || (series && !blitz.enabled)) return@forEachIndexed
                val rounds = if (series) blitz.rounds else 1
                if (series) {
                    val next = weekly.times.getOrNull(index + 1)?.let { date.atTime(it).atZone(zone) }
                        ?: date.plusDays(1).atStartOfDay(zone)
                    if (start.plusSeconds(rounds * blitz.slotSeconds) > next.toInstant()) return@forEachIndexed
                }
                val shift = date.toEpochDay() * (if (series) 7 else 1) + index
                repeat(rounds) { round ->
                    val id = ids[Math.floorMod(shift + round, ids.size.toLong()).toInt()]
                    val arena = cfg.arenas[id] ?: return@repeat
                    if (!arena.enabled || !weekly.permits(id, arena.family)) return@repeat
                    val instant = if (series) start.plusSeconds(round * blitz.slotSeconds) else start
                    val key = if (series) {
                        val info = BlitzRound(date, index, time, round + 1, rounds, id)
                        PREFIX + BlitzRound.id(info, instant.toEpochMilli())
                    } else PREFIX + instant.toEpochMilli()
                    val team = when {
                        series -> weekly.blitzPlan(date)?.getOrNull(round)?.team ?: weekly.pioneerMode ?: scheduledMode(id, arena.family, arena.ignoreFactions, date, round, "blitz:$time")
                        weekly.normalModeSeed != null && !arena.ignoreFactions -> regularMode(schedule, date, index, weekly.normalModeSeed)
                        cfg.teamObjectives && !arena.ignoreFactions && arena.family.lowercase() in setOf("capture","conquest") ->
                            if ((date.toEpochDay() * weekly.times.size + index) % 2L == 0L) TeamMode.SOLO else TeamMode.GUILD
                        else -> scheduledMode(id, arena.family, arena.ignoreFactions, date, index, time.toString())
                    }
                    add(ScheduledOccurrence(key, id, instant, team))
                }
            }
        }
    }

    /** Replay only the necessary regular slots. No state depends on preview order or uptime. */
    private fun regularMode(schedule: ScheduleConfig, date: LocalDate, index: Int, seed: Long): TeamMode {
        val weekly = checkNotNull(schedule.weekly)
        val draws = mutableListOf<Boolean>()
        var day = date
        var slot = index
        while (true) {
            val wall = day.atTime(weekly.times[slot])
            if (--slot < 0) {
                slot = weekly.times.lastIndex
                day = day.minusDays(1)
            }
            val offset = schedule.zone.rules.getValidOffsets(wall).firstOrNull() ?: continue
            val instant = wall.toInstant(offset)
            if (instant < weekly.normalFrom) break
            if (isBlitz(schedule, instant)) continue
            val draw = java.util.SplittableRandom(seed xor instant.epochSecond).nextBoolean()
            draws.add(draw)
            // Chronological X X Y X always ends in a single X, whatever preceded it.
            // Stop here instead of replaying years of history for every preview.
            val i = draws.lastIndex
            if (i >= 3 && draw == draws[i-1] && draw != draws[i-2] && draw == draws[i-3]) break
        }
        var last = false
        var streak = 0
        for (draw in draws.asReversed()) {
            val solo = if (streak == 2) !last else draw
            streak = if (solo == last) streak + 1 else 1
            last = solo
        }
        return if (last) TeamMode.SOLO else TeamMode.GUILD
    }

    private fun isBlitz(schedule: ScheduleConfig, instant: Instant): Boolean =
        instant >= checkNotNull(schedule.weekly).blitzFrom &&
            instant.atZone(schedule.zone).dayOfWeek in schedule.blitz.days

    /** Recovered pending claims, late worlds, READY rows and crash-recovered ACTIVATING rows use the same fence. */
    fun admits(cfg: EnthusiaKothConfig, occurrence: ScheduledOccurrence, now: Instant): Boolean {
        val schedule = cfg.schedule
        if (schedule.weekly == null) return !occurrence.id.startsWith(PREFIX)
        val preexisting = occurrence.instant < schedule.weekly.blitzFrom &&
            (occurrence.id.startsWith("arena:") || occurrence.id.startsWith("legacy:"))
        if (!schedule.enabled || (!occurrence.id.startsWith(PREFIX) && !preexisting) || occurrence.instant > now ||
            occurrence.instant < now.minus(ScheduleService.MAX_CATCH_UP)) return false
        val blitz = BlitzRound.parse(occurrence.id) != null
        if (blitz != isBlitz(schedule, now)) return false
        if (blitz && now >= occurrence.instant.plusSeconds(schedule.blitz.roundSeconds.toLong())) return false
        val planned = occurrences(cfg, occurrence.instant.atZone(schedule.zone).toLocalDate())
        return planned.any { it == occurrence || (preexisting && it.copy(id = occurrence.id) == occurrence) }
    }
}

internal fun scheduledMode(
    arenaId: String, family: String, ignoreFactions: Boolean, date: LocalDate, index: Int, configured: String,
): TeamMode {
    if (ignoreFactions) return TeamMode.SOLO
    if (family.equals("conquest", ignoreCase = true)) return TeamMode.GUILD
    val stableKey = "${date.toEpochDay()}:$arenaId:$index:$configured"
    return if (Math.floorMod(stableKey.hashCode(), 2) == 0) TeamMode.SOLO else TeamMode.GUILD
}
