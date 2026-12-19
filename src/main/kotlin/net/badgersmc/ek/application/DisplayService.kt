package net.badgersmc.ek.application

import net.badgersmc.ek.infrastructure.i18n.arenaComponent
import net.badgersmc.ek.infrastructure.i18n.arenaLegacyText
import net.badgersmc.ek.infrastructure.i18n.arenaMsg
import net.badgersmc.ek.config.DisplayConfig
import net.badgersmc.ek.domain.KothEvent
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Scoreboard
import java.util.UUID

class DisplayService(
    private val plugin: JavaPlugin,
    private val lang: net.badgersmc.nexus.i18n.LangService,
    private val canonicalGuildName: (UUID) -> String? = { null },
    private val notificationsEnabled: (Player) -> Boolean = { true },
) : Listener {
    private data class Bar(val bar: BossBar, var viewers: Set<UUID>, var public: Boolean)
    private data class Sidebar(val original: Scoreboard, val owned: Scoreboard)
    private val bars = mutableMapOf<String, Bar>()
    private val holograms = mutableMapOf<String, TextDisplay>()
    private val sidebars = mutableMapOf<UUID, Sidebar>()
    private val sidebarOwners = mutableMapOf<UUID, String>()

    fun showKoth(kothName: String, capper: String?, timeLeft: String, contested: Boolean,
                 progress: Float, audience: Collection<Player>, isPublic: Boolean,
                 settings: DisplayConfig = DisplayConfig(), event: KothEvent? = null, displayName: String = kothName,
                 standings: List<Pair<String, Int>> = emptyList()) {
        val guild = event?.guildScoring == true
        val holder = capper?.let { PresenceHud.teamLabel(it, guild) }
        fun nameForHud(guildId: UUID?, fallback: String): String = guildId?.let(canonicalGuildName) ?: fallback
        val hudHolder = if (guild && capper != null) {
            PresenceHud.guildHudLabel(nameForHud(event?.currentController?.id, capper))
        } else holder
        val orderedTeams = if (guild) event?.standings().orEmpty() else emptyList()
        val text = if (event != null && event.arena.teamObjective && event.overtime == null && settings.bossbarTitle.isBlank()) {
            TeamObjectives.bar(event,timeLeft,contested) { team ->
                val fallback = if (team == event.currentController) capper
                    else standings.getOrNull(orderedTeams.indexOfFirst { it.first == team })?.first
                if (guild) nameForHud(team.id, fallback ?: "Leader") else fallback ?: "Leader"
            }
        } else if (standings.isNotEmpty() && event?.arena?.teamObjective != true) {
            val hudStandings = if (guild) standings.take(3).mapIndexed { index, (name, score) ->
                nameForHud(orderedTeams.getOrNull(index)?.first?.id, name) to score
            } else standings
            PresenceHud.standings(timeLeft, hudStandings, guild)
        } else if (settings.bossbarTitle.isNotBlank()) net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(
            settings.bossbarTitle,
            net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component("koth_name", displayName.arenaComponent()),
            net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component("capper", hudHolder ?: Component.text("None")),
            net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("time", timeLeft),
            net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("contested", if (contested) "Contested" else ""),
        ) else if (hudHolder != null) lang.arenaMsg("bossbar.format_with_capper", "koth_name" to displayName.arenaComponent(),
            "capper" to hudHolder, "contested" to if (contested) lang.msg("bossbar.contested") else Component.empty(), "time" to timeLeft)
        else lang.arenaMsg("bossbar.format_no_capper", "koth_name" to displayName.arenaComponent(), "time" to timeLeft)
        val desired = audience.mapTo(mutableSetOf()) { it.uniqueId }
        if (settings.bossbar) {
            val state = bars.getOrPut(kothName) { Bar(BossBar.bossBar(text, progress.coerceIn(0f, 1f), BossBar.Color.RED, BossBar.Overlay.PROGRESS), emptySet(), isPublic) }
            state.bar.name(text); state.bar.progress(progress.coerceIn(0f, 1f))
            state.bar.color(when {
                event?.arena?.teamObjective != true -> runCatching { BossBar.Color.valueOf(settings.bossbarColor) }.getOrDefault(BossBar.Color.RED)
                contested -> BossBar.Color.RED
                event.guildScoring -> BossBar.Color.YELLOW
                else -> BossBar.Color.BLUE
            })
            state.bar.overlay(runCatching { BossBar.Overlay.valueOf(settings.bossbarOverlay) }.getOrDefault(BossBar.Overlay.PROGRESS))
            Bukkit.getOnlinePlayers().forEach { if (it.uniqueId in desired) state.bar.addViewer(it) else state.bar.removeViewer(it) }
            state.viewers = desired; state.public = isPublic
        } else clearBar(kothName)
        if (settings.hologram && event != null) {
            val world = Bukkit.getWorld(event.arena.zone.worldName)
            if (world != null) {
                val display = holograms.getOrPut(kothName) {
                    world.spawn(event.arena.zone.center(world).add(0.0, 2.5, 0.0), TextDisplay::class.java) {
                        it.isPersistent = false; it.isVisibleByDefault = false
                        it.billboard = org.bukkit.entity.Display.Billboard.CENTER
                    }
                }
                display.text(text)
                Bukkit.getOnlinePlayers().forEach { if (it.uniqueId in desired) it.showEntity(plugin, display) else it.hideEntity(plugin, display) }
            }
        } else holograms.remove(kothName)?.remove()
        val sidebarAudience = if (settings.scoreboard) desired else emptySet()
        sidebarOwners.filter { it.value == kothName && it.key !in sidebarAudience }.keys.toList().forEach(::restoreSidebar)
        if (settings.scoreboard) audience.forEach { player ->
            val existing = sidebars[player.uniqueId]
            if (existing != null && player.scoreboard !== existing.owned) { sidebars.remove(player.uniqueId); sidebarOwners.remove(player.uniqueId); return@forEach }
            if (existing == null && player.scoreboard.getObjective(DisplaySlot.SIDEBAR) != null) return@forEach
            if (existing != null && sidebarOwners[player.uniqueId] != kothName) return@forEach
            val board = existing ?: Sidebar(player.scoreboard, Bukkit.getScoreboardManager()!!.newScoreboard).also {
                sidebars[player.uniqueId] = it; sidebarOwners[player.uniqueId] = kothName; player.scoreboard = it.owned
            }
            val objective = board.owned.getObjective("ekoth") ?: board.owned.registerNewObjective("ekoth", org.bukkit.scoreboard.Criteria.DUMMY, text).also { it.displaySlot = DisplaySlot.SIDEBAR }
            objective.displayName(if (standings.isEmpty()) text else Component.text("${event?.scoringLabel ?: "KOTH"} • $timeLeft"))
            if (standings.isNotEmpty()) {
                val rows = standings.mapIndexed { index, entry -> "${index + 1}." to entry }.toMap()
                board.owned.entries.filterNot(rows::containsKey).forEach(board.owned::resetScores)
                rows.forEach { (row, entry) ->
                    val (name, score) = entry
                    val line = objective.getScore(row)
                    val label = Component.text("$row ").append(PresenceHud.teamLabel(name, guild))
                    if (line.customName() != label) line.customName(label)
                    if (!line.isScoreSet || line.score != score) line.score = score
                }
                return@forEach
            }
            board.owned.entries.toList().forEach(board.owned::resetScores)
            objective.getScore("${displayName.arenaLegacyText()}§r: $timeLeft").score = 2
            objective.getScore("holder").apply {
                val label = holder ?: Component.text("None")
                customName(if (contested) label.append(Component.text(" (contested)")) else label)
                score = 1
            }
        }
    }

    @EventHandler(ignoreCancelled = true) fun onJoin(event: PlayerJoinEvent) {
        bars.values.filter { event.player.uniqueId in it.viewers && !it.public }.forEach { it.bar.addViewer(event.player) }
    }
    private fun clearBar(key: String) { bars.remove(key)?.bar?.let { bar -> Bukkit.getOnlinePlayers().forEach(bar::removeViewer) } }
    private fun restoreSidebar(id: UUID) {
        sidebars.remove(id)?.let { state -> Bukkit.getPlayer(id)?.let { if (it.scoreboard === state.owned) it.scoreboard = state.original } }
        sidebarOwners.remove(id)
    }
    fun clear(kothName: String? = null) {
        if (kothName == null) {
            bars.keys.toList().forEach(::clearBar); holograms.values.forEach { it.remove() }; holograms.clear()
            sidebars.keys.toList().forEach(::restoreSidebar)
        } else {
            clearBar(kothName); holograms.remove(kothName)?.remove()
            sidebarOwners.filterValues { it == kothName }.keys.toList().forEach(::restoreSidebar)
        }
    }
    fun updateActive(eventId: String?) { if (eventId == null) clear() }
}
