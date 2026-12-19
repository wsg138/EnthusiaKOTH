package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.application.CosmeticTrack
import net.badgersmc.ek.application.SummitRewards
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.EnchantmentStorageMeta
import org.bukkit.enchantments.Enchantment
import net.badgersmc.ek.application.PlayerEconomy
import net.badgersmc.ek.application.ProgressionClaim
import net.badgersmc.ek.application.LegacyCrownClaimPolicy
import net.badgersmc.ek.infrastructure.persistence.SqlProgressionStore
import net.enthusia.loreitems.api.v1.LoreItemsServiceV1
import net.enthusia.loreitems.api.v1.LoreDeliveryStatus
import org.enthusia.tags.TagService
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Idempotent providers retry original IDs. Non-idempotent providers reserve REVIEW before dispatch. */
class ProgressionClaims(private val plugin: JavaPlugin, private val store: SqlProgressionStore, private val economy: PlayerEconomy) {
    private val definitionReadiness = LoreDefinitionReadiness()
    fun clearReadiness() = definitionReadiness.clear()
    init { store.recoverIdempotentClaims() }
    fun loreAvailable(): Boolean = runCatching { Bukkit.getServicesManager().load(LoreItemsServiceV1::class.java) != null }.getOrDefault(false)
    fun tagsAvailable(): Boolean = runCatching { Bukkit.getServicesManager().load(TagService::class.java) != null }.getOrDefault(false)
    fun definitionIssues(policy: net.badgersmc.ek.application.ProgressionPolicy): List<String> = buildList {
        val definitions=(policy.releaseChallenges.map { it.loreDefinition }+policy.packages.map { it.loreDefinition }).filter(String::isNotBlank).distinct()
        val lore = runCatching { Bukkit.getServicesManager().load(LoreItemsServiceV1::class.java) }.getOrNull()
        addAll(definitionReadiness.issues(lore, definitions))
        val tags=policy.releaseChallenges.map { it.tag }.filter(String::isNotBlank).distinct()
        if (tags.isNotEmpty()) {
            val provider=runCatching { Bukkit.getServicesManager().load(TagService::class.java) }.getOrNull()
            tags.forEach { id ->
                val exists=if (policy.cosmeticTrack) completeBundle(provider, id) else runCatching {
                    val registry=provider?.javaClass?.getMethod("getRegistry")?.invoke(provider)
                    registry?.javaClass?.getMethod("get",String::class.java)?.invoke(registry,id)!=null
                }.getOrDefault(false)
                if (!exists) add("Tag definition unavailable or unverifiable: $id")
            }
        }
    }
    fun redeem(player: UUID, claimId: String): String {
        val claim = store.playerClaims(player).firstOrNull { it.id == claimId } ?: return "Claim unavailable."
        if (LegacyCrownClaimPolicy.isDeferredClaim(claim)) return "Claim unavailable."
        if (claim.status != "PENDING") return "Claim status: ${claim.status}."
        return when (claim.kind) {
            "MONEY" -> {
                if (Bukkit.getPlayer(player) == null) return "Reconnect to claim currency."
                if (!store.transition(claim.id,player,"PENDING","REVIEW","Reserved before external payout; do not automatically replay")) return "Claim already reserved."
                if (runCatching { economy.deposit(player,claim.amount / 100.0) }.getOrDefault(false)) {
                    store.transition(claim.id,player,"REVIEW","PAID"); "Currency paid."
                } else "Payout uncertain or rejected; staff reconciliation required."
            }
            SummitRewards.KIND -> deliverItems(claim)
            "LORE" -> queueLore(claim)
            "TAG", CosmeticTrack.CLAIM_KIND -> queueTag(claim)
            "CHOICE" -> "Choose a package in /ekoth claims."
            else -> "Staff-managed claim."
        }
    }
    private fun deliverItems(claim: ProgressionClaim): String {
        check(Bukkit.isPrimaryThread())
        val player = Bukkit.getPlayer(claim.player) ?: return "Reconnect to claim items."
        val items = SummitRewards.contents(claim.value).flatMap(::prizeStacks)
        if (items.isEmpty()) return "Unknown reward. Claim retained."
        val inventory = player.inventory
        val contents = inventory.storageContents
        val slots = contents.indices.filter { contents[it]?.type?.isAir != false }
        if (slots.size < items.size) return "Make room for ${items.size} empty inventory slots. Claim retained."
        items.forEachIndexed { i,item -> contents[slots[i]]=item }
        if (!store.transition(claim.id,claim.player,"PENDING","REVIEW","Reserved before inventory delivery"))
            return "Claim already reserved."
        return runCatching {
            inventory.storageContents=contents
            player.saveData()
            check(store.transition(claim.id,claim.player,"REVIEW","GRANTED"))
            "Items delivered."
        }.getOrElse {
            plugin.logger.severe("Item claim ${claim.id} requires manual review: ${it.message}")
            "Delivery uncertain. Staff review required."
        }
    }

