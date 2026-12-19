package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.*
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import net.badgersmc.ek.infrastructure.protection.WorldGuardRegionService
import net.badgersmc.ek.infrastructure.lumaguilds.LumaGuildsAdapter
import net.kyori.adventure.text.Component
import net.badgersmc.ek.infrastructure.i18n.arenaComponent
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import net.lumalyte.lg.api.events.*
import net.badgersmc.ek.api.KothRewardsMenuV1
import org.bukkit.plugin.java.JavaPlugin

internal data class MenuEntry(val icon:Material, val name:Component, val lore:List<Component>, val glow:Boolean=false)

internal class ProgressionMenu(val owner:java.util.UUID, val staff:Boolean, val actions:Map<Int,()->Unit>,
                               val rightPreviews:Map<Int,()->Unit> = emptyMap()):InventoryHolder {
    lateinit var backing:Inventory
    override fun getInventory() = backing
}

/** Menu actions retain database IDs; no client lore/slot data authorizes payouts. */
class ProgressionController(
    private val store:SqlProgressionStore, private val settings:ProgressionSettings, private val claims:ProgressionClaims,
    private val service:KothService, private val cfg:()->EnthusiaKothConfig, private val arenas:()->Map<String,KothArena>,
    private val regions:WorldGuardRegionService, private val guilds:LumaGuildsAdapter,
    private val plugin:JavaPlugin,
    private val scheduledHills: (ProgressionPolicy) -> Set<String>? = { null },
):Listener, KothRewardsMenuV1 {
    private fun unitedMessage(name: String, arena: Component) = Component.text("[United] ",net.kyori.adventure.text.format.NamedTextColor.GREEN)
                    .append(Component.text("$name captured ",MenuStyle.CREAM)).append(arena)

    private fun vanguardMessage(player: Player, name: String) = Component.text("[Vanguard] ",net.kyori.adventure.text.format.NamedTextColor.AQUA)
            .append(Component.text("${player.name} joined the ranks of $name.",MenuStyle.CREAM))

    private fun preview(player: Player, rule: ChallengeRule?, back: () -> Unit) {
        val payouts = buildList {
            if (rule != null) return@buildList
            val xp = Bukkit.getPluginManager().getPlugin("LumaGuilds")?.takeIf { it.isEnabled }
                ?.config?.get("koth.guild-win-xp")
            if (xp is Int && xp in 1..1_000_000) add(line("Guild XP per winning round", xp))
            val rewards = cfg().rewards
            arenas().values.map { (it.rewardFamily ?: if (it.keepInventory) "keep-inventory" else it.family).lowercase() }
                .distinct().sorted().forEach { key ->
                    val reward = rewards[key] ?: return@forEach
                    val family = MenuStyle.label(key)
                    if (reward.guildVaultMoney > 0) add(line("$family guild vault", reward.guildVaultMoney))
                    if (reward.soloVaultMoney > 0) add(line("$family solo", reward.soloVaultMoney))
                }
        }
        SummitPreview.show(player, rule, payouts, back, resume = {
            if (rule != null && canResume(player)) {
                val policy = settings.policy()
                if (SummitRewards.active(policy) && rule in policy.releaseChallenges) preview(player, rule, back)
            }
        }) { id ->
            when (id) {
                "united" -> player.sendMessage(unitedMessage("Your guild", Component.text("WinterFell")))
                "vanguard" -> player.sendMessage(vanguardMessage(player, "your guild"))
                "dynasty" -> DynastyVictory.play(plugin, player, privatePreview = true)
            }
        }
    }

    fun bindGuildEffects() {
        store.onGuildVictory = { guild, arena, announce, champions ->
            plugin.server.scheduler.runTask(plugin,Runnable {
                if (champions.isNotEmpty()) guilds.onlineMembers(guild)
                    .firstOrNull { it.uniqueId in champions && it.isOnline }
                    ?.let { DynastyVictory.play(plugin,it) }
                if (!announce) return@Runnable
                val name=guilds.guildName(guild) ?: return@Runnable
                Bukkit.broadcast(unitedMessage(name, arenaName(arena)))
            })
        }
    }

    override fun open(player:java.util.UUID,page:String):Boolean {
        if (!plugin.isEnabled || !Bukkit.isPrimaryThread() || page !in setOf("home","challenges","claims","results")) return false
        val online=Bukkit.getPlayer(player) ?: return false
        if (!online.isOnline || !online.hasPermission("enthusiakoth.command")) return false
        if (page == "home") rewardsGuide(online) else open(online, page, fromGuide = true)
        return true
    }
    /** Tab-completion sources for staff commands. */
    fun heldMatchIds():List<String> = store.decisions().map { it.id }
    fun recentMatchIds():List<String> = store.history(20).map { it.id }
    fun reviewClaimIds():List<String> = store.reviewClaimIds()
    fun command(sender:CommandSender,args:Array<out String>) {
        val staff=args[0] in setOf("history","reports","readiness","reconcile","holds","reviewmatch")
        if(staff && !sender.hasPermission("enthusiakoth.admin")) { sender.sendMessage("KOTH administrator permission required."); return }
        when(args[0]) {
            "holds" -> {
                val pending=store.decisions()
                if (pending.isEmpty()) sender.sendMessage("No held matches.")
                pending.forEach { sender.sendMessage("${it.id}: ${it.flags.joinToString()}. /ekoth reports ${it.id}") }
            }
            "reviewmatch" -> {
                if (args.size<4 || args[2] !in setOf("approve","reject")) {
                    sender.sendMessage("Inspect /ekoth reports first. /ekoth reviewmatch <match UUID> approve|reject <evidence>"); return
                }
                sender.sendMessage(if (store.reviewMatch(args[1],sender.name,args[2]=="approve",args.drop(3).joinToString(" ")))
                    "Match review recorded; approved rewards use the original rules." else "Match is not awaiting review.")
            }
            "reconcile" -> {
                if(args.size<4 || args[2] !in setOf("paid","retry")) {
                    sender.sendMessage("First verify the external payout. /ekoth reconcile <claim-id> paid|retry <evidence>")
                    store.reviewClaims().forEach { sender.sendMessage(it) }; return
                }
                sender.sendMessage(if(store.reconcile(args[1],sender.name,args[2]=="paid",args.drop(3).joinToString(" "))) "Recorded staff reconciliation." else "No matching uncertain claim.")
            }
            "readiness" -> {
                readiness().forEach { sender.sendMessage(it) }
                if (sender is Player) {
                    val age = store.rosterAge(sender.uniqueId, java.time.Instant.now())
                    sender.sendMessage("Roster age for this account: ${age?.let { MenuStyle.duration(it) } ?: "unavailable"}")
                }
            }
            "reports" -> {
                val id=args.getOrNull(1) ?: run { sender.sendMessage("/ekoth reports <match UUID>"); return }
                store.history(100).firstOrNull { it.id==id }?.let { sender.sendMessage("${it.arena}: ${it.detail}") }
                store.report(id).forEach { sender.sendMessage(it) }
            }
            "eligibility" -> showEligibility(sender)
            else -> if(sender is Player) open(sender,args[0],args.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0)
                else sender.sendMessage("Open this menu in game.")
        }
    }
    fun readiness():List<String> = buildList {
        val p=settings.policy()
        add("Progression: ${if(p.enabled) "enabled" else "disabled pending TEST"}; protection=${cfg().rewardProtection.enabled}")
        add("Match contributor threshold: ${cfg().fairness.contributorMinimumPercent}%.")
        if (SummitRewards.active(p)) add("Solo and Guild tracks: vanilla milestones and one victory roll. Legacy payouts retained.")
        else if (p.cosmeticTrack) add("Tag-only companion: ${p.cosmeticArenaScope}; legacy prizes retained, no extra money, items or XP.")
        add("Guild alliance API: ${if(runCatching { guilds.protectionRoster() != null }.getOrDefault(false)) "available" else "unavailable - no verified credit"}")
        add("LoreItems queue=${claims.loreAvailable()}; durable Tags=${claims.tagsAvailable()}")
        addAll(claims.definitionIssues(p))
        add("Readiness enforcement=${p.integrity.requireReadiness}; accepted arenas=${p.integrity.acceptedArenas}")
        add("MaceGuard follow-current-warzone=${cfg().followWarzoneCombat}; rotation scope must be verified in TEST")
        arenas().values.forEach { a ->
            val loaded=Bukkit.getWorld(a.zone.worldName)!=null
            val region=a.worldGuardRegion?.let { runCatching { regions.exists(a.zone.worldName,it) }.getOrDefault(false) }
            val overlap=arenas().values.filter { it.id != a.id && EventConcurrency.overlaps(a,it) }.map { it.id }
            add("${a.id}: world=$loaded; WorldGuard=${region ?: "cuboid"}; schedules=${a.schedule.size}; possible overlap=$overlap")
        }
        add("Exclusive definitions: ${p.releaseChallenges.filter { it.exclusive }.joinToString { "${it.id}=${if(it.loreDefinition.isBlank()) "inactive" else "template must be inspected in TEST"}" }}")
        add("${LegacyCrownClaimPolicy.DISPLAY_NAME}: held for a later release.")
        add("Lore templates, Signature authenticity, item texture and XP command are manual TEST gates.")
    }
    private fun guide(policy: ProgressionPolicy): KothRewardsGuide {
        val rotation = if (policy.enabled) activeObjectives(policy) else CosmeticTrack.Rotation(0, null, false)
        // A paused track can still deliver earlier, legitimately issued claims.
        val catalog = if (policy.cosmeticTrack) policy else CosmeticTrack.optIn(ProgressionPolicy())
        val delivery = runCatching { claims.definitionIssues(catalog).isEmpty() }.getOrDefault(false)
        return KothRewardsGuide(policy, cfg().rewardProtection, rotation, delivery)
    }

    private fun showEligibility(sender: CommandSender) {
        guide(settings.policy()).eligibility().forEachIndexed { i, s ->
            sender.sendMessage(if (i == 0) hint(s) else text(s))
        }
    }

    private fun canResume(player: Player) = plugin.isEnabled && player.isOnline &&
        Bukkit.getPlayer(player.uniqueId) === player && player.hasPermission("enthusiakoth.command")

    private fun rewardsGuide(player: Player) {
        val policy = settings.policy()
        if (SummitRewards.active(policy)) {
            open(player,"challenges")
            return
        }
        val guide = guide(policy)
        val receipts = store.cosmeticReceipts(player.uniqueId)
        val progress = if (policy.cosmeticTrack) store.progress(player.uniqueId).orEmpty() else emptyMap()
        KothRewardsView.show(player, guide, guide.cards(progress, receipts),
            page = { open(player, it, fromGuide = true) },
            rules = { player.closeInventory(); showEligibility(player) },
            resume = { if (canResume(player) && !SummitRewards.active(settings.policy())) rewardsGuide(player) })
    }

    // Match the physical center used for progression. Repeating a mode or alias is not a new hill.
    private fun activeObjectives(policy: ProgressionPolicy): CosmeticTrack.Rotation {
        val config = cfg()
        val centers = arenas().values.asSequence().filter { arena ->
            config.arenas[arena.id]?.enabled != false && Bukkit.getWorld(arena.zone.worldName) != null &&
                (!policy.integrity.requireReadiness || arena.id in policy.integrity.acceptedArenas)
        }.associate { arena ->
            val zone = arena.zone
            val center = listOf(zone.minX + zone.maxX, zone.minY + zone.maxY, zone.minZ + zone.maxZ)
            arena.id to (zone.worldName to center.map { java.math.BigDecimal.valueOf(it / 2).setScale(3, java.math.RoundingMode.HALF_UP) })
        }
        val locks = config.locks.state
        val dynamic = (config.manualStart.enabled && locks.allows(net.badgersmc.ek.domain.EventKind.PLAYER_COMMAND)) ||
            (config.flares.enabled && locks.allows(net.badgersmc.ek.domain.EventKind.FLARE))
        val automatic = config.schedule.enabled && locks.allows(net.badgersmc.ek.domain.EventKind.SCHEDULED)
        return CosmeticTrack.rotation(centers, runCatching { scheduledHills(policy) }.getOrNull(), dynamic, automatic)
    }

    private fun open(player:Player,page:String,index:Int=0,fromGuide:Boolean=false) {
        val entries=mutableListOf<MenuEntry>()
        val actions=mutableMapOf<Int,()->Unit>()
        fun add(entry:MenuEntry, action:(()->Unit)?=null) { action?.let { actions[entries.size]=it }; entries+=entry }
        when(page) {
            "home" -> {
                val ready=store.playerClaims(player.uniqueId).count { it.status=="PENDING" }
                add(entry(Material.DIAMOND_SWORD,"Challenges",listOf(text("Long-term goals and exclusive prizes."),hint("Click to see your progress")))) { open(player,"challenges") }
                add(entry(Material.CHEST,"Your rewards",listOfNotNull(text("Claim what you have earned."),
                    if(ready>0) line("Ready to claim",ready) else null,hint("Click to open")),glow=ready>0)) { open(player,"claims") }
                add(entry(Material.BOOK,"Match results",listOf(text("Your recent public matches."),hint("Click to open")))) { open(player,"results") }
                add(entry(Material.OAK_SIGN,"How to earn",listOf(text("Score for your side in public matches."),
                    text("Allies don't count as opponents."),text("Private tests never count."),hint("Click for the full rules")))) {
                    player.closeInventory(); showEligibility(player)
                }
                val canStart = cfg().manualStart.enabled && player.hasStartTier()
                val arenaDescription = if (canStart) "See what's running or start an arena." else "Browse arenas and see what's running."
                add(entry(Material.BEACON,"Arenas",listOf(text(arenaDescription),hint("Click to open")))) {
                    val stillAllowed = canStart && cfg().manualStart.enabled && player.hasStartTier()
                    player.performCommand(if (stillAllowed) "ekoth gui" else "ekoth gui view")
                }
                add(entry(Material.CLOCK,"Schedule",listOf(text("When the next events start."),hint("Click to show in chat")))) {
                    player.closeInventory(); player.performCommand("ekoth schedule")
                }
                add(entry(Material.GOLD_INGOT,"Leaderboards",listOf(text("Top players and guilds by wins."),hint("Click to open")))) {
                    player.closeInventory(); player.performCommand("ekoth leaderboard")
                }
            }
            "results" -> {
                store.results(player.uniqueId,100).forEach { r ->
                    val (icon,state,color)=resultState(r.status,r.qualifying)
                    add(MenuEntry(icon,arenaName(r.arena).append(Component.text(" - $state",color)),listOf(
                        line("Played",playedAt(r.at)),line("Your scoring time",MenuStyle.duration(r.scoringSeconds)),
                        line("Counts toward challenges",if(r.qualifying) "Yes" else "No"))+wrap(r.detail)+hint("Click to see your rewards"))) { open(player,"claims",fromGuide=fromGuide) }
                }
                val progress=store.progress(player.uniqueId)
                add(MenuEntry(Material.EXPERIENCE_BOTTLE,Component.text("Challenge progress",MenuStyle.GOLD),
                    (progress?.map { line(LegacyCrownClaimPolicy.displayName(it.key) { MenuStyle.label(it.key) },"${it.value}%") } ?: listOf(text("Not tracked yet.")))+hint("Click to see challenges"))) { open(player,"challenges",fromGuide=fromGuide) }
            }
            "history" -> store.history(100).forEach { m ->
                add(MenuEntry(if(m.winner==null) Material.GRAY_DYE else Material.LIME_DYE,
                    arenaName(m.arena).append(Component.text(" - ${playedAt(m.at)}",MenuStyle.MUTED)),listOf(
                        line("Winner",winnerName(m.winner)),line("Result",MenuStyle.label(m.detail.substringBefore(';').ifBlank { "-" })),
                        hint("Click to print the full report")))) { player.closeInventory(); command(player,arrayOf("reports",m.id)) }
            }
            "claims" -> store.playerClaims(player.uniqueId).forEach { c ->
                val pending=c.status=="PENDING"
                val (statusText,statusColor)=claimStatus(c.status)
                val bundle = CosmeticTrack.describes(c)
                val prizes=if(c.kind==SummitRewards.KIND) SummitRewards.contents(c.value) else emptyList()
                add(MenuEntry(claimIcon(c.kind),Component.text(claimKind(c.kind),if(pending) MenuStyle.GOLD else MenuStyle.CREAM),listOfNotNull(
                    if(c.kind=="MONEY") line("Amount",java.math.BigDecimal.valueOf(c.amount,2).toPlainString()) else if(prizes.isNotEmpty()) line("Reward",if(c.value.startsWith("roll_")) "Victory roll" else MenuStyle.label(c.value))
                    else line("Reward",bundle?.title ?: MenuStyle.label(c.value)),
                    *prizes.map { text(it.label) }.toTypedArray(),
                    bundle?.let { text("Source: /koth challenges") },
                    bundle?.let { line("Kill animation", it.finisher) },
                    bundle?.let { line(it.secondaryType, it.secondary) },
                    bundle?.let { line(it.messageType, it.message) },
                    Component.text("Status: ",MenuStyle.MUTED).append(Component.text(statusText,statusColor)),
                    c.detail.takeIf { it.isNotBlank() }?.let(::text),
                    hint(when { c.kind=="CHOICE" && pending -> "Click to choose a package"; pending -> "Click to claim"; else -> "Click to check delivery" })),
                    glow=pending)) {
                    if(c.kind=="CHOICE" && pending) choose(player,c,0,index,fromGuide)
                    else { player.sendMessage(claims.redeem(player.uniqueId,c.id)); open(player,"claims",index,fromGuide) }
                }
            }
            else -> {
                val progress=store.progress(player.uniqueId)
                val policy = settings.policy()
                val rotation = if (policy.cosmeticTrack) activeObjectives(policy) else null
                val bundlesReady = !policy.cosmeticTrack || claims.definitionIssues(policy).isEmpty()
                val split = SummitRewards.active(policy)
                val back = { open(player, page, index, fromGuide) }
                policy.releaseChallenges.forEach { rule ->
                    val percent=progress?.get(rule.id)
                    val bundle = if (policy.cosmeticTrack) CosmeticTrack.describes(rule.tag) else null
                    add(MenuEntry(when { rule.exclusive -> Material.NETHER_STAR; rule.wins>=25 -> Material.DIAMOND_SWORD; else -> Material.IRON_SWORD },
                        Component.text(LegacyCrownClaimPolicy.displayName(rule.id) { bundle?.title ?: MenuStyle.label(rule.id) },MenuStyle.GOLD),listOfNotNull(
                            if (split) hint("Click to preview rewards") else null,
                            line("Progress",percent?.let { "$it%" } ?: "Not tracked yet"),Component.empty(),
                            line("Source",if (!SummitRewards.active(policy)) "Protected public KOTH wins"
                                else if (rule.id in SummitRewards.guildIds) "Guild KOTH contributor" else "Solo KOTH"),
                            *if(SummitRewards.active(policy)) SummitRewards.contents(rule.id).map { text(it.label) }.toTypedArray()
                                else emptyArray<Component>(),
                            SummitRewards.effects[rule.id]?.takeIf { SummitRewards.active(policy) }?.let { line("Unlock",it) },
                            line("Wins",rule.wins),line("Independent opponents",rule.opponents),
                            if (policy.cosmeticArenaScope == CosmeticTrack.ArenaScope.SHARED) line("Arenas","Any eligible arena")
                            else line("Different arenas",rule.arenas),
                            line("Separate UTC days",rule.days),line("Total scoring",MenuStyle.duration(rule.seconds)),
                            bundle?.let { line("Per win","${policy.contributionPercent}% share + ${policy.minimumScoringSeconds}s scoring") },
                            bundle?.let { line("Per win","${maxOf(policy.minimumOppositionSeconds, cfg().rewardProtection.minimumOppositionSeconds)}s opposition") },
                            bundle?.let { line("Tag",it.title) },
                            bundle?.let { line("Kill animation",it.finisher) },
                            bundle?.let { line(it.secondaryType,it.secondary) },
                            bundle?.let { line(it.messageType,it.message) },
                            bundle?.let { hint("/koth eligibility | /koth claims") },
                            if (!policy.enabled) text("Paused. No new challenge awards.")
                            else if (bundle != null && !bundlesReady) text("Collection offline. Claims are kept.")
                            else if(bundle != null && rotation != null) text(CosmeticTrack.availability(rule, rotation, cfg().rewardProtection.enabled, percent == 100))
                            else if(!rule.exclusive) text("Every player can earn this.")
                            else Component.text(when(store.exclusiveOwner(rule.id)) {
                                null -> "Only one player can ever earn this."
                                player.uniqueId -> "You earned this. No one else can."
                                else -> "Already earned by another player."
                            },MenuStyle.GOLD)),
                        glow=(percent ?: 0)>=100), if (split) ({ preview(player, rule, back) }) else null)
                }
                if (split) add(entry(Material.CHEST, "Victory roll", listOf(
                    text("One random prize per qualifying win."),
                    hint("Click for prizes, odds and win payouts")
                ))) { preview(player, null, back) }
            }
        }
        if(entries.isEmpty()) entries += when(page) {
            "claims" -> entry(Material.LIGHT_GRAY_DYE,"No rewards yet",listOf(text("Win qualifying public matches and challenges."),text("Challenges shows what to aim for.")))
            "results" -> entry(Material.LIGHT_GRAY_DYE,"No matches yet",listOf(text("Your public matches will appear here.")))
            else -> entry(Material.LIGHT_GRAY_DYE,"Nothing here yet",listOf(text("Ask staff if this feature is still being set up.")))
        }
        val title=when(page) { "home" -> "KOTH"; "claims" -> "Your KOTH rewards"; "results" -> "Your match results"; "history" -> "Match history"; else -> "KOTH challenges" }
        if (page != "home" && page != "history") {
            rewardsMenu(player, title, entries, actions, index,
                { open(player, page, it, fromGuide) },
                { if (fromGuide) rewardsGuide(player) else open(player, "home") },
                if (fromGuide) "Back to KOTH Rewards" else "Back to KOTH")
            return
        }
        menu(player,title,page=="history",entries,actions,index,
            { open(player,page,it) }, { if(page=="home") player.closeInventory() else open(player,"home") },
            if(page=="home") "Close" else "Back")
    }
    private fun choose(player:Player,c:ProgressionClaim,index:Int,claimsPage:Int,fromGuide:Boolean) {
        val options=store.options(c.id,player.uniqueId)
        rewardsMenu(player,"Choose a reward package",options.map { MenuEntry(Material.CHEST,Component.text(it,MenuStyle.GOLD),listOf(
                text("An equal share of this event's reward pool."),Component.text("You can't change this later.",MenuStyle.CORAL),hint("Click to choose"))) },
            options.indices.associateWith { i -> { confirmChoice(player,c,options[i],index,claimsPage,fromGuide) } },
            index, { choose(player,c,it,claimsPage,fromGuide) }, { open(player,"claims",claimsPage,fromGuide) },"Back to your rewards")
    }
    /** A permanent choice gets its own yes/no screen. */
    private fun confirmChoice(player:Player,c:ProgressionClaim,option:String,index:Int,claimsPage:Int,fromGuide:Boolean) {
        val actions=mapOf<Int,()->Unit>(
            CONFIRM_SLOT to {
                val chosen=store.choose(c.id,player.uniqueId,option)
                player.sendMessage(Component.text(if(chosen) "Package selected." else "That package is no longer available.",if(chosen) MenuStyle.GOLD else MenuStyle.CORAL))
                open(player,"claims",claimsPage,fromGuide)
            },
            BACK_SLOT to { choose(player,c,index,claimsPage,fromGuide) })
        val holder=ProgressionMenu(player.uniqueId,false,actions)
        holder.backing=Bukkit.createInventory(holder,27,MenuStyle.title("Choose $option?"))
        holder.backing.setItem(CONFIRM_SLOT,MenuStyle.item(Material.LIME_CONCRETE,Component.text("Choose $option",MenuStyle.GOLD),listOf(Component.text("This can't be changed later.",MenuStyle.CORAL))))
        holder.backing.setItem(BACK_SLOT,MenuStyle.item(Material.RED_CONCRETE,Component.text("Go back",MenuStyle.CORAL),listOf(text("Pick a different package."))))
        MenuStyle.fill(holder.backing)
        player.openInventory(holder.backing)
    }
    /** Rewards use the production 21-slot frame. The classic seven-button home and staff history stay compact. */
    private fun rewardsMenu(
        player: Player, title: String, entries: List<MenuEntry>, allActions: Map<Int, () -> Unit>,
        index: Int, next: (Int) -> Unit, back: () -> Unit, backName: String,
    ) {
        val pages = ProgressionLayout.pages(entries.size)
        val page = ProgressionLayout.page(index, entries.size)
        val visible = entries.drop(page * ProgressionLayout.slots.size).take(ProgressionLayout.slots.size)
        val actions = ProgressionLayout.actions(allActions, page, entries.size).toMutableMap()
        actions[45] = back
        if (page > 0) actions[47] = { next(page - 1) }
        if (page + 1 < pages) actions[51] = { next(page + 1) }
        actions[53] = { player.closeInventory() }
        fun tagsReady() = Bukkit.getPluginManager().getPlugin("EnthusiaTags")?.isEnabled == true
        if (tagsReady()) {
            actions[46] = { if (tagsReady()) player.performCommand("tags") }
            actions[52] = { if (tagsReady()) player.performCommand("rewards") }
        }
        val holder = ProgressionMenu(player.uniqueId, false, actions)
        val inventory = Bukkit.createInventory(holder, 54, MenuStyle.title(title))
        holder.backing = inventory
        fun button(slot: Int, icon: Material, name: String, lore: List<Component> = emptyList()) {
            inventory.setItem(slot, MenuStyle.item(icon, Component.text(name, MenuStyle.GOLD), lore))
        }
        button(4, Material.BOOK, title, listOf(text("Your KOTH progress and rewards.")))
        button(10, Material.KNOWLEDGE_BOOK, "Advancements", listOf(
            text("Open Minecraft Advancements (default L)."),
            text("Enthusia: below Guild Mastery.")))
        visible.forEachIndexed { offset, e ->
            inventory.setItem(ProgressionLayout.slots[offset], MenuStyle.item(e.icon, e.name, e.lore, e.glow))
        }
        button(45, Material.ARROW, backName)
        if (46 in actions) button(46, Material.NAME_TAG, "Tags")
        if (47 in actions) button(47, Material.ARROW, "Previous page")
        button(49, Material.PAPER, "Page ${page + 1} / $pages")
        if (51 in actions) button(51, Material.ARROW, "Next page")
        if (52 in actions) button(52, Material.CHEST, "Rewards")
        inventory.setItem(53, MenuStyle.item(Material.BARRIER, Component.text("Close", MenuStyle.CORAL)))
        MenuStyle.fill(inventory)
        player.openInventory(inventory)
    }
    /** Entries sit inside a one-slot border, seven to a row, with a footer row for page controls. */
    private fun menu(player:Player,title:String,staff:Boolean,entries:List<MenuEntry>,allActions:Map<Int,()->Unit>,index:Int,next:(Int)->Unit,back:()->Unit,backName:String) {
        val pages=((entries.size+PAGE_SIZE-1)/PAGE_SIZE).coerceAtLeast(1)
        val page=index.coerceIn(0,pages-1)
        val shown=entries.drop(page*PAGE_SIZE).take(PAGE_SIZE)
        val rows=(2+(shown.size+6)/7).coerceIn(3,6)
        val footer=(rows-1)*9
        val actions=mutableMapOf<Int,()->Unit>()
        val slots=shown.indices.map { 9*(1+it/7)+1+it%7 }
        shown.indices.forEach { i -> allActions[page*PAGE_SIZE+i]?.let { actions[slots[i]]=it } }
        if(page>0) actions[footer]={ next(page-1) }
        if(page+1<pages) actions[footer+8]={ next(page+1) }
        actions[footer+4]=back
        val tags=Bukkit.getPluginManager().getPlugin("EnthusiaTags")?.isEnabled==true
        if(tags) actions[footer+3]={ player.performCommand("rewards") }
        val holder=ProgressionMenu(player.uniqueId,staff,actions)
        holder.backing=Bukkit.createInventory(holder,rows*9,MenuStyle.title(if(pages>1) "$title (${page+1}/$pages)" else title))
        shown.forEachIndexed { i,e -> holder.backing.setItem(slots[i],MenuStyle.item(e.icon,e.name,e.lore,e.glow)) }
        if(page>0) holder.backing.setItem(footer,MenuStyle.item(Material.ARROW,Component.text("Previous page",MenuStyle.GOLD)))
        if(page+1<pages) holder.backing.setItem(footer+8,MenuStyle.item(Material.ARROW,Component.text("Next page",MenuStyle.GOLD)))
        holder.backing.setItem(footer+4,if(backName=="Close") MenuStyle.item(Material.BARRIER,Component.text("Close",MenuStyle.CORAL))
            else MenuStyle.item(Material.ARROW,Component.text(backName,MenuStyle.GOLD)))
        if(tags) holder.backing.setItem(footer+3,MenuStyle.item(Material.CHEST,Component.text("Open /rewards",MenuStyle.GOLD)))
        MenuStyle.fill(holder.backing)
        player.openInventory(holder.backing)
    }
    private fun entry(icon:Material,name:String,lore:List<Component>,glow:Boolean=false)=MenuEntry(icon,Component.text(name,MenuStyle.GOLD),lore,glow)
    private fun text(value:String)=MenuStyle.text(value)
    private fun hint(value:String)=MenuStyle.hint(value)
    private fun line(label:String,value:Any?)=MenuStyle.line(label,value)
    private fun arenaName(id:String)=(arenas()[id]?.name ?: id).arenaComponent()
    private fun playedAt(at:java.time.Instant)=PLAYED.format(at)
    private fun winnerName(winner:String?):String = when {
        winner==null -> "No winner"
        winner.startsWith("solo:") -> runCatching { java.util.UUID.fromString(winner.removePrefix("solo:")) }.getOrNull()
            ?.let { Bukkit.getOfflinePlayer(it).name } ?: winner.removePrefix("solo:")
        winner.startsWith("guild:") -> "Guild ${winner.removePrefix("guild:")}"
        else -> winner
    }
    /** Short word-wrapped lines; lore wider than about 40 characters runs off small screens. */
    private fun wrap(value:String,width:Int=40):List<Component> = value.split(' ').filter { it.isNotEmpty() }
        .fold(mutableListOf<String>()) { lines,word -> if(lines.isNotEmpty() && lines.last().length+word.length<width) lines[lines.size-1]="${lines.last()} $word" else lines.add(word); lines }
        .map(::text)
    private fun resultState(status:String,qualifying:Boolean):Triple<Material,String,net.kyori.adventure.text.format.TextColor> = when(status) {
        "HELD" -> Triple(Material.YELLOW_DYE,"Under review",MenuStyle.GOLD)
        "REJECTED" -> Triple(Material.RED_DYE,"Not counted",MenuStyle.CORAL)
        "APPROVED" -> if(qualifying) Triple(Material.LIME_DYE,"Counted",MenuStyle.GOLD) else Triple(Material.GRAY_DYE,"No credit",MenuStyle.MUTED)
        else -> Triple(Material.GRAY_DYE,"Older match",MenuStyle.MUTED)
    }
    private fun claimIcon(kind:String)=when(kind) { SummitRewards.KIND -> Material.CHEST; "MONEY" -> Material.GOLD_INGOT; "LORE" -> Material.ENCHANTED_BOOK; "CHOICE" -> Material.BUNDLE; else -> Material.PAPER }
    private fun claimKind(value:String)=when(value) { SummitRewards.KIND -> "Vanilla items"; CosmeticTrack.CLAIM_KIND -> "Tag + cosmetics"; "MONEY" -> "Coins"; "LORE" -> "Item"; "CHOICE" -> "Reward package"; else -> MenuStyle.label(value) }
    private fun claimStatus(value:String):Pair<String,net.kyori.adventure.text.format.TextColor> = when(value) {
        "PENDING" -> "Ready to claim" to MenuStyle.GOLD; "SENDING" -> "Being delivered" to MenuStyle.GOLD
        "QUEUED" -> "Queued for delivery" to MenuStyle.GOLD; "REVIEW" -> "Waiting for staff review" to MenuStyle.GOLD
        "PAID", "GRANTED", "DISPATCHED" -> "Delivered" to MenuStyle.MUTED; else -> MenuStyle.label(value) to MenuStyle.MUTED
    }
    private companion object {
        const val PAGE_SIZE=28
        const val CONFIRM_SLOT=11
        const val BACK_SLOT=15
        val PLAYED: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm 'UTC'", java.util.Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC)
    }
    @EventHandler fun click(event:InventoryClickEvent) {
        val holder=event.view.topInventory.holder as? ProgressionMenu ?: return
        event.isCancelled=true
        val player=event.whoClicked as? Player ?: return
        if(player.uniqueId!=holder.owner || (holder.staff && !player.hasPermission("enthusiakoth.admin"))) { player.closeInventory(); return }
        if(event.clickedInventory!=event.view.topInventory || !player.hasPermission("enthusiakoth.command")) return
        val action = when {
            event.isLeftClick -> holder.actions[event.rawSlot]
            event.click == org.bukkit.event.inventory.ClickType.RIGHT -> holder.rightPreviews[event.rawSlot]
            else -> null
        } ?: return
        plugin.server.scheduler.runTask(plugin,Runnable {
            if(plugin.isEnabled && player.isOnline && player.hasPermission("enthusiakoth.command") &&
                player.openInventory.topInventory.holder===holder && (!holder.staff || player.hasPermission("enthusiakoth.admin"))) action()
        })
    }
    @EventHandler fun drag(event:InventoryDragEvent) { if(event.view.topInventory.holder is ProgressionMenu) event.isCancelled=true }
    @EventHandler fun joined(event:GuildMemberJoinEvent) {
        service.membershipChanged(event.playerId)
        store.change(event.playerId,event.guildId,"JOIN")
        if(!store.hasVanguard(event.playerId)) return
        val player=Bukkit.getPlayer(event.playerId) ?: return
        val name=guilds.guildName(event.guildId) ?: return
        val message=vanguardMessage(player, name)
        guilds.onlineMembers(event.guildId).filter { it.canSee(player) }.forEach { it.sendMessage(message) }
    }
    @EventHandler fun removed(event:GuildMemberRemovedEvent) { service.membershipChanged(event.playerId); store.change(event.playerId,event.guildId,"REMOVE") }
    @EventHandler fun relation(event:GuildRelationChangeEvent) {
        service.relationChanged(); store.change(null,event.guild1,"RELATION:${event.guild2}"); store.change(null,event.guild2,"RELATION:${event.guild1}")
    }
}
