package net.badgersmc.ek.config

import net.badgersmc.ek.domain.TeamMode

/** Static-footprint objectives; these profiles never move the point or retune rewards. */
enum class BlitzRule(val team: TeamMode, val presence: Boolean, val label: String) {
    GUILD_CONTROL(TeamMode.GUILD, false, "Guild Control"),
    SOLO_HOLD(TeamMode.SOLO, false, "Solo Hold"),
    GUILD_PRESENCE(TeamMode.GUILD, true, "Guild Presence"),
    SOLO_PRESENCE(TeamMode.SOLO, true, "Solo Presence"),
}
