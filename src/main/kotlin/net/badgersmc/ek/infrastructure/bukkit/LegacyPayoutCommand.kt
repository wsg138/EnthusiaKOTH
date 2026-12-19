package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.LegacyRewardJournal
import org.bukkit.command.CommandSender

internal fun legacyPayoutCommand(sender: CommandSender, journal: LegacyRewardJournal?, args: List<String>) {
    val usage = "/ekoth payouts [after-row-id] | show <id> | resolve <id> confirmed|closed <external evidence>"
    try {
        if (journal == null) { sender.sendMessage("Legacy payout journal unavailable."); return }
        val id = args.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 }
        when {
            args.size == 2 && args[0] == "show" && id != null -> {
                val r = journal.row(id)
                if (r == null) sender.sendMessage("No such payout row.") else {
                    sender.sendMessage("#${r.id} ${r.state} ${r.arena} match=${r.event} slot=${r.slot}")
                    sender.sendMessage("${r.kind} target=${r.target} ${r.payload}")
                    if (r.note.isNotEmpty()) sender.sendMessage(r.note)
                }
            }
            args.size >= 4 && args[0] == "resolve" && id != null && args[2] in setOf("confirmed","closed") -> {
                val ok = journal.resolve(id,args[2]=="confirmed",sender.name,args.drop(3).joinToString(" "))
                sender.sendMessage(if (ok) "Recorded reconciliation. Nothing was dispatched."
                    else "No open row changed; use a nonblank evidence note of up to 512 characters.")
            }
            args.isEmpty() || (args.size == 1 && args[0].toLongOrNull()?.let { it >= 0 } == true) -> {
                val rows = journal.outstanding(args.firstOrNull()?.toLongOrNull() ?: 0L)
                rows.forEach { r -> sender.sendMessage("#${r.id} ${r.state} ${r.arena} ${r.kind}; /ekoth payouts show ${r.id}") }
                if (rows.isEmpty()) sender.sendMessage("No outstanding legacy payouts after this cursor.")
                else {
                    if (rows.size == 10) sender.sendMessage("Next: /ekoth payouts ${rows.last().id}")
                    sender.sendMessage("Check the provider before manual settlement. No automatic retries. $usage")
                }
            }
            else -> sender.sendMessage(usage)
        }
    } catch (e: java.sql.SQLException) { sender.sendMessage("Payout journal unavailable; check storage before acting.") }
}
