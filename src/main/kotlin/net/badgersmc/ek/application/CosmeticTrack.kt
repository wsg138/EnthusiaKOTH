package net.badgersmc.ek.application

/** A strictly tag-only companion to the ordinary payout journal, not a second economy. */
object CosmeticTrack {
    // Keep the same unique challenge ID but distinguish new bundles from legacy same-name TAG grants.
    const val CLAIM_KIND = "KOTH_TAG"

    data class Bundle(
        val rule: ChallengeRule,
        val title: String,
        val finisher: String,
        val secondary: String,
        val message: String,
    ) {
        val secondaryType get() = if (rule.id == "first_ascent") "Join" else "Death"
        val messageType get() = if (rule.id == "first_ascent") "Leave" else "Kill message"
    }
    val bundles = listOf(
        Bundle(ChallengeRule("first_ascent", 1, 1, 1, 1, 120, "koth_first_ascent"),
            "First Ascent", "Rimefall", "Summit Call", "Frostline Farewell"),
        Bundle(ChallengeRule("contender", 5, 3, 2, 3, 1800, "koth_contender"),
            "Contender", "Ember Sigil", "Emberwake", "Standard Breaker"),
        Bundle(ChallengeRule("veteran", 25, 10, 3, 14, 10800, "koth_veteran"),
            "Warzone Veteran", "Black Banner", "Last Light", "Beneath the Ice"),
    )
    enum class ArenaScope { DISTINCT, SHARED }
    private val rules = bundles.map { it.rule }
    // Only the hill count changes. Both profiles retain the same win, scoring,
    // opposition, diversity, day, protection and one-time claim requirements.
    private val shared = rules.map { it.copy(arenas = 1) }

    private fun requirements(scope: ArenaScope) = when (scope) {
        ArenaScope.DISTINCT -> rules
        ArenaScope.SHARED -> shared
    }

    fun optIn(base: ProgressionPolicy, scope: ArenaScope = ArenaScope.DISTINCT): ProgressionPolicy {
        require(!base.enabled) { "Use cosmetic-track OR full progression, not both" }
        // Never discard custom challenges or silently reduce a server's configured requirements.
        require(base.releaseChallenges.all { saved ->
            rules.any { it == saved || it.copy(tag = "") == saved }
        }) { "Custom challenge conflicts with the KOTH cosmetic track" }
        return base.copy(enabled = true, cosmeticTrack = true, cosmeticArenaScope = scope,
            challenges = requirements(scope) + base.challenges.filter { it.id == LegacyCrownClaimPolicy.CHALLENGE_ID })
            .also { it.validate() }
    }

    internal fun validate(policy: ProgressionPolicy) {
        require(policy.enabled && policy.poolCents == 0L && policy.packageUnits == 0 &&
            policy.packages.isEmpty() && policy.guildXpCommand.isBlank() && policy.releaseChallenges == requirements(policy.cosmeticArenaScope) + (if (SummitRewards.active(policy)) SummitRewards.extra else emptyList())) {
            "Cosmetic track must contain only the approved milestone definitions"
        }
        require(policy.minimumScoringSeconds >= 120 && policy.minimumOppositionSeconds >= 120) {
            "Cosmetic track requires at least 120s of individual scoring and independent opposition"
        }
    }

    fun describes(tag: String): Bundle? = bundles.firstOrNull { it.rule.tag == tag }

    fun describes(claim: ProgressionClaim): Bundle? =
        if (claim.kind != CLAIM_KIND) null else describes(claim.value)?.takeIf {
            claim.id == "challenge:${it.rule.id}:${claim.player}:tag"
        }

    data class Rotation(val loaded: Int, val scheduled: Int?, val dynamic: Boolean, val automatic: Boolean = true)

    /** Aliases of one physical point do not make another hill attainable. */
    fun <T : Any> rotation(centers: Map<String, T>, scheduled: Set<String>?, dynamic: Boolean, automatic: Boolean = true) =
        Rotation(centers.values.distinct().size, scheduled?.mapNotNull(centers::get)?.distinct()?.size, dynamic, automatic)

    fun availability(rule: ChallengeRule, rotation: Rotation, protected: Boolean, earned: Boolean): String = when {
        earned -> "Earned. Check your KOTH rewards."
        !protected -> "Unavailable: protected matches are off."
        !rotation.automatic -> "Scheduled starts off." + if (rotation.dynamic) " Other starts unconfirmed." else ""
        rotation.loaded == 0 -> "No eligible arena is active."
        rotation.loaded < rule.arenas -> "Needs ${rule.arenas} active arenas. Currently: ${rotation.loaded}."
        rotation.scheduled == null -> "Public rotation unavailable. Check upcoming starts."
        rotation.scheduled == 0 -> "No qualifying slots in the next 8 days." +
            if (rotation.dynamic) " Other starts unconfirmed." else ""
        rotation.scheduled < rule.arenas -> "Needs ${rule.arenas}. Scheduled in 8 days: ${rotation.scheduled}." +
            if (rotation.dynamic) " Other starts unconfirmed." else " Not in rotation."
        else -> "Win qualifying matches to earn this set."
    }
}
