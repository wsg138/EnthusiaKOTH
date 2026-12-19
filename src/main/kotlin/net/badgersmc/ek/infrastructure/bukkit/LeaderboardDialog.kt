package net.badgersmc.ek.infrastructure.bukkit

import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickCallback
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.time.Duration
import java.util.Locale

/** Which board the dialog shows. */
enum class LeaderboardSide(val prefix: String, val label: String) { PLAYERS("solo", "Players"), GUILDS("guild", "Guilds") }

data class LeaderboardRow(val rank: Int, val name: String, val wins: Int, val viewer: Boolean, val key: String = "")

/** One page of a leaderboard, worked out without Bukkit so it can be tested. */
data class LeaderboardPage(val rows: List<LeaderboardRow>, val page: Int, val pages: Int, val viewer: LeaderboardRow?) {
    companion object {
        const val SIZE = 10

        fun of(wins: Map<String, Int>, side: LeaderboardSide, page: Int, viewerKey: String?, name: (String) -> String): LeaderboardPage {
            val ranked = wins.entries.filter { it.key.startsWith("${side.prefix}:") && it.value > 0 }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            val pages = ((ranked.size + SIZE - 1) / SIZE).coerceAtLeast(1)
            val selected = page.coerceIn(1, pages)
            fun row(index: Int) = ranked[index].let { LeaderboardRow(index + 1, name(it.key), it.value, it.key == viewerKey, it.key) }
            val rows = (((selected - 1) * SIZE) until minOf(selected * SIZE, ranked.size)).map(::row)
            val viewer = ranked.indexOfFirst { it.key == viewerKey }.takeIf { it >= 0 }?.let(::row)
            return LeaderboardPage(rows, selected, pages, viewer)
        }
    }
}

/**
 * The KOTH leaderboard as a dialog: ten ranks per page and the viewer's own rank, with buttons in pairs
 * (board, periods, pages). The dialog stays open while a button is handled and is replaced in place,
 * so the client never drops back to the game and re-centres the cursor between views.
 */
