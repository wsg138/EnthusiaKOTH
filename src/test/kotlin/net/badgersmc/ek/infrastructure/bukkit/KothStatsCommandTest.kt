package net.badgersmc.ek.infrastructure.bukkit

import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import io.mockk.verify
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.badgersmc.ek.infrastructure.persistence.SqlStatsRepository
import net.badgersmc.nexus.i18n.LangService
import net.kyori.adventure.text.Component
import org.bukkit.command.Command
import org.bukkit.entity.Player
import org.junit.jupiter.api.Test
import java.util.UUID

class KothStatsCommandTest {
    private val stats = mockk<SqlStatsRepository>()
    private val guilds = mockk<LumaGuildsAdapter>()
    private val lang = mockk<LangService>().also { l ->
        every { l.msg(any(), *anyVararg()) } answers {
            @Suppress("UNCHECKED_CAST") val values = (args[1] as Array<Pair<String, Any>>).joinToString(",") { "${it.first}=${it.second}" }
            Component.text("${firstArg<String>()}[$values]")
        }
    }
    private val command = KothCommand(mockk(relaxed = true), { mockk(relaxed = true) }, mockk(relaxed = true), mockk(relaxed = true),
        stats, guilds, mockk(relaxed = true), mockk(relaxed = true), lang,
        { emptyMap() }, {}, {}, { _, _, _ -> "" }, { _, _ -> "" }, { _, _ -> "" }, { emptyList() })
    private val id = UUID.randomUUID()
    private val player = mockk<Player>(relaxed = true).also { every { it.uniqueId } returns id; every { it.hasPermission(any<String>()) } returns true }

    @Test fun `stats show solo wins and the guild's wins on a separate line`() {
        val guild = UUID.randomUUID()
        every { stats.totalWins("solo:$id") } returns 2
        every { stats.totalWins("guild:$guild") } returns 7
        every { guilds.playerGuildIds(id) } returns setOf(guild)
        every { guilds.guildName(guild) } returns "Alphas"
        command.onCommand(player, mockk<Command>(), "ekoth", arrayOf("stats"))
        verifyOrder {
            player.sendMessage(Component.text("command.error.stats_solo_self[wins=2]"))
            player.sendMessage(Component.text("command.error.stats_guild[guild=Alphas,wins=7]"))
        }
    }

    @Test fun `multi guild memberships each get a named line in stable order`() {
        val alpha = UUID.randomUUID()
        val zeta = UUID.randomUUID()
        every { guilds.playerGuildIds(id) } returns linkedSetOf(zeta, alpha)
        every { guilds.guildName(alpha) } returns "Alphas"
        every { guilds.guildName(zeta) } returns "Zetas"
        every { stats.totalWins("solo:$id") } returns 2
        every { stats.totalWins("guild:$alpha") } returns 3
        every { stats.totalWins("guild:$zeta") } returns 7
        command.onCommand(player, mockk<Command>(), "ekoth", arrayOf("stats"))
        verifyOrder {
            player.sendMessage(Component.text("command.error.stats_solo_self[wins=2]"))
            player.sendMessage(Component.text("command.error.stats_guild[guild=Alphas,wins=3]"))
            player.sendMessage(Component.text("command.error.stats_guild[guild=Zetas,wins=7]"))
        }
    }

    @Test fun `a player without a guild sees only their solo wins`() {
        every { stats.totalWins("solo:$id") } returns 0
        every { guilds.playerGuildIds(id) } returns emptySet()
        command.onCommand(player, mockk<Command>(), "ekoth", arrayOf("stats"))
        verify(exactly = 1) { player.sendMessage(any<Component>()) }
    }
}
