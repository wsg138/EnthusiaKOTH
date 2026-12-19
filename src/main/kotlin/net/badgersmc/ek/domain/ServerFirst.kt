package net.badgersmc.ek.domain

import java.time.Instant
import java.util.UUID

/** Recognition only. A player and their guild hold distinct lifetime slots, never an equip permission. */
data class ServerFirst(
    val eventId: UUID,
    val winner: TeamId,
    val arenaId: String,
    val wonAt: Instant,
    val nameAtWin: String?,
) {
    val title: String get() = if (winner.mode == TeamMode.GUILD) "First Standard" else "First Victor"

    /** Renames follow the original UUID. A removed guild retains its historical name, not its successor's. */
    fun displayName(current: String?): String =
        clean(winner, current) ?: clean(winner, nameAtWin)
        ?: if (winner.mode == TeamMode.GUILD) "Unknown guild" else "Unknown player"

    companion object {
        fun candidate(event: KothEvent, winner: TeamId, at: Instant, name: () -> String?): ServerFirst? {
            if (event.state != EventState.COMPLETED || event.isPrivateTest || event.source == EventKind.PRIVATE_TEST ||
                event.teamMode != winner.mode || event.arena.id.isBlank() || winner.id == UUID(0, 0)) return null
            return ServerFirst(event.id, winner, event.arena.id, at, clean(winner, runCatching(name).getOrNull()))
        }

        private fun clean(winner: TeamId, raw: String?): String? {
            val value = raw?.let(ArenaName::plain)?.trim()?.takeIf { it.isNotBlank() } ?: return null
            if (value.equals(winner.id.toString().take(8), true) || value.equals(winner.id.toString(), true)) return null
            return if (winner.mode == TeamMode.SOLO) value.takeIf { it.matches(Regex("[.]?[a-zA-Z0-9_]{1,16}")) }
            else runCatching { ArenaName.parse(value) }.getOrNull()
        }
    }
}
