package net.badgersmc.ek.di

/**
 * Launch has no Crown exchange. This is intentionally a source gate, not a configuration key.
 * No provider, persistence, queue hook or consent path may be wired before a separate release.
 */
internal object CrownRelease {
    private const val APPROVED = false

    fun requested(quest: Boolean, recovery: Boolean): Boolean = APPROVED && (quest || recovery)
}
