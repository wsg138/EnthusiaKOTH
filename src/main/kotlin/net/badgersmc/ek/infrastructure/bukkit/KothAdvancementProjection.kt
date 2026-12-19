package net.badgersmc.ek.infrastructure.bukkit

import io.github.badgersmc.advancements.pilot.ProjectionService
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import net.badgersmc.ek.infrastructure.persistence.SqlStatsRepository
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin

/** Owner-bound, silent reconciliation. No payout, commands, team grants, or join toasts. */
class KothAdvancementProjection(
    private val plugin: JavaPlugin,
    private val settings: ProgressionSettings,
    private val store: SqlProgressionStore,
    private val stats: SqlStatsRepository,
    private val config: () -> EnthusiaKothConfig,
) {
    private var provider: ProjectionService? = null
    private var incompatible: ProjectionService? = null

    fun tick() {
        val current = runCatching { Bukkit.getServicesManager().load(ProjectionService::class.java) }
            .getOrNull() ?: run { provider = null; return }
        val policy = settings.policy()
        val cfg = config()
        val tree = KothRewardTree(policy, cfg.serverFirstsEnabled, cfg.schedule.weekly?.pioneerMode != null,
            stats.advancementHonors(), !policy.cosmeticTrack && store.hasCosmeticHistory(),
            cfg.fairness.contributorMinimumPercent)
        if (tree.nodes.isEmpty()) {
            if (provider === current) current.removeTree(plugin, "ekoth")
            provider = null
            return
        }
        // Never call registerTree on an older pilot: that would open a second tab.
        // The shared renderer handles equality and a Guilds-only provider reload.
        if (incompatible === current) return
        if (!bindBranch(current, plugin, tree.nodes) {
            incompatible = current
            plugin.logger.warning("KOTH cards need the shared Guild Mastery renderer; no separate tab was created.")
        }) return
        provider = current
        for (player in Bukkit.getOnlinePlayers()) {
            if (!current.ready(player)) continue
            val id = player.uniqueId
            // An unavailable read is NOT a reset. Leave the old projection in place and retry.
            val progress = if (policy.enabled) store.progress(id) ?: continue else emptyMap()
            val receipts = if (tree.collection) store.cosmeticReceipts(id) else emptyMap()
            current.project(plugin, "ekoth", player, tree.values(id, progress, receipts))
        }
    }

    fun close() {
        runCatching { provider?.removeTree(plugin, "ekoth") }
        provider = null
        incompatible = null
    }
}

/** Keep builds using the previous compile-only renderer binary-safe and silent. */
internal fun bindBranch(
    service: ProjectionService,
    owner: org.bukkit.plugin.Plugin,
    nodes: List<ProjectionService.Node>,
    incompatible: () -> Unit,
): Boolean = try {
    service.registerKothBranch(owner, nodes)
} catch (_: NoSuchMethodError) {
    incompatible()
    false
}
