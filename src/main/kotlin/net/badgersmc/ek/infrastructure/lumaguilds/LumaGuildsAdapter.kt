package net.badgersmc.ek.infrastructure.lumaguilds

import net.badgersmc.ek.domain.TeamId
import net.badgersmc.ek.domain.TeamMode
import net.lumalyte.lg.api.GuildLookup
import net.lumalyte.lg.api.GuildSummary
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.*

/**
 * Direct API adapter for LumaGuilds.
 * GuildLookup is registered in Bukkit's ServicesManager by LumaGuilds on enable.
 * No reflection â€” purely Bukkit ServiceManager + compile-time API.
 *
 * All methods return Kotlin nullable types (not Java Optional) for idiomatic use.
 */
class LumaGuildsAdapter {

    private var cached: GuildLookup? = null

    /**
     * Resolves GuildLookup from the ServicesManager, retrying on each call if
     * LumaGuilds hadn't registered it yet (avoid permanently caching a null).
     */
    private val lookup: GuildLookup?
        get() {
            val existing = cached
            if (existing != null) return existing
            return Bukkit.getServicesManager().load(GuildLookup::class.java).also { loaded ->
                if (loaded != null) cached = loaded
            }
        }

    fun isAvailable(): Boolean = lookup != null

    fun playerGuildIds(playerId: UUID): Set<UUID> = lookup?.getPlayerGuildIds(playerId) ?: emptySet()

    /** Null distinguishes old/unavailable providers from a known alliance-free roster. */
    fun allianceGraph(): Map<UUID, Set<UUID>>? = try {
        lookup?.getActiveAllianceGraph()?.mapValues { it.value.toSet() }
    } catch (_: LinkageError) { null }

    fun protectionRoster(): net.badgersmc.ek.application.ProtectionRoster? {
        val lk = lookup ?: return null
        val graph = allianceGraph() ?: return null
        val memberships = mutableMapOf<UUID, MutableSet<UUID>>()
        graph.keys.forEach { guild -> lk.getGuildMemberIds(guild).forEach { player ->
            memberships.getOrPut(player) { mutableSetOf() }.add(guild)
        } }
        return net.badgersmc.ek.application.ProtectionRoster(graph, memberships.mapValues { it.value.toSet() })
    }

    fun playerGuildId(player: Player): UUID? {
        val lk = lookup ?: return null
        val ids = lk.getPlayerGuildIds(player.uniqueId)
        return ids.firstOrNull()
    }

    /** Returns the guild TeamId, or null if the player isn't in a guild. */
    fun playerGuild(player: Player): TeamId? {
        val id = playerGuildId(player) ?: return null
        return TeamId(TeamMode.GUILD, id)
    }

    /** Returns the guild's display name (tag if set, otherwise name), or null. */
    fun guildName(guildId: UUID): String? {
        val lk = lookup ?: return null
        val guild = lk.getGuild(guildId) ?: return null
        val tag = guild.tag
        return if (!tag.isNullOrBlank()) tag
            else guild.name ?: guildId.toString().take(8)
    }

    /** Stable guild name for constrained UI, independent of the styled tag. */
    fun guildHudName(guildId: UUID): String? =
        lookup?.getGuild(guildId)?.name?.takeIf { it.isNotBlank() }

    /** Returns just the tag, or the name if no tag, or null. */
    fun guildTag(guildId: UUID): String? {
        val lk = lookup ?: return null
        val guild = lk.getGuild(guildId) ?: return null
        val tag = guild.tag
        return if (tag.isNullOrBlank()) guild.name else tag
    }

    fun isInGuild(player: Player): Boolean = playerGuildId(player) != null

    fun depositToVault(guildId: UUID, amount: Double, reason: String): Boolean {
        val lk = lookup ?: return false
        if (!amount.isFinite() || amount <= 0.0 || amount > Int.MAX_VALUE.toDouble()) return false
        val units = amount.toLong()
        if (units.toDouble() != amount) return false
        return systemBankCall { lk.systemBankDeposit(guildId, units, reason) }
    }

    fun withdrawFromVault(guildId: UUID, amount: Double, reason: String): Boolean {
        val lk = lookup ?: return false
        if (!amount.isFinite() || amount <= 0.0 || amount > Int.MAX_VALUE.toDouble()) return false
        val units = amount.toLong()
        if (units.toDouble() != amount) return false
        return systemBankCall { lk.systemBankWithdraw(guildId, units, reason) }
    }

    // Old provider/API combinations cannot safely fall back to player banking:
    // that path checks personal permissions and transfers a player's wallet.
    private fun systemBankCall(operation: () -> Boolean): Boolean = try {
        operation()
    } catch (_: NoSuchMethodError) {
        false
    } catch (_: AbstractMethodError) {
        false
    }

    fun getBalance(guildId: UUID): Long {
        val lk = lookup ?: return 0L
        return lk.getBankBalance(guildId)
    }

    fun onlineMembers(guildId: UUID): List<Player> {
        val lk = lookup ?: return emptyList()
        val memberIds = lk.getGuildMemberIds(guildId)
        return memberIds.mapNotNull { Bukkit.getPlayer(it) }
    }

    /**
     * The guild's banner design, or null when it has none, or when this LumaGuilds build has no visual lookup.
     * Looked up each time, so a guild that changes its banner flies the new one at its next KOTH.
     */
    fun guildBanner(guildId: UUID): net.badgersmc.ek.application.BannerDesign? = try {
        Bukkit.getServicesManager().load(net.lumalyte.lg.api.GuildVisualLookup::class.java)
            ?.getGuildVisual(guildId)?.banner
            ?.let { banner -> net.badgersmc.ek.application.BannerDesign(banner.baseColor, banner.patterns.map {
                net.badgersmc.ek.application.BannerDesign.Layer(it.type, it.color)
            }) }
    } catch (_: LinkageError) {
        null
    }

    fun getGuildSummary(guildId: UUID): GuildSummary? {
        val lk = lookup ?: return null
        return lk.getGuild(guildId)
    }
}

/** Do not substitute a guild tag or raw UUID when a name lookup fails. */
internal fun LumaGuildsAdapter.winnerName(team: TeamId): String? = when (team.mode) {
    TeamMode.GUILD -> getGuildSummary(team.id)?.takeIf { it.id == team.id }?.name
    TeamMode.SOLO -> Bukkit.getPlayer(team.id)?.name ?: Bukkit.getOfflinePlayer(team.id).name
}
