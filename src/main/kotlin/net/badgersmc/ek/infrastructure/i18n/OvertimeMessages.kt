package net.badgersmc.ek.infrastructure.i18n

import net.badgersmc.ek.application.PresenceHud
import net.badgersmc.ek.domain.ConquestOvertime
import net.badgersmc.ek.domain.FinishReason
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.title.Title
import org.bukkit.configuration.file.YamlConfiguration
import java.time.Duration
import java.util.Locale

/** Nexus does not append new keys to a saved language file. Fall back without rewriting that file. */
internal class OvertimeMessages(private val lang: LangService) {
    companion object {
        private val bundled by lazy {
            checkNotNull(OvertimeMessages::class.java.getResourceAsStream("/lang/en_US.yml"))
                .reader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        }
    }

    private fun line(name: String, vararg args: Pair<String, Component>): Component {
        val key = "koth.overtime.$name"
        val template = lang.raw(key).takeUnless { it == key || it.isBlank() } ?: checkNotNull(bundled.getString(key))
        return MiniMessage.miniMessage().deserialize(template,
            Placeholder.component("prefix", lang.msg("prefix")),
            Placeholder.unparsed("target", ConquestOvertime.HOLD_SECONDS.toString()),
            *args.map { (label, value) -> Placeholder.component(label, value) }.toTypedArray())
    }

    fun rules(guild: Boolean, overtime: Boolean) = line("rules",
        "mode" to Component.text(if (guild) "Guild KOTH" else "Solo KOTH"),
        "unit" to Component.text(if (guild) "guild" else "player"),
        "tie" to line(if (overtime) "rules_tied" else "rules_blitz"))

    fun title(arena: String): Title = Title.title(
        line("title"), line("subtitle", "koth_name" to arena.arenaComponent()),
        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(2200), Duration.ofMillis(650)),
    )

    fun opening(arena: String, openRace: Boolean, seconds: Long, judged: Boolean = false): Component {
        val message = line(if (openRace) "open" else "tied", "koth_name" to arena.arenaComponent(),
            "seconds" to Component.text(seconds.toString()))
        return if (judged) message.append(line("explain")) else message
    }

    fun judged(arena: String, winner: String, reason: FinishReason, guild: Boolean = false) =
        line("decision", "koth_name" to arena.arenaComponent(), "captured" to PresenceHud.teamLabel(winner, guild),
            "basis" to line("by_" + reason.name.lowercase()))

    fun unranked(arena: String, winner: String, reason: String, guild: Boolean = false) = line(when (reason) {
        "INSUFFICIENT_OPPOSITION" -> "unopposed"
        "REPEATED_OPPONENT" -> "repeat"
        else -> "unranked"
    }, "koth_name" to arena.arenaComponent(), "captured" to PresenceHud.teamLabel(winner, guild))

    fun cancelled(arena: String, reason: FinishReason) = line(when (reason) {
        FinishReason.NO_PLAY -> "unused"
        FinishReason.INDISTINGUISHABLE -> "inseparable"
        else -> "interrupted"
    }, "koth_name" to arena.arenaComponent())

    fun action(overtime: ConquestOvertime, remaining: Long, contested: Boolean, capper: String?, guild: Boolean = false): Component {
        val time = "%02d:%02d".format(Locale.ROOT, remaining / 60, remaining % 60)
        val status = when {
            contested -> line("contested")
            capper != null -> line("holding", "capper" to PresenceHud.teamLabel(capper, guild), "held" to Component.text(overtime.heldSeconds.toString()))
            !overtime.openRace -> line("blocked")
            else -> line("empty")
        }
        return line("header", "time" to Component.text(time)).append(status)
    }

    fun victory(arena: String, winner: String, guild: Boolean = false) =
        line("win", "koth_name" to arena.arenaComponent(), "captured" to PresenceHud.teamLabel(winner, guild))

    fun timeout(arena: String) = line("timeout", "koth_name" to arena.arenaComponent())
}
