package net.badgersmc.ek.infrastructure.i18n

import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.application.BlitzPioneer
import net.badgersmc.ek.domain.TeamMode
import net.badgersmc.ek.infrastructure.bukkit.MenuStyle
import net.badgersmc.ek.infrastructure.bukkit.TextWidth
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.HoverEvent
import java.time.ZoneId

/** Literal components keep names out of markup and remain readable with older installed language files. */
internal fun ServerFirst.serverFirstAnnouncement(arena: String): Component {
    val kind = if (winner.mode == TeamMode.GUILD) "guild" else "solo player"
    return MenuStyle.hint("SERVER FIRST  |  ")
        .append(MenuStyle.text(displayName(null)))
        .append(MenuStyle.text(" is the first $kind to win a KOTH!  "))
        .append(MenuStyle.hint(title))
        .append(MenuStyle.text("  |  ")).append(arena.arenaComponent())
}

internal fun ServerFirst.serverFirstLine(current: String?, zone: ZoneId): Component {
    val slot = if (winner.mode == TeamMode.GUILD) "guild" else "solo"
    return honorLine(current, title, "First $slot KOTH win on the server", wonAt.atZone(zone).toLocalDate().toString())
}

internal fun BlitzPioneer.pioneerAnnouncement(): Component {
    val decision = if (tieBroken) " | latest win among tied leaders" else ""
    return MenuStyle.hint("BLITZ PIONEER  |  ").append(MenuStyle.text(champion.displayName(null)))
        .append(MenuStyle.text(" wins the first fully ranked Blitz series!  $wins/$rounds rounds$decision"))
}

internal fun BlitzPioneer.pioneerLine(current: String?, zone: ZoneId): Component {
    val decision = if (tieBroken) " (latest tied leader win)" else ""
    return champion.honorLine(current, "Blitz Pioneer", "First full Blitz series | $wins/$rounds rounds$decision",
        completedAt.atZone(zone).toLocalDate().toString())
}

private fun ServerFirst.honorLine(current: String?, title: String, description: String, date: String): Component {
    val full = displayName(current)
    val label = title + "  |  "
    val limit = 232 - TextWidth.of(label)
    var name = full
    if (TextWidth.of(full) > limit) {
        val clipped = StringBuilder()
        for (cluster in Regex("\\X").findAll(full)) {
            if (TextWidth.of(clipped.toString() + cluster.value + "...") > limit) break
            clipped.append(cluster.value)
        }
        name = clipped.toString() + "..."
    }
    val detail = "$description\n$full  |  $date"
    return MenuStyle.hint(label).append(MenuStyle.text(name)).hoverEvent(HoverEvent.showText(MenuStyle.text(detail)))
}
