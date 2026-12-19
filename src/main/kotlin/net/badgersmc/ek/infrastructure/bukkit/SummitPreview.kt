package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.ChallengeRule
import net.badgersmc.ek.application.CosmeticTrack
import net.badgersmc.ek.application.SummitRewards
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player

/** Read-only inventory. Only the viewer receives samples, including guild-wide effects. */
internal object SummitPreview {
    fun show(player: Player, rule: ChallengeRule?, payouts: List<Component>, back: () -> Unit,
             resume: () -> Unit, guildSample: (String) -> Unit) {
        val actions = mutableMapOf<Int, () -> Unit>()
        val holder = ProgressionMenu(player.uniqueId, false, actions)
        val title = rule?.let { CosmeticTrack.describes(it.tag)?.title ?: MenuStyle.label(it.id) } ?: "Victory roll"
        val inv = Bukkit.createInventory(holder, 45, MenuStyle.title("Preview · $title"))
        holder.backing = inv
        fun button(slot: Int, icon: Material, name: String, hint: String, action: () -> Unit) {
            inv.setItem(slot, MenuStyle.item(icon, MenuStyle.hint(name), listOf(MenuStyle.text(hint))))
            actions[slot] = action
        }
        if (rule == null) {
            if (payouts.isNotEmpty()) inv.setItem(4, MenuStyle.item(Material.GOLD_INGOT,
                MenuStyle.hint("Win payouts · separate from the roll"), payouts))
            SummitRewards.victoryPreview.forEachIndexed { index, (prize, chance) ->
                val display = prizeStacks(prize).first()
                display.lore(listOf(MenuStyle.hint("$chance% chance"), MenuStyle.text(prize.label)))
                inv.setItem(12 + (index / 3) * 9 + index % 3, display)
            }
        } else {
            val items = SummitRewards.contents(rule.id).flatMap(::prizeStacks)
            items.forEachIndexed { i, item -> inv.setItem(9 + (9 - items.size) / 2 + i, item) }
            button(20, Material.NAME_TAG, title, "Click to preview privately in chat") {
                KothPreview.tag(player, rule.tag, resume)
            }
            SummitRewards.previewEffects(rule).forEachIndexed { index, name ->
                button(22 + index, Material.FIREWORK_STAR, name, "Click for a private preview") {
                    when (rule.id) {
                        "united", "vanguard", "dynasty" -> KothPreview.guild(player, rule.id, resume, guildSample)
                        else -> KothPreview.cosmetic(player, rule.tag, index, resume)
                    }
                }
            }
        }
        button(36, Material.ARROW, "Back", "KOTH challenges", back)
        button(44, Material.BARRIER, "Close", "Preview only. Nothing will be claimed.") { player.closeInventory() }
        MenuStyle.fill(inv)
        player.openInventory(inv)
    }

}
