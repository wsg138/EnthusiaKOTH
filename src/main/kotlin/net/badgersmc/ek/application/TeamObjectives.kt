package net.badgersmc.ek.application

import net.badgersmc.ek.domain.*
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor.*
import java.math.BigDecimal

/** Keep the arena identity, region, payout profile and scheduled mode. */
internal object TeamObjectives {
    private val hudPlain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
    // Two local dates per setting so alternating Solo/Guild days see both rules.
    // Anchor to the scheduled date, including delayed starts and replay after a crash.
    fun regularAllies(arena: KothArena, mode: TeamMode, date: java.time.LocalDate): KothArena {
        if (mode != TeamMode.GUILD || arena.ignoreFactions) return arena
        return arena.copy(alliesHelp = Math.floorMod(date.toEpochDay(), 4L) >= 2L)
    }

    fun route(base: KothArena, mode: TeamMode, enabled: Boolean): KothArena {
        if (!enabled || base.family.lowercase() !in setOf("capture","conquest")) return base
        val guild = mode == TeamMode.GUILD && !base.ignoreFactions
        return base.copy(
            family = if (guild) "conquest" else "capture",
            rewardFamily = base.rewardFamily ?: if (base.keepInventory) "keep-inventory" else base.family,
            teamObjective = true,
            leaveBehavior = if (guild) base.leaveBehavior else CaptureLeaveBehavior.DECAY,
            decayPerSecond = base.decayPerSecond.takeIf { it.isFinite() && it > 0 } ?: 1.0,
            contestWhenMultipleCappers = true,
        )
    }

    /** Process every absent scorer once per one-second objective tick, even after a takeover. */
    fun decayAbsent(event: KothEvent, occupants: List<TeamId>) {
        val rate = BigDecimal.valueOf(event.arena.decayPerSecond)
        event.scores.forEach { (team, score) ->
            if (team !in occupants) {
                val remaining = BigDecimal.valueOf(score).subtract(rate)
                if (remaining.signum() <= 0) event.scores.remove(team)
                else event.setScore(team, remaining.toDouble())
            }
        }
    }

    fun incompleteHold(event: KothEvent) = event.arena.teamObjective && !event.guildScoring &&
        event.blitzRule != net.badgersmc.ek.config.BlitzRule.SOLO_HOLD &&
        (event.currentController?.let { event.scores[it] } ?: 0.0) < event.arena.captureSeconds

    fun score(event: KothEvent, sides: List<TeamId>, count: Int) {
        val holder = sides.singleOrNull()
        event.currentController = holder
        if (holder == null) return
        val rate = event.arena.captureSpeedBonuses[count] ?: 1.0
        // Equal totals reached via different rates must still trigger a tie.
        val old = BigDecimal.valueOf(event.scores[holder] ?: 0.0)
        event.setScore(holder, old.add(BigDecimal.valueOf(rate)).toDouble())
    }

    fun points(value: Double) = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    fun label(event: KothEvent) = Component.text(event.scoringLabel, if (event.guildScoring) GOLD else AQUA)

    fun rules(event: KothEvent): Component {
        val detail = if (event.guildScoring)
            (if (event.arena.alliesHelp) "Allies can help the controlling guild. "
             else "Score while your guild controls the hill alone. ") + "Contests freeze points. Highest score wins."
        else (if (event.blitzRule == net.badgersmc.ek.config.BlitzRule.SOLO_HOLD)
            "Highest hold at the buzzer wins. Contests pause progress. "
        else "Control the hill for ${event.arena.captureSeconds}s to win. Contests pause progress. ") +
            "Lose " + points(event.arena.decayPerSecond) + "s per second off the hill."
        return label(event).append(Component.text(" • " + detail, WHITE))
    }

    fun bar(event: KothEvent, clock: String, contested: Boolean, name: (TeamId) -> String): Component {
        val detail = if (event.guildScoring) {
            event.standings().take(2).joinToString("  ") { (team, _) ->
                hudPlain.serialize(PresenceHud.guildHudLabel(name(team))) + " " + points(event.scores.getValue(team))
            }.ifEmpty { "Hill open" }
        } else {
            event.currentController?.let {
                val score = points(event.scores[it] ?: 0.0)
                name(it) + " " + if (event.blitzRule == net.badgersmc.ek.config.BlitzRule.SOLO_HOLD) "${score}s held"
                    else "$score/${event.arena.captureSeconds}s"
            } ?: if (contested) "No holder" else "Hill open"
        }
        val title = label(event).append(Component.text(" • " + clock + " • " + detail, WHITE))
        if (!contested) return title
        val paused = !event.guildScoring && event.currentController != null
        return title.append(Component.text(if (paused) " • Contested • Paused" else " • Contested", RED))
    }

    fun action(event: KothEvent, side: TeamId?, contested: Boolean, clock: String): Component {
        val detail = when {
            event.guildScoring && side == null -> "Join a guild to score"
            event.guildScoring -> points(side?.let { event.scores[it] } ?: 0.0) + " pts • " +
                (if (contested) "Contested • scoring paused" else "Scoring")
            contested && (side == null || side !in event.scores) -> "Contested"
            else -> points(side?.let { event.scores[it] } ?: 0.0) + " / " + event.arena.captureSeconds +
                "s held" + if (contested) " • Paused" else ""
        }
        return label(event).append(Component.text(" • " + detail + " • " + clock, if (contested) RED else WHITE))
    }
}