    private fun queueLore(c: ProgressionClaim): String {
        val service = runCatching { Bukkit.getServicesManager().load(LoreItemsServiceV1::class.java) }.getOrNull() ?: return "LoreItems unavailable; claim retained."
        if (!store.transition(c.id,c.player,"PENDING","SENDING")) return "Claim already reserved."
        try {
            service.queueDelivery(c.value,c.player,c.id).toCompletableFuture().orTimeout(10,TimeUnit.SECONDS).whenComplete { result,error ->
                finish(c, error == null && result != null && result.externalOperationId() == c.id &&
                    result.status() in setOf(LoreDeliveryStatus.ACCEPTED_QUEUED,LoreDeliveryStatus.ALREADY_ACCEPTED),
                    "QUEUED", result?.detail() ?: "Provider timeout; retry original operation id")
            }
        } catch (error: Throwable) { finish(c,false,"QUEUED",error.message ?: "Provider failure") }
        return "Delivery requested; queue acceptance is not physical delivery."
    }
    // Older providers and custom same-name tags must leave these claims pending, not consume them.
    private fun completeBundle(provider: TagService?, id: String): Boolean =
        runCatching { provider?.kothBundleAvailable(id) == true }.getOrDefault(false)

    private fun queueTag(c: ProgressionClaim): String {
        val service = runCatching { Bukkit.getServicesManager().load(TagService::class.java) }.getOrNull() ?: return "Tags unavailable; claim retained."
        if (c.kind == CosmeticTrack.CLAIM_KIND &&
            (!SummitRewards.validTag(c) && CosmeticTrack.describes(c) == null || !completeBundle(service,c.value))) {
            return "KOTH collection unavailable; claim retained."
        }
        if (!store.transition(c.id,c.player,"PENDING","SENDING")) return "Claim already reserved."
        try {
            service.grantTagPersisted(c.player,c.value).orTimeout(10,TimeUnit.SECONDS).whenComplete { accepted,error ->
                finish(c,error == null && accepted == true,"GRANTED","Tag grant must persist")
            }
        } catch(error:Throwable) { finish(c,false,"GRANTED",error.message ?: "Provider failure") }
        return "Tag grant requested."
    }
    private fun finish(c:ProgressionClaim,accepted:Boolean,status:String,detail:String) {
        if (plugin.isEnabled) Bukkit.getScheduler().runTask(plugin,Runnable {
            runCatching { store.transition(c.id,c.player,"SENDING",if(accepted) status else "PENDING",detail) }
                .onFailure { plugin.logger.severe("Claim ${c.id} persistence failed: ${it.message}") }
        })
    }
    fun dispatchGuildClaims() {
        store.pendingGuildClaims().forEach { c ->
            if(store.transition(c.id,c.player,"PENDING","REVIEW","Guild XP dispatch reserved; reconcile any uncertain result")) {
                if(runCatching { Bukkit.dispatchCommand(Bukkit.getConsoleSender(),c.value) }.getOrDefault(false))
                    store.transition(c.id,c.player,"REVIEW","DISPATCHED","Command accepted; XP amount requires companion verification")
            }
        }
    }
}

internal fun prizeStacks(prize: SummitRewards.Prize): List<ItemStack> {
    val book = when (prize.item) {
        "WIND_BURST" -> Enchantment.WIND_BURST
        "SWIFT_SNEAK" -> Enchantment.SWIFT_SNEAK
        else -> null
    }
    return if (book != null) List(prize.count) {
        ItemStack(Material.ENCHANTED_BOOK).apply {
            val meta = itemMeta as EnchantmentStorageMeta
            check(meta.addStoredEnchant(book,3,false))
            itemMeta = meta
        }
    } else {
        val type = Material.valueOf(prize.item)
        (0 until prize.count step type.maxStackSize).map { start ->
            ItemStack(type, minOf(prize.count-start,type.maxStackSize))
        }
    }
}
