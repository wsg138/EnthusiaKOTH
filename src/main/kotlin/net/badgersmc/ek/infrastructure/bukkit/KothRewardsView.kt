package net.badgersmc.ek.infrastructure.bukkit

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player

/** Navigation only; ProgressionMenu enforces the viewer, permission and stale-click guards. */
internal object KothRewardsView {
    fun show(
        player: Player, guide: KothRewardsGuide, cards: List<KothRewardsGuide.Card>,
        page: (String) -> Unit, rules: () -> Unit, resume: () -> Unit,
    ) {
        val actions = mutableMapOf<Int, () -> Unit>()
        val previews = mutableMapOf<Int, () -> Unit>()
        val holder = ProgressionMenu(player.uniqueId, false, actions, previews)
        val inv = Bukkit.createInventory(holder, 54, MenuStyle.title("KOTH Rewards"))
        holder.backing = inv
        fun button(slot: Int, icon: Material, name: String, lore: List<String> = emptyList(), action: (() -> Unit)? = null) {
            inv.setItem(slot, MenuStyle.item(icon, MenuStyle.hint(name), lore.map { MenuStyle.text(it) }))
            if (action != null) actions[slot] = action
        }
        button(4, Material.NETHER_STAR, "KOTH Rewards", listOf(
            guide.status(), "Each row is one tag and three cosmetics.",
            "Hover over any reward to see its source."))
        button(10, Material.OAK_SIGN, "How to earn", listOf(guide.status(), "Click for the rules"), rules)
        button(12, Material.KNOWLEDGE_BOOK, "Challenges", listOf("Check your goals and progress.")) { page("challenges") }
        button(14, Material.CHEST, "Your claims", listOf("Redeem your earned rewards.")) { page("claims") }
        button(16, Material.PAPER, "Match results", listOf("View your recent matches.")) { page("results") }
        for (card in cards) {
            val lore = buildList<Component> {
                card.lore.forEachIndexed { index, line ->
                    if (index == 0 || index == card.lore.lastIndex) add(MenuStyle.hint(line))
                    else {
                        var remaining = line
                        while (remaining.length > 40) {
                            val split = remaining.lastIndexOf(' ', 40)
                            if (split <= 0) break
                            add(MenuStyle.text(remaining.substring(0, split)))
                            remaining = remaining.substring(split + 1)
                        }
                        add(MenuStyle.text(remaining))
                    }
                }
            }
            if (card.effectIndex == null) previews[card.slot] = { KothPreview.tag(player, card.tagId, resume) }
            val hints = if (card.effectIndex == null) lore + MenuStyle.hint("Right-click to preview in chat") else lore
            inv.setItem(card.slot, MenuStyle.item(card.material, MenuStyle.hint(card.name), hints, card.earned))
            actions[card.slot] = {
                val index = card.effectIndex
                when {
                    index != null -> KothPreview.cosmetic(player, card.tagId, index, resume)
                    card.earned -> page("claims")
                    else -> rules()
                }
            }
        }
        fun tagsOwns(command: String, permission: String): Boolean {
            val tags = Bukkit.getPluginManager().getPlugin("EnthusiaTags") ?: return false
            return tags.isEnabled && player.hasPermission(permission) && Bukkit.getPluginCommand(command)?.plugin === tags
        }
        fun tagsButton(slot: Int, icon: Material, title: String, command: String, permission: String) {
            if (!tagsOwns(command, permission)) return
            button(slot, icon, title) {
                if (!tagsOwns(command, permission) || !player.performCommand(command)) player.closeInventory()
            }
        }
        tagsButton(45, Material.ARROW, "Back to Rewards", "rewards", "enthusia.tags.rewards")
        if (45 !in actions) button(45, Material.ARROW, "Back") { player.closeInventory() }
        tagsButton(47, Material.NAME_TAG, "Tags", "tags", "enthusia.tags.use")
        button(49, Material.GOLD_INGOT, "Server firsts", listOf(
            "First Standard: first ranked guild win.",
            "First Victor: first ranked solo win.",
            "Blitz Pioneer: first full series win.",
            "Lifetime honors, not cosmetic claims.",
            "View records: /koth leaderboard"))
        tagsButton(51, Material.ENDER_CHEST, "Cosmetics", "cosmetics", "enthusia.cosmetics.use")
        button(53, Material.BARRIER, "Close") { player.closeInventory() }
        MenuStyle.fill(inv)
        player.openInventory(inv)
    }
}
