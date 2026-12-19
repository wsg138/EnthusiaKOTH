package net.badgersmc.ek.infrastructure.bukkit

import io.github.badgersmc.advancements.pilot.ProjectionService.Node
import net.badgersmc.ek.application.ChallengeRule
import net.badgersmc.ek.application.CosmeticTrack
import net.badgersmc.ek.application.ProgressionPolicy
import net.badgersmc.ek.infrastructure.persistence.KothHonors
import org.bukkit.Material
import java.util.UUID

/**
 * Display only. One row of independent honors and one row of earnable milestones.
 * Effects are rewards of a single claim, not separately earnable challenges.
 * Coordinates are relative to the existing Guild Mastery spine, never a new root.
 */
internal class KothRewardTree(
    policy: ProgressionPolicy,
    firsts: Boolean,
    pioneer: Boolean,
    private val honors: KothHonors,
    history: Boolean,
    contributorPercent: Double = 10.0,
) {
    private val rules = if (policy.enabled && !policy.cosmeticTrack) policy.releaseChallenges else emptyList()
    private val active = policy.enabled && policy.cosmeticTrack
    val collection = active || history
    private val tiers = CosmeticTrack.bundles
    private val showStandard = firsts || honors.firstStandard != null
    private val showVictor = firsts || honors.firstVictor != null
    private val showPioneer = pioneer || honors.blitzPioneer != null

    // Historical grants may coexist with a different custom challenge using the same ID.
    private fun milestone(id: String) = if (rules.any { it.id == id }) "archive/$id" else id

    val nodes = buildList {
        var column = 1f
        fun honor(id: String, title: String, icon: Material, vararg lines: String) {
            add(Node(id, null, title, listOf("KOTH server first") + lines, icon, "CHALLENGE", column, 0f))
            column += 1f
        }
        if (showStandard) honor(STANDARD, "First Standard", Material.RED_BANNER,
            "Score for the first guild", "to win a ranked KOTH.", "Share: ${contributorPercent.toString().removeSuffix(".0")}% minimum.")
        if (showVictor) honor(VICTOR, "First Victor", Material.GOLDEN_SWORD,
            "Be the first to win", "a ranked solo KOTH.")
        if (showPioneer) honor(PIONEER, "Blitz Pioneer", Material.CLOCK,
            "Win the first full", "ranked Blitz series.", "Guild credit requires", "scoring in a round", "your guild wins.", "Share: ${contributorPercent.toString().removeSuffix(".0")}% minimum.")

        var y = if (isEmpty()) 0f else ROW_STEP
        tiers.forEachIndexed { index, bundle ->
            val id = bundle.rule.id
            val rule = if (active) policy.releaseChallenges.single { it.id == id } else bundle.rule
            val info = if (active) bundleRequirements(policy, rule)
                else listOf("New unlocks paused.")
            add(Node(milestone(id), null, bundle.title, info + listOf(
                "Earn: tag + 3 cosmetics", bundle.finisher, bundle.secondary, bundle.message, "Claim: /koth claims",
            ), helmets.getValue(id), if (id == "veteran") "CHALLENGE" else "GOAL", index + 1f, y))
        }
        if (tiers.isNotEmpty()) y += ROW_STEP
        // Preserve custom challenges and their saved keys. The unreleased Crown is not
        // in releaseChallenges and neither tag claims nor queue acks are issuance proof.
        rules.forEachIndexed { index, rule ->
            add(Node(rule.id, if (index % 5 == 0) null else rules[index - 1].id,
                rule.id.replace('_', ' '), requirements(rule) +
                    if (rule.exclusive) "Relic: one recipient ever" else "Rewards owned by KOTH",
                if (rule.id.endsWith("crown")) Material.NETHERITE_HELMET else Material.NETHERITE_SWORD,
                if (rule.exclusive) "CHALLENGE" else "GOAL", 1f + index % 5, y + (index / 5) * ROW_STEP))
        }
    }

    /** Missing proof never becomes 100%. Send explicit zeros to correct stale client state. */
    fun values(player: UUID, progress: Map<String, Int>, receipts: Map<String, Boolean>) = buildMap {
        if (showStandard) put(STANDARD, complete(player in honors.firstStandard.orEmpty()))
        if (showVictor) put(VICTOR, complete(player == honors.firstVictor))
        if (showPioneer) put(PIONEER, complete(player in honors.blitzPioneer.orEmpty()))
        for ((rule) in tiers) {
            val id = rule.id
            val receipt = receipts[id]
            val partial = if (active) (progress[id] ?: 0).coerceIn(0, 99) * 10 else 0
            put(milestone(id), if (receipt != null) 1000 else partial)
        }
        for (rule in rules) put(rule.id, (progress[rule.id] ?: 0).coerceIn(0, 100) * 10)
    }

    private fun complete(value: Boolean) = if (value) 1000 else 0

    private fun bundleRequirements(policy: ProgressionPolicy, rule: ChallengeRule) = listOf(
        "KOTH public wins only",
        "${count(rule.wins, "win")} | ${count(rule.opponents, "rival side")}",
        "${count(rule.days, "UTC day")} | ${duration(rule.seconds)} scoring",
        if (policy.cosmeticArenaScope == CosmeticTrack.ArenaScope.SHARED) "Any eligible arena"
        else "Distinct arenas: ${rule.arenas}",
        "Each win: ${policy.contributionPercent.toString().removeSuffix(".0")}% share",
        "${policy.minimumScoringSeconds}s scoring minimum",
        "${policy.minimumOppositionSeconds}s opposition min.",
    )

    private fun count(n: Int, unit: String) = "$n $unit" + if (n == 1) "" else "s"

    private fun requirements(rule: ChallengeRule) = listOf(
        "Protected wins: ${rule.wins}",
        "Opposing sides: ${rule.opponents}",
        "Arenas: ${rule.arenas} | UTC days: ${rule.days}",
        "Scoring time: ${duration(rule.seconds)}",
    )

    private fun duration(seconds: Long) = when {
        seconds > 0 && seconds % 3600L == 0L -> "${seconds / 3600}h"
        seconds > 0 && seconds % 60L == 0L -> "${seconds / 60}m"
        else -> "${seconds}s"
    }

    private companion object {
        const val ROW_STEP = 1.5f
        const val STANDARD = "honors/first_standard"
        const val VICTOR = "honors/first_victor"
        const val PIONEER = "honors/blitz_pioneer"

        val helmets = mapOf("first_ascent" to Material.IRON_HELMET, "contender" to Material.GOLDEN_HELMET,
            "veteran" to Material.NETHERITE_HELMET)
    }
}
