package net.badgersmc.ek.application

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import net.badgersmc.ek.domain.ArenaName
import net.badgersmc.ek.infrastructure.i18n.arenaComponent
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration.BOLD

internal object PresenceHud {
    private val gold = TextColor.color(0xffcf1f)
    private val cream = TextColor.color(0xfff6e0)
    private val coral = TextColor.color(0xff6649)
    private val ranks = listOf(gold, TextColor.color(0xd6e3ee), TextColor.color(0xf59956))
    private val divider = Component.text("  •  ", TextColor.color(0xbfae98))

    private val guildStyles = MiniMessage.builder().tags(
        net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(
            StandardTags.color(), StandardTags.gradient(), StandardTags.rainbow(),
            StandardTags.decorations(), StandardTags.reset()
        )
    ).build()

    private val legacyToken = Regex("(?i)§(?:#[0-9a-f]{6}|x(?:§[0-9a-f]){6}|[0-9a-fk-or])")
    private val legacyTags = listOf("black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
        "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple",
        "yellow", "white").mapIndexed { index, color -> index.digitToChar(16).lowercaseChar() to "<reset><$color>" }.toMap() +
        mapOf('k' to "<obfuscated>", 'l' to "<bold>", 'm' to "<strikethrough>",
            'n' to "<underlined>", 'o' to "<italic>", 'r' to "<reset>")

    fun teamLabel(raw: String, guild: Boolean): Component = when {
        !guild -> Component.text(raw)
        '<' !in raw -> raw.arenaComponent()
        else -> {
            // MiniMessage rejects section codes. Convert only recognized legacy tokens.
            val markup = legacyToken.replace(ArenaName.legacy(raw)) { match ->
                val code = match.value.drop(1).lowercase()
                when (code.first()) {
                    'x' -> "<reset><#" + code.drop(1).replace("§", "") + ">"
                    '#' -> "<reset><$code>"
                    else -> legacyTags.getValue(code.first())
                }
            }
            try {
                guildStyles.deserialize(markup)
            } catch (_: IllegalArgumentException) {
                Component.text(ArenaName.plain(raw))
            }
        }
    }

    // Clip rendered text, keeping nested colors and decorations on their original runs.
    private fun compact(label: Component): Component {
        val visible = PlainTextComponentSerializer.plainText().serialize(label)
        if (visible.codePointCount(0, visible.length) <= 10) return label
        var remaining = 9
        fun clip(node: Component): Component {
            val part = if (node is TextComponent) {
                val text = node.content()
                val count = minOf(remaining, text.codePointCount(0, text.length))
                remaining -= count
                node.content(text.substring(0, text.offsetByCodePoints(0, count)))
            } else node
            return part.children(node.children().mapNotNull { if (remaining > 0) clip(it) else null })
        }
        return Component.empty().append(clip(label)).append(Component.text("…"))
    }

    private val hudMarkup = Regex("</?[a-zA-Z0-9_#!][^<>]*>")
    private val graphemes = Regex("\\X")

    private fun guildGlyphs(raw: String): List<String> {
        val plain = hudMarkup.replace(ArenaName.plain(raw), "")
        val cleaned = StringBuilder(plain.length)
        plain.codePoints().forEach { code ->
            if (!Character.isISOControl(code) && Character.getType(code) != Character.PRIVATE_USE.toInt()) {
                cleaned.appendCodePoint(code)
            }
        }
        return graphemes.findAll(cleaned.toString().trim().ifBlank { "Guild" })
            .map { it.value }.toList()
    }

    private fun clippedGuild(glyphs: List<String>, limit: Int): Component =
        Component.text(
            if (glyphs.size <= limit) glyphs.joinToString("") else glyphs.take(limit - 1).joinToString("") + "…",
            cream,
        )

    // Do not inherit guild tag colors, custom fonts or decorations in the compact HUD.
    fun guildHudLabel(raw: String, limit: Int = 16): Component = clippedGuild(guildGlyphs(raw), limit)

    fun standings(time: String, leaders: List<Pair<String, Int>>, guild: Boolean = false): Component {
        val bar = Component.text()
        if (time.startsWith("OVERTIME • ")) {
            bar.append(Component.text("OVERTIME", coral, BOLD))
                .append(Component.text(" • ", TextColor.color(0xbfae98)))
        }
        bar.append(Component.text(time.removePrefix("OVERTIME • "), gold))
        val rows = leaders.take(ranks.size)
        val names = if (guild) rows.map { (name, _) -> guildGlyphs(name) } else emptyList()
        // Reuse space left by short guild names without exceeding the three-row label budget.
        var spare = 30 - names.sumOf { minOf(it.size, 10) }
        rows.forEachIndexed { i, (name, points) ->
            val short = if (guild) {
                val extra = minOf(spare, (names[i].size - 10).coerceIn(0, 6))
                spare -= extra
                clippedGuild(names[i], 10 + extra)
            } else compact(teamLabel(name, false))
            bar.append(divider).append(Component.text("#${i + 1}", ranks[i], BOLD))
                .append(Component.text(" ", cream).append(short).appendSpace()).append(Component.text(points, gold))
        }
        return bar.build()
    }

    fun score(guild: Boolean, points: Int?): Component {
        val line = Component.text().append(Component.text(if (guild) "GUILD" else "SOLO", gold, BOLD))
            .append(divider)
        if (points == null) return line.append(Component.text("Ineligible to score", coral)).build()
        return line.append(Component.text("$points " + if (points == 1) "pt" else "pts", cream))
            .append(divider).append(Component.text("+1/s", gold, BOLD)).build()
    }
}
