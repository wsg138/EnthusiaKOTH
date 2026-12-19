package net.badgersmc.ek.application

/** Immutable item keys are persisted in claims. Keep old keys redeemable when changing future prizes. */
object SummitRewards {
    const val KIND = "VANILLA"
    data class Prize(val item: String, val count: Int = 1) {
        val label get() = "$count x " + when(item) {
            "SWIFT_SNEAK","WIND_BURST" -> item.lowercase().replace('_',' ') + " III book"
            else -> item.lowercase().replace('_',' ')
        }
    }
    private fun p(item:String, n:Int=1) = Prize(item,n)
    private fun ingots(n:Int) = p("NETHERITE_INGOT",n)
    private fun apples(n:Int) = p("ENCHANTED_GOLDEN_APPLE",n)
    private val trim = p("SILENCE_ARMOR_TRIM_SMITHING_TEMPLATE")
    private val swift = p("SWIFT_SNEAK")
    private val wind = p("WIND_BURST")
    private val totem = p("TOTEM_OF_UNDYING")
    private val beacon = p("BEACON")
    val milestones = linkedMapOf(
        "first_ascent" to listOf(totem,p("GOLDEN_APPLE",8),p("EXPERIENCE_BOTTLE",32)),
        "contender" to listOf(ingots(2),apples(1),p("SHULKER_BOX",2)),
        "veteran" to listOf(ingots(4),apples(3),swift),
        "hillbreaker" to listOf(beacon,trim,apples(5)),
        "sovereign" to listOf(ingots(5),apples(8),wind),
        "king_of_the_hill" to listOf(ingots(8),p("BEACON",3),apples(16),wind.copy(count=2)),
        "united" to listOf(totem,p("GOLDEN_APPLE",4),p("EXPERIENCE_BOTTLE",16)),
        "vanguard" to listOf(ingots(1),apples(1),p("SHULKER_BOX")),
        "warbound" to listOf(ingots(2),apples(2),swift),
        "conqueror" to listOf(beacon,ingots(4),apples(3)),
        "dominion" to listOf(ingots(4),trim,apples(5)),
        "dynasty" to listOf(ingots(6),p("BEACON",2),apples(10),wind)
    )
    private val chances = listOf(25,20,15,12,10,8,5,3,2)
    private val prizes = listOf(p("GOLDEN_APPLE",16),p("EXPERIENCE_BOTTLE",64),totem.copy(count=2),
        ingots(1),p("SHULKER_BOX",2),apples(1),p("NETHERITE_UPGRADE_SMITHING_TEMPLATE"),beacon,swift)
    val victoryPreview = prizes.zip(chances)

    fun roll(percentile:Int):String {
        require(percentile in 0..99)
        var remaining=percentile
        for ((i,chance) in chances.withIndex()) {
            if (remaining < chance) return "roll_v1_$i"
            remaining-=chance
        }
        error("Incomplete victory roll")
    }
    fun contents(key:String):List<Prize> = milestones[key] ?: prizes.indices.firstOrNull { key=="roll_v1_$it" }
        ?.let { listOf(prizes[it]) }.orEmpty()

    fun validTag(claim:ProgressionClaim) = extra.any {
        claim.value==it.tag && claim.id=="challenge:${it.id}:${claim.player}:tag"
    }
    val effects = mapOf("hillbreaker" to "Volcanic", "king_of_the_hill" to "Golden Victory",
        "warbound" to "Crimson Slash", "united" to "Guild victory announcement",
        "vanguard" to "Guild join message", "dynasty" to "Dynasty Ascension")
    fun previewEffects(rule: ChallengeRule): List<String> {
        val bundle = CosmeticTrack.describes(rule.tag)
        return if (bundle != null) listOf(bundle.finisher, bundle.secondary, bundle.message)
            else listOfNotNull(effects[rule.id])
    }

    val guildIds = milestones.keys.drop(6).toSet()
    val extra = milestones.keys.drop(3).mapIndexed { index,id ->
        val wins=listOf(1,5,25,50,100,200)[(index+3)%6]
        ChallengeRule(id,wins,1,1,1,120L*wins,"koth_$id")
    }
    // The frozen policy codec already serializes the complete validated challenge list.
    fun active(policy:ProgressionPolicy) = policy.cosmeticTrack && policy.releaseChallenges.size==12
    fun enable(policy:ProgressionPolicy):ProgressionPolicy {
        require(policy.cosmeticTrack)
        return policy.copy(challenges=policy.challenges+extra).also { it.validate() }
    }
}
