package net.badgersmc.ek.application

/** Keep the historical Crown identity while its dedicated quest and custody path are held. */
object LegacyCrownClaimPolicy {
    const val CHALLENGE_ID = "sovereign_crown"
    const val CLAIM_PREFIX = "challenge:$CHALLENGE_ID:"
    const val DISPLAY_NAME = "Crown of Sorrow"

    fun displayName(challengeId: String, fallback: () -> String): String =
        if (challengeId == CHALLENGE_ID) DISPLAY_NAME else fallback()

    fun isDeferredClaim(claim: ProgressionClaim): Boolean {
        val suffix = when (claim.kind) {
            "TAG" -> "tag"
            "LORE" -> "relic"
            else -> return false
        }
        // Preserve the historical hold even if the persisted owner component is not canonical.
        return claim.id.startsWith(CLAIM_PREFIX) && claim.id.endsWith(":$suffix")
    }
}
