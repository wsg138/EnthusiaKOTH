package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.CosmeticTrack
import net.badgersmc.ek.application.ProgressionPolicy
import net.badgersmc.ek.application.RewardProtectionConfig
import org.bukkit.Material

/** Player-facing read model. It cannot grant, change a selection or start an event. */
internal class KothRewardsGuide(
    private val policy: ProgressionPolicy,
    private val protection: RewardProtectionConfig,
    private val rotation: CosmeticTrack.Rotation,
    private val deliveryReady: Boolean,
) {
    private val active = policy.enabled && policy.cosmeticTrack
    private val share = policy.contributionPercent.toString().removeSuffix(".0")
    private val scoring = maxOf(120L, policy.minimumScoringSeconds)
    private val opposition = maxOf(120, policy.minimumOppositionSeconds, protection.minimumOppositionSeconds)

    // An absent schedule does not prove there cannot be an eligible player-started
    // match. Conversely, a loaded hill does not promise a scheduled opportunity.
    private fun availability(): String? = when {
        !protection.enabled -> "No protected matches are available."
        !rotation.automatic -> "Scheduled starts off."
        rotation.loaded == 0 -> "No eligible arena is active."
        rotation.scheduled == null -> "Next qualifying start unconfirmed."
        rotation.scheduled == 0 -> "No qualifying slots in the next 8 days."
        else -> null
    }

    fun status(): String = when {
        !active -> "Not earnable yet. Preview only."
        !deliveryReady -> "Set delivery is unavailable."
        else -> availability() ?: "Earn sets in qualifying public wins."
    }

    fun eligibility(): List<String> = buildList {
        if (!policy.enabled) {
            add("KOTH challenges are paused.")
            add("Regular match prizes are separate.")
            add("Previously earned rewards: /koth claims")
            return@buildList
        }
        add(if (availability() == null) "KOTH challenges are open." else "KOTH challenge rules")
        availability()?.let(::add)
        if (active && !deliveryReady) add("Set delivery is paused. Saved claims are kept.")
        if (net.badgersmc.ek.application.SummitRewards.active(policy)) {
            add("Solo and Guild wins count separately. One item roll per victory.")
            add("One qualifying guild contributor receives the shared roll at random.")
        }
        add("Win a protected public match. Allies count as one side.")
        val minimum = MenuStyle.duration(policy.minimumScoringSeconds)
        val opponent = MenuStyle.duration(maxOf(policy.minimumOppositionSeconds, protection.minimumOppositionSeconds).toLong())
        add("Score for ${minimum} or more and contribute at least ${share}% of your side's score.")
        if (policy.minimumOppositionSeconds > 0 || protection.requireOpposition) {
            add("Face independent opposition for at least $opponent.")
        }
        val account = buildList {
            if (protection.minimumAccountAgeDays > 0) add("${protection.minimumAccountAgeDays} days since first join")
            if (protection.minimumPlaytimeMinutes > 0) add("${MenuStyle.duration(protection.minimumPlaytimeMinutes * 60L)} played")
        }
        if (account.isNotEmpty()) add("Minimum: ${account.joinToString(" and ")}.")
        if (policy.minimumRosterAgeSeconds > 0) {
            add("Keep the same guild for at least ${MenuStyle.duration(policy.minimumRosterAgeSeconds)} before the match.")
        }
        add("Changing guilds during a match voids credit.")
        if (active && policy.cosmeticArenaScope == CosmeticTrack.ArenaScope.SHARED) {
            add("Wins on any eligible hill count together.")
        }
        add("Goals: /koth challenges   |   Redeem: /koth claims")
    }

    data class Card(
        val slot: Int, val material: Material, val name: String, val lore: List<String>, val earned: Boolean,
        val tagId: String, val effectIndex: Int?,
    )

    /** Each horizontal row contains a tag and exactly the three effects it unlocks. */
    fun cards(progress: Map<String, Int>, receipts: Map<String, Boolean>): List<Card> = buildList {
        CosmeticTrack.bundles.forEachIndexed { row, bundle ->
            val id = bundle.rule.id
            val rule = if (active) policy.releaseChallenges.single { it.id == id } else bundle.rule
            val receipt = receipts[id]
            val state = when {
                receipt == true && !deliveryReady -> "Claimed. Collection unavailable."
                receipt == true -> "Claimed. Choose your cosmetics."
                receipt == false && deliveryReady -> "Earned. Redeem in /koth claims."
                receipt == false -> "Earned. Delivery paused; claim saved."
                !active -> "Not earnable yet. Preview only."
                !deliveryReady -> "Not claimable yet. Delivery paused."
                !protection.enabled -> "Not earnable: no protected matches."
                else -> CosmeticTrack.availability(rule, rotation, true, false)
            }
            val rules = listOf(
                "Source: Public KOTH wins",
                "${count(rule.wins, "win")} | ${count(rule.opponents, "rival side")}",
                "${count(rule.days, "UTC day")} | ${MenuStyle.duration(rule.seconds)} scoring",
                when {
                    !active -> "Preview: eligible public arenas"
                    policy.cosmeticArenaScope == CosmeticTrack.ArenaScope.SHARED -> "Any eligible arena"
                    else -> "Distinct arenas: ${rule.arenas}"
                },
                "Per win: ${share}% share + ${scoring}s scoring",
                "Per win: ${opposition}s opposition",
            )
            val icons = placement.getValue(id)
            val items = listOf(
                bundle.title to "Tag + three cosmetics",
                bundle.finisher to "Kill animation",
                bundle.secondary to (if (id == "first_ascent") "Join message" else "Death effect"),
                bundle.message to (if (id == "first_ascent") "Leave message" else "Kill message"),
            )
            items.forEachIndexed { col, (name, kind) ->
                val lore = buildList {
                    add(if (col == 0) kind else "$kind: ${bundle.title}")
                    add(state)
                    addAll(rules)
                    if (active && receipt == null) add("Progress: ${progress[id]?.coerceIn(0, 99) ?: 0}%")
                    add("Claim the tag: /koth claims")
                    add(when {
                        col > 0 -> "Click to preview"
                        receipt != null -> "Click to view your rewards"
                        else -> "Click to view the rules"
                    })
                }
                add(Card(19 + row * 9 + col * 2, icons[col], name, lore, receipt != null,
                    bundle.rule.tag, (col - 1).takeIf { col > 0 }))
            }
        }
    }

    private fun count(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"

    private companion object {
        val placement = mapOf(
            "first_ascent" to listOf(Material.IRON_HELMET, Material.SNOWBALL, Material.GOAT_HORN, Material.PACKED_ICE),
            "contender" to listOf(Material.GOLDEN_HELMET, Material.FIRE_CHARGE, Material.CAMPFIRE, Material.ORANGE_BANNER),
            "veteran" to listOf(Material.NETHERITE_HELMET, Material.BLACK_BANNER, Material.GLOW_BERRIES, Material.BLUE_ICE),
        )
    }
}