class LeaderboardDialog(
    private val plugin: JavaPlugin,
    /** Wins per entity key for a period ("daily", "weekly", "season", "lifetime"), or null when that period is unavailable. */
    private val wins: (String) -> Map<String, Int>?,
    private val periods: () -> List<String>,
    private val name: (String) -> String,
    /** A player's head drawn inline in text, or null for guilds and unknown keys. */
    private val head: (String) -> Component?,
    /** Whether the Enthusia pack's leaderboard art is available (Nexo installed, or forced on in config). */
    private val art: () -> Boolean = { false },
    private val first: (LeaderboardSide) -> Component? = { null },
    private val pioneer: (LeaderboardSide) -> Component? = { null },
) {
    data class View(val period: String = "lifetime", val side: LeaderboardSide = LeaderboardSide.PLAYERS, val page: Int = 1)

    fun open(player: Player, view: View = View()) {
        val available = periods()
        val period = view.period.takeIf { it in available } ?: "lifetime"
        val board = LeaderboardPage.of(wins(period).orEmpty(), view.side, view.page, "solo:${player.uniqueId}", name)
        val current = view.copy(period = period, page = board.page)
        val themed = art()
        val close = if (themed) LeaderboardArt.button("Close", LeaderboardArt.Button.NORMAL, wide = true) else MenuStyle.text("Close")
        val buttons = buttons(current, board, available, themed)
        player.showDialog(Dialog.create { factory ->
            factory.empty()
                .base(DialogBase.builder(MenuStyle.title("KOTH Leaderboard"))
                    .canCloseWithEscape(true)
                    .pause(false)
                    .afterAction(DialogBase.DialogAfterAction.NONE)
                    .body(body(current, board, themed, buttonRows = (buttons.size + 1) / 2))
                    .build())
                .type(DialogType.multiAction(buttons)
                    .columns(2)
                    .exitAction(ActionButton.builder(close).width(WIDTH * 2 + 4)
                        .action(DialogAction.customClick({ _, audience -> audience.closeDialog() }, ONE_USE)).build())
                    .build())
        })
    }

    /** Heading, one row per rank with its head or banner, then the viewer's own rank, like enthusia.info/leaderboards. */
    private fun body(view: View, board: LeaderboardPage, themed: Boolean, buttonRows: Int): List<DialogBody> {
        val heading = Component.text("${title(view.period)}  ", MenuStyle.GOLD)
            .append(Component.text("${view.side.label}  ", MenuStyle.CREAM))
            .append(Component.text("Page ${board.page} of ${board.pages}", if (themed) MenuStyle.CREAM else MenuStyle.MUTED))
        val lines = mutableListOf(if (themed) LeaderboardArt.banner(heading) else heading)
        if (view.period == "lifetime") first(view.side)?.let { lines += it }
        if (view.period == "lifetime") pioneer(view.side)?.let { lines += it }
        if (board.rows.isEmpty()) lines += Component.text("No wins yet in this period", MenuStyle.MUTED)
        board.rows.forEach { row -> lines += line(row, themed) }
        if (themed) lines += LeaderboardArt.divider()
        if (view.side == LeaderboardSide.PLAYERS) lines += board.viewer?.let { yours(it, themed) }
            ?: Component.text("You have no wins in this period yet", MenuStyle.MUTED)
        // The panel behind the whole dialog hangs from a blank first row above the heading, the way the LumaGuilds
        // dialog surfaces do it, so no other line carries art that could change its height.
        if (themed) lines[0] = Component.text().append(LeaderboardArt.background(panelHeight(lines.size, buttonRows)))
            .append(Component.newline()).append(lines[0]).build()
        // Lines are measured before their cursor moves are applied, so each needs room for the art and the text.
        return lines.map { DialogBody.plainMessage(it, LINE_WIDTH) }
    }

    /**
     * Height of the background panel from the top of the first body's blank row down past the buttons, in GUI px.
     * Native layout: a text body is 9 px per row plus 4 px padding above and below, and bodies sit 10 px apart.
     */
    internal fun panelHeight(lineCount: Int, buttonRows: Int): Int {
        val firstBody = 2 * 9 + 4 // the blank row and the heading, then the bottom padding
        val otherBodies = (lineCount - 1) * (10 + 9 + 8)
        val grid = buttonRows * BUTTON_HEIGHT + (buttonRows - 1) * BUTTON_SPACING
        // The dialog clips anything below its last button, so the panel ends exactly there.
        return firstBody + otherBodies + GAP_TO_BUTTONS + grid
    }

    private fun rank(rank: Int, themed: Boolean): Component = if (themed) LeaderboardArt.rank(rank)
        else Component.text("#$rank", if (rank <= 3) MenuStyle.GOLD else MenuStyle.MUTED)

    private fun line(row: LeaderboardRow, themed: Boolean): Component {
        val nameText = Component.text(row.name, if (row.viewer) MenuStyle.GOLD else MenuStyle.CREAM)
            .let { if (row.viewer) it.decoration(TextDecoration.BOLD, true) else it }
        val face = head(row.key)
        val left = Component.text().append(rank(row.rank, themed)).append(Component.text(" "))
        face?.let { left.append(it).append(Component.text(" ")) }
        left.append(nameText)
        val score = Component.text(wins(row.wins), MenuStyle.GOLD)
        if (!themed) return left.append(Component.text("  ")).append(score).build()
        return LeaderboardArt.row(left.build(), score)
    }

    private fun yours(row: LeaderboardRow, themed: Boolean): Component {
        val label = Component.text("Your rank ", MenuStyle.CREAM)
        val score = Component.text(wins(row.wins), MenuStyle.GOLD)
        if (!themed) return label.append(rank(row.rank, false)).append(Component.text("  ")).append(score)
        return LeaderboardArt.row(label.append(LeaderboardArt.rank(row.rank)), score)
    }

    /**
     * Two columns: Players | Guilds, Previous | Next, then the periods. Season only appears once a season start is set;
     * the periods come last so that, without it, Lifetime sits centred on its own row instead of pushing the others out of line.
     */
    private fun buttons(view: View, board: LeaderboardPage, available: List<String>, themed: Boolean): List<ActionButton> = buildList {
        LeaderboardSide.entries.forEach { side -> add(button(side.label, side == view.side, view.copy(side = side, page = 1), themed)) }
        add(button("Previous", false, view.copy(page = view.page - 1), themed, enabled = board.page > 1, unavailable = "This is the first page"))
        add(button("Next", false, view.copy(page = view.page + 1), themed, enabled = board.page < board.pages, unavailable = "This is the last page"))
        PERIODS.filter { it in available }.forEach { period ->
            add(button(title(period), period == view.period, view.copy(period = period, page = 1), themed))
        }
    }

    private fun button(label: String, selected: Boolean, target: View, themed: Boolean, enabled: Boolean = true, unavailable: String = ""): ActionButton {
        val color = when { selected -> MenuStyle.GOLD; enabled -> MenuStyle.CREAM; else -> MenuStyle.MUTED }
        val look = when { selected -> LeaderboardArt.Button.SELECTED; enabled -> LeaderboardArt.Button.NORMAL; else -> LeaderboardArt.Button.DISABLED }
        val text = if (themed) LeaderboardArt.button(label, look)
            else Component.text(label, color).let { if (selected) it.decoration(TextDecoration.UNDERLINED, true) else it }
        val builder = ActionButton.builder(text).width(WIDTH)
        // Buttons for the current view, or with nowhere to go, do nothing: the dialog simply stays as it is.
        if (selected) return builder.tooltip(MenuStyle.text("Showing now", MenuStyle.MUTED)).build()
        if (!enabled) return builder.tooltip(MenuStyle.text(unavailable, MenuStyle.MUTED)).build()
        return builder.action(DialogAction.customClick({ _, audience ->
            val player = audience as? Player ?: return@customClick
            plugin.server.scheduler.runTask(plugin, Runnable { if (player.isOnline) open(player, target) })
        }, ONE_USE)).build()
    }

    private companion object {
        const val WIDTH = 120
        // Wide enough for the widest art (the 257 px panel) and no wider: a box wider than the screen at a large GUI
        // scale pushes the whole dialog off centre.
        const val LINE_WIDTH = 260
        // Dawn 26.3 uses one body gap before the grid. A second gap clips the entire 10 px bottom strip.
        const val GAP_TO_BUTTONS = 10
        const val BUTTON_HEIGHT = 20
        const val BUTTON_SPACING = 2
        val PERIODS = listOf("daily", "weekly", "season", "lifetime")
        val ONE_USE: ClickCallback.Options = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build()
    }

    private fun title(period: String) = period.replaceFirstChar { it.titlecase(Locale.ROOT) }
    private fun wins(count: Int) = "$count ${if (count == 1) "win" else "wins"}"
}
