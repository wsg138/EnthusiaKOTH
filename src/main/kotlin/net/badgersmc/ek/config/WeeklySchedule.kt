package net.badgersmc.ek.config

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import net.badgersmc.ek.domain.TeamMode

/** Opt-in exclusive calendar. A disabled calendar does not modify any legacy occurrence IDs. */
data class WeeklySchedule(
    val normalFrom: Instant,
    val blitzFrom: Instant,
    val times: List<LocalTime>,
    val normalArenas: List<String>,
    val allowMoving: Boolean = false,
    /** Null keeps the old per-round team selection and cannot award a series title. */
    val pioneerMode: TeamMode? = null,
    val normalModeSeed: Long? = null,
    val blitzRotationFrom: LocalDate? = null,
    val blitzRotation: Map<DayOfWeek, List<BlitzRule>> = emptyMap(),
) {
    fun blitzPlan(date: LocalDate): List<BlitzRule>? =
        blitzRotationFrom?.takeIf { date >= it }?.let { blitzRotation[date.dayOfWeek] }
    fun permits(id: String, family: String) = allowMoving ||
        (!id.trim().equals("moving", true) && !family.trim().equals("moving", true))
}
