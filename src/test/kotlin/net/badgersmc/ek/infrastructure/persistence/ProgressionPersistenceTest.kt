package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.time.Instant
import java.util.UUID

class ProgressionPersistenceTest {
    @TempDir lateinit var directory:File
    private val at=Instant.parse("2026-10-08T12:00:00Z")
    private fun source()=SQLiteDataSource().apply { url="jdbc:sqlite:${File(directory,"progress.db")}" }
    private fun rule()=ChallengeRule("blade",1,1,1,1,120,"conqueror","signed_blade",true)
    private fun policy()=ProgressionPolicy(enabled=true,poolCents=101,challenges=listOf(rule()))

    @Test fun splitRewardsAreIndependentAndReplaySafe() {
        val ds=source()
        val cfg=SummitRewards.enable(CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED))
        val store=SqlProgressionStore(ds){ cfg }.apply { init() }
        val p=UUID.randomUUID()
        val q=UUID.randomUUID()
        val guild=cosmeticMatch(p,0).let { it.copy(contributions=it.contributions+MatchContribution(q,"guild:win",240,true)) }
        accept(ds,guild)
        repeat(2){store.complete(guild)}
        assertEquals(1,(store.claims(p)+store.claims(q)).count { it.kind=="VANILLA" && it.id.startsWith("event:") })
        for (id in listOf(p,q)) {
            assertEquals(setOf("united","koth_united"),store.claims(id).filter { it.id.startsWith("challenge:") }.map { it.value }.toSet())
            assertEquals(0,store.progress(id)!!["first_ascent"])
        }
        val side="solo:$p"
        val solo=cosmeticMatch(p,1).copy(winner=side,winnerSide=setOf(side),contributions=listOf(MatchContribution(p,side,432,true)))
        accept(ds,solo)
        repeat(2){store.complete(solo)}
        assertEquals(1,store.claims(p).count { it.value=="first_ascent" })
        assertEquals(8,store.claims(p).size+store.claims(q).size)
        val excluded=setOf("ELYTRA","DRAGON_EGG","NETHERITE_BLOCK")
        val keys=SummitRewards.milestones.keys+(0..99).map(SummitRewards::roll)
        for(key in keys) {
            val prizes=SummitRewards.contents(key)
            assertTrue(prizes.isNotEmpty() && prizes.all { it.item !in excluded && it.count > 0 })
        }
        assertEquals(12,cfg.releaseChallenges.size)
        assertEquals(listOf(25,20,15,12,10,8,5,3,2), (0..99).groupingBy { SummitRewards.roll(it) }.eachCount().values.toList())
    }

    @Test fun allSummitMilestonesAwardOnceAndPrivateMatchesGiveNothing() {
        val ds=source()
        val cfg=SummitRewards.enable(CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED))
        val store=SqlProgressionStore(ds){cfg}.apply { init() }
        val player=UUID.randomUUID()
        val guild=UUID.randomUUID()
        val privateMatch=cosmeticMatch(player,0).copy(source="PRIVATE")
        accept(ds,privateMatch)
        store.complete(privateMatch)
        assertTrue(store.claims(player).isEmpty())
        var celebrations=0
        store.onGuildVictory={ id,_,announce,owners ->
            if(id==guild && announce && player in owners) celebrations++
        }
        for(side in listOf("solo:$player","guild:$guild")) {
            for(index in 0..200) {
                val match=cosmeticMatch(player,index).copy(winner=side,winnerSide=setOf(side),
                    contributions=listOf(MatchContribution(player,side,432,true)))
                accept(ds,match)
                store.complete(match)
                if(index==199 && side.startsWith("guild:")) {
                    for(id in listOf("united","dynasty")) {
                        assertTrue(store.transition("challenge:$id:$player:tag",player,"PENDING","GRANTED"))
                    }
                }
                if(index==200) store.complete(match)
            }
        }
        assertEquals(1,celebrations)
        assertEquals(List(12){100},store.progress(player)!!.values.toList())
        ds.connection.use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT kind,value,id FROM koth_claims").use { r ->
                    val items=mutableListOf<String>()
                    val tags=mutableListOf<String>()
                    var rolls=0
                    while(r.next()) when {
                        r.getString(3).startsWith("event:") -> rolls++
                        r.getString(1)=="VANILLA" -> items.add(r.getString(2))
                        else -> tags.add(r.getString(2))
                    }
                    assertEquals(402,rolls)
                    assertEquals(SummitRewards.milestones.keys.sorted(),items.sorted())
                    assertEquals(cfg.releaseChallenges.map { it.tag }.sorted(),tags.sorted())
                }
            }
        }
    }

    private fun cosmeticMatch(player: UUID, index: Int): VerifiedMatch {
        val arena = "summit" + index % 3
        return match(player).copy(winner="guild:win", winnerSide=setOf("guild:win"),
            arena=arena, arenaIdentity=arena, opponents=setOf("guild:other" + index % 10),
            at=at.plusSeconds(86400L * index), contributions=listOf(MatchContribution(player,"guild:win",432,true)))
    }

    @Test fun advancementReceiptsRequireAnApprovedAwardAndConfirmedTagDelivery() {
        val ds = source()
        val player = UUID.randomUUID()
        val cfg = CosmeticTrack.optIn(ProgressionPolicy())
        val store = SqlProgressionStore(ds) { cfg }.apply { init() }
        val m = cosmeticMatch(player, 0)
        accept(ds, m)
        assertFalse(store.hasCosmeticHistory())
        assertTrue(store.cosmeticReceipts(player).isEmpty())
        store.complete(m)
        assertTrue(store.hasCosmeticHistory())
        assertEquals(mapOf("first_ascent" to false), store.cosmeticReceipts(player))
        val claim = store.playerClaims(player).single()
        assertTrue(store.transition(claim.id, player, "PENDING", "SENDING"))
        assertFalse(store.cosmeticReceipts(player).getValue("first_ascent"))
        assertTrue(store.transition(claim.id, player, "SENDING", "PENDING", "provider offline"))
        assertFalse(store.cosmeticReceipts(player).getValue("first_ascent"))
        assertTrue(store.transition(claim.id, player, "PENDING", "SENDING"))
        assertTrue(store.transition(claim.id, player, "SENDING", "GRANTED"))
        assertTrue(store.cosmeticReceipts(player).getValue("first_ascent"))
        assertTrue(store.cosmeticReceipts(UUID.randomUUID()).isEmpty())
        store.complete(m)
        fun fresh() = SqlProgressionStore(ds) { ProgressionPolicy() }.apply { init() }
        val offline = fresh()
        assertNull(offline.progress(player))
        assertEquals(mapOf("first_ascent" to true), offline.cosmeticReceipts(player))
        assertEquals("GRANTED", offline.claims(player).single().status)

        // Negative fixtures only. Never treat malformed, third-party or disputed history as an unlock.
        fun sql(query: String) { ds.connection.use { c -> c.createStatement().use { it.execute(query) } } }
        for (query in listOf(
            "UPDATE koth_claims SET kind='TAG'",
            "UPDATE koth_claims SET kind='KOTH_TAG',value='koth_veteran'",
            "UPDATE koth_claims SET value='koth_first_ascent',status='FAILED'",
            "UPDATE koth_match_decisions SET status='HELD'",
            "UPDATE koth_claims SET status='GRANTED'",
            "UPDATE koth_match_decisions SET status='REJECTED'",
            "UPDATE koth_reward_audit SET accepted=0",
            "UPDATE koth_match_decisions SET status='APPROVED'",
            "UPDATE koth_matches SET origin='PRIVATE_TEST'",
            "UPDATE koth_reward_audit SET accepted=1",
            "UPDATE koth_match_players SET eligible=0",
            "UPDATE koth_matches SET origin='SCHEDULED'",
        )) {
            sql(query)
            assertTrue(fresh().cosmeticReceipts(player).isEmpty(), query)
        }
    }

    @Test fun cosmeticTrackAwardsOnlyThreeOneTimeTagsAndSurvivesReplayAndRestart() {
        val ds = source()
        val cfg = CosmeticTrack.optIn(ProgressionPolicy(challenges = listOf(rule().copy(id="sovereign_crown"))))
        val store = SqlProgressionStore(ds) { cfg }; store.init()
        val p = UUID.randomUUID()
        repeat(25) { index ->
            val m = cosmeticMatch(p,index)
            accept(ds,m); store.complete(m); store.complete(m)
            val expected = when {
                index < 4 -> setOf("koth_first_ascent")
                index < 24 -> setOf("koth_first_ascent","koth_contender")
                else -> setOf("koth_first_ascent","koth_contender","koth_veteran")
            }
            assertEquals(expected,store.playerClaims(p).map { it.value }.toSet())
            assertEquals(expected, store.cosmeticReceipts(p).keys.map { "koth_$it" }.toSet())
            assertTrue(store.cosmeticReceipts(p).values.none { it })
        }
        val restarted=SqlProgressionStore(ds) { cfg }; restarted.init()
        assertEquals(3,restarted.playerClaims(p).size)
        val claimed = restarted.playerClaims(p).first()
        assertTrue(restarted.transition(claimed.id,p,"PENDING","SENDING"))
        val paused = SqlProgressionStore(ds) { ProgressionPolicy() }; paused.init()
        paused.recoverIdempotentClaims()
        assertEquals("PENDING", paused.playerClaims(p).single { it.id == claimed.id }.status)
        assertNotNull(CosmeticTrack.describes(paused.playerClaims(p).single { it.id == claimed.id }))
        assertTrue(restarted.claims(p).all { it.kind==CosmeticTrack.CLAIM_KIND && it.player==p && it.amount==1L })
        assertEquals(setOf("first_ascent","contender","veteran"),restarted.progress(p)!!.keys)
        assertNull(restarted.exclusiveOwner("sovereign_crown"))
    }

    @Test fun cosmeticTrackRejectsMissingOppositionAdminAndNonWinningOrUnderThresholdContributors() {
        val ds=source(); val cfg=CosmeticTrack.optIn(ProgressionPolicy())
        val store=SqlProgressionStore(ds) { cfg }; store.init()
        val p=UUID.randomUUID(); val base=cosmeticMatch(p,0)
        listOf(base.copy(source="ADMIN"),base.copy(source="PRIVATE_TEST"),base.copy(opponents=emptySet()),
            base.copy(opponents=setOf("guild:win")),base.copy(oppositionSeconds=119),base.copy(relationChanged=true),
            base.copy(contributions=listOf(MatchContribution(p,"guild:win",119,true))),
            base.copy(contributions=listOf(MatchContribution(p,"guild:enemy",250,true))),
            base.copy(contributions=listOf(MatchContribution(p,"guild:win",250,false)))).forEach {
            val m=it.copy(eventId=UUID.randomUUID())
            // The legacy profile may explicitly allow unopposed prizes; the cosmetic path never does.
            val legacy = SqlRewardProtectionStore(ds).also { it.init() }
            assertTrue(legacy.reserve(m.eventId,m.arena,setOf(m.winner!!),m.opponents,m.at,
                RewardProtectionConfig(requireOpposition=false,maximumRepeatedWins=0),"verified"))
            store.complete(m)
        }
        assertTrue(store.playerClaims(p).isEmpty())
        assertEquals(0,store.progress(p)!!["first_ascent"])
        val edge=base.copy(contributions=listOf(MatchContribution(p,"guild:win",120,true)))
        accept(ds,edge); store.complete(edge)
        assertEquals("koth_first_ascent",store.playerClaims(p).single().value)
    }

    @Test fun oneHillAndMixedFutureArenasBothEarnThreeUniqueClaimsWithoutBackfillOrRelocking() {
        val ds = source()
        val shared = CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED)
        val distinct = CosmeticTrack.optIn(ProgressionPolicy())
        for (onlyWinter in listOf(true, false)) {
            var profile = shared
            val store = SqlProgressionStore(ds) { profile }.apply { init() }
            val player = UUID.randomUUID()
            val expected = listOf("koth_first_ascent", "koth_contender", "koth_veteran")
            for (i in 0..24) {
                val hill = if (onlyWinter || i < 4) "koth2" else "next_hill_${i % 4}"
                val result = cosmeticMatch(player, i).copy(arena=hill, arenaIdentity=hill)
                accept(ds, result)
                store.complete(result)
                store.complete(result)
                val unlocked = when { i < 4 -> 1; i < 24 -> 2; else -> 3 }
                assertEquals(expected.take(unlocked).toSet(), store.playerClaims(player).map { it.value }.toSet())
                assertEquals(unlocked, store.playerClaims(player).size)
            }
            val claim = store.playerClaims(player).first()
            assertTrue(store.transition(claim.id, player, "PENDING", "SENDING"))
            assertTrue(store.transition(claim.id, player, "SENDING", "GRANTED"))
            val before = store.playerClaims(player)
            profile = distinct
            assertTrue(store.progress(player)!!.values.all { it == 100 })
            val cold = SqlProgressionStore(ds) { profile }.apply { init() }
            assertEquals(before, cold.playerClaims(player))
            assertEquals(2, cold.cosmeticReceipts(player).values.count { !it })
            assertEquals(1, cold.cosmeticReceipts(player).values.count { it })
            assertTrue(cold.playerClaims(UUID.randomUUID()).isEmpty())
        }
    }

    @Test fun switchingScopeDoesNotMintClaimsAndOneRepeatedOpponentOrDayNeverFinishesHigherTiers() {
        val ds = source()
        var profile = CosmeticTrack.optIn(ProgressionPolicy())
        val store = SqlProgressionStore(ds) { profile }.apply { init() }
        val players = List(3) { UUID.randomUUID() }
        players.forEachIndexed { group, player ->
            repeat(25) { i ->
                val base = cosmeticMatch(player, i)
                val match = base.copy(arena="koth2", arenaIdentity="koth2",
                    opponents=if (group == 1) setOf("guild:only") else base.opponents,
                    at=if (group == 2) at.plusSeconds(i * 900L) else base.at)
                accept(ds, match)
                store.complete(match)
            }
        }
        profile = CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED)
        assertEquals(99, store.progress(players[0])!!["veteran"])
        players.forEach { assertEquals(1, store.playerClaims(it).size) }
        assertTrue(store.progress(players[1])!!.getValue("contender") < 99)
        assertTrue(store.progress(players[2])!!.getValue("veteran") < 99)
        val next = cosmeticMatch(players[0],25).copy(arena="winter",arenaIdentity="winter")
        accept(ds,next)
        store.complete(next)
        assertEquals(3, store.playerClaims(players[0]).size)
    }

    @Test fun oneArenaCannotFinishEitherMultiArenaBundle() {
        val ds=source(); val cfg=CosmeticTrack.optIn(ProgressionPolicy())
        val store=SqlProgressionStore(ds) { cfg }; store.init()
        val player=UUID.randomUUID()
        repeat(25) { i ->
            val m=cosmeticMatch(player,i).copy(arena="same_hill",arenaIdentity="same_hill")
            accept(ds,m); store.complete(m)
        }
        assertEquals("koth_first_ascent",store.playerClaims(player).single().value)
        assertEquals(50,store.progress(player)!!["contender"])
        assertEquals(33,store.progress(player)!!["veteran"])
    }

    @Test fun cosmeticPolicyFreezesWithoutChangingOrdinarySnapshots() {
        val m=cosmeticMatch(UUID.randomUUID(),0)
        listOf(policy(), CosmeticTrack.optIn(ProgressionPolicy()),
            CosmeticTrack.optIn(ProgressionPolicy(), CosmeticTrack.ArenaScope.SHARED)).forEach { p ->
            assertEquals(m to p,MatchSnapshotCodec.decode(MatchSnapshotCodec.encode(m,p)))
        }
    }
    private fun match(player:UUID,others:List<MatchContribution> = emptyList())=VerifiedMatch(UUID.randomUUID(),"hill","capture","SCHEDULED",at,
        "guild:${UUID.randomUUID()}",setOf("guild:enemy"),listOf(MatchContribution(player,"guild:win",180,true))+others,120,false,"activity proof")
    private fun accept(ds:SQLiteDataSource,m:VerifiedMatch) { SqlRewardProtectionStore(ds).also { it.init() }.reserve(m.eventId,m.arena,
        setOf(m.winner!!),m.opponents,m.at,RewardProtectionConfig(maximumRepeatedWins=0),"verified") }
    @Test fun `Crown is held even with an enabled saved or frozen legacy definition`() {
        val ds=source(); val crown=rule().copy(id="sovereign_crown",tag="crown_tag",loreDefinition="crown_definition")
        val saved=policy().copy(challenges=listOf(rule(),crown))
        val store=SqlProgressionStore(ds) { saved }; store.init()
        val p=UUID.randomUUID(); val m=match(p); accept(ds,m); store.complete(m,saved)
        assertEquals(listOf("blade","sovereign_crown"),saved.challenges.map { it.id })
        assertEquals(mapOf("blade" to 100),store.progress(p))
        assertNull(store.exclusiveOwner("sovereign_crown"))
        assertTrue(store.claims(p).any { it.kind=="TAG" && it.value=="conqueror" })
        assertTrue(store.claims(p).none { it.id.startsWith("challenge:sovereign_crown:") })
    }
    @Test fun `hidden Crown claims keep their persisted state and do not consume ordinary history slots`() {
        val ds=source(); val store=SqlProgressionStore(ds,::policy); store.init()
        val p=UUID.randomUUID(); val earned=UUID.randomUUID()
        val tagId="challenge:sovereign_crown:$p:tag"
        val relicId="challenge:sovereign_crown:$p:relic"
        val earnedId="challenge:sovereign_crown:$earned:tag"
        val oldTagId="challenge:sovereign_crown:old-owner:tag"
        val oldRelicId="challenge:sovereign_crown:old-owner:relic"
        val nearMiss="challenge:sovereignXcrown:old-owner:tag"
        ds.connection.use { c ->
            c.prepareStatement("INSERT INTO koth_claims VALUES(?,?,?,?,1,?,?)").use { row ->
                fun add(id:String,player:UUID,kind:String,status:String,detail:String) {
                    row.setString(1,id); row.setString(2,player.toString()); row.setString(3,kind)
                    row.setString(4,"provider_value"); row.setString(5,status); row.setString(6,detail); row.addBatch()
                }
                repeat(200) { add("ordinary:$it",p,"TAG",if(it==0) "SENDING" else "PENDING","ordinary detail") }
                add(nearMiss,p,"TAG","SENDING","separate namespace")
                add(tagId,p,"TAG","PENDING","pending crown")
                add(relicId,p,"LORE","SENDING","uncertain crown")
                add(oldTagId,p,"TAG","SENDING","old uncertain tag")
                add(oldRelicId,p,"LORE","SENDING","old uncertain relic")
                add(earnedId,earned,"TAG","GRANTED","earned crown")
                row.executeBatch()
            }
        }
        val crownIds=setOf(tagId,relicId,oldTagId,oldRelicId)
        val held=store.claims(p).filter { it.id in crownIds }
        val granted=store.claims(earned).single()
        assertEquals(4,held.size)
        store.recoverIdempotentClaims()
        assertEquals(held,store.claims(p).filter { it.id in crownIds })
        assertEquals(granted,store.claims(earned).single())
        val visible=store.playerClaims(p)
        assertEquals(200,visible.size)
        assertTrue(visible.none { it.id in crownIds })
        assertEquals("PENDING",visible.single { it.id==nearMiss }.status)
        assertTrue(visible.any { it.id=="ordinary:1" })
        assertTrue(store.playerClaims(earned).isEmpty())
    }
    @Test fun `no authoritative acceptance yields no claims or challenge credit`() {
        val ds=source(); SqlRewardProtectionStore(ds).init(); val store=SqlProgressionStore(ds,::policy); store.init()
        val player=UUID.randomUUID(); store.complete(match(player))
        assertTrue(store.claims(player).isEmpty()); assertEquals(0,store.progress(player)!!["blade"])
    }
    @Test fun `exclusive ownership and all claims survive restart and duplicate completion`() {
        val ds=source(); val first=SqlProgressionStore(ds,::policy); first.init(); val p=UUID.randomUUID(); val m=match(p); accept(ds,m)
        first.complete(m); first.complete(m)
        assertEquals(3,first.claims(p).size); assertEquals(p,first.exclusiveOwner("blade"))
        val next=SqlProgressionStore(ds,::policy); next.init(); val other=UUID.randomUUID(); val later=match(other); accept(ds,later); next.complete(later)
        assertEquals(p,next.exclusiveOwner("blade")); assertEquals(0,next.claims(other).count { it.kind=="LORE" })
        assertEquals(100,next.progress(p)!!["blade"]); assertEquals(100,next.progress(other)!!["blade"])
    }
    @Test fun `one fixed pool is divided without online guild or account multiplication`() {
        val ds=source(); val store=SqlProgressionStore(ds,::policy); store.init(); val a=UUID.randomUUID(); val b=UUID.randomUUID(); val excluded=UUID.randomUUID()
        val m=match(a,listOf(MatchContribution(b,"guild:win",120,true),MatchContribution(excluded,"guild:win",500,false))); accept(ds,m); store.complete(m)
        assertEquals(101, (store.claims(a)+store.claims(b)).filter { it.kind=="MONEY" }.sumOf { it.amount })
        assertTrue(store.claims(excluded).isEmpty())
        assertEquals(51,store.claims(a).single { it.kind=="MONEY" }.amount)
    }
    @Test fun `admin private insufficient opposition and relation change never award`() {
        val ds=source(); val store=SqlProgressionStore(ds,::policy); store.init()
        val base=match(UUID.randomUUID())
        listOf(base.copy(source="ADMIN"),base.copy(source="PRIVATE_TEST"),base.copy(oppositionSeconds=119),base.copy(relationChanged=true)).forEach {
            val m=it.copy(eventId=UUID.randomUUID()); accept(ds,m); store.complete(m)
        }
        assertTrue(store.claims(base.contributions.single().player).isEmpty()); assertNull(store.exclusiveOwner("blade"))
    }
    @Test fun `package choice is owned frozen atomic and immutable`() {
        val ds=source(); var cfg=policy().copy(packageUnits=2,packages=listOf(RewardPackage("a",101,"parcel_a",2),RewardPackage("b",101,"parcel_b",2)))
        val store=SqlProgressionStore(ds,{cfg}); store.init(); val player=UUID.randomUUID(); val m=match(player); accept(ds,m); store.complete(m)
        val choice=store.claims(player).single { it.kind=="CHOICE" }
        cfg=policy()
        assertFalse(store.choose(choice.id,UUID.randomUUID(),"a")); assertFalse(store.choose(choice.id,player,"injected"))
        assertTrue(store.choose(choice.id,player,"b")); assertFalse(store.choose(choice.id,player,"a"))
        assertEquals(2,store.claims(player).count { it.value=="parcel_b" }); assertEquals(101,store.claims(player).single { it.kind=="MONEY" }.amount)
    }
    @Test fun `recovery reuses idempotent claim IDs but never replays uncertain money`() {
        val ds=source(); val store=SqlProgressionStore(ds,::policy); store.init(); val p=UUID.randomUUID(); val m=match(p); accept(ds,m); store.complete(m)
        val relic=store.claims(p).single { it.kind=="LORE" }; val money=store.claims(p).single { it.kind=="MONEY" }
        assertTrue(store.transition(relic.id,p,"PENDING","SENDING")); assertTrue(store.transition(money.id,p,"PENDING","REVIEW"))
        assertFalse(store.transition(money.id,p,"PENDING","REVIEW"))
        val restarted=SqlProgressionStore(ds,::policy); restarted.init(); restarted.recoverIdempotentClaims()
        assertEquals("PENDING",restarted.claims(p).single { it.id==relic.id }.status)
        assertEquals("REVIEW",restarted.claims(p).single { it.id==money.id }.status)
    }
    @Test fun `observed roster gate rejects unknown and recent membership history`() {
        val ds=source(); val cfg=policy().copy(minimumRosterAgeSeconds=3600); val store=SqlProgressionStore(ds,{cfg}); store.init()
        val unknown=UUID.randomUUID(); val recent=UUID.randomUUID(); val old=UUID.randomUUID()
        store.change(recent,UUID.randomUUID(),"JOIN",at.minusSeconds(3599)); store.change(old,UUID.randomUUID(),"JOIN",at.minusSeconds(3600))
        listOf(unknown,recent,old).forEach { val m=match(it); accept(ds,m); store.complete(m) }
        assertTrue(store.claims(unknown).isEmpty()); assertTrue(store.claims(recent).isEmpty()); assertFalse(store.claims(old).isEmpty())
    }
    @Test fun `repeated allied representatives count as a single opposing side across matches`() {
        val ds=source(); val cfg=policy().copy(challenges=listOf(rule().copy(opponents=2))); val store=SqlProgressionStore(ds,{cfg}); store.init()
        val p=UUID.randomUUID()
        listOf(setOf("guild:a,guild:b"),setOf("guild:b,guild:c")).forEach { sides -> val m=match(p).copy(opponents=sides); accept(ds,m); store.complete(m) }
        assertNull(store.exclusiveOwner("blade")); assertEquals(50,store.progress(p)!!["blade"])
        val m=match(p).copy(opponents=setOf("guild:unrelated")); accept(ds,m); store.complete(m); assertEquals(p,store.exclusiveOwner("blade"))
    }
    @Test fun `independent concurrent stores allocate only one lifetime owner`() {
        val ds=source(); val stores=listOf(SqlProgressionStore(ds,::policy),SqlProgressionStore(ds,::policy)); stores.forEach { it.init() }
        val matches=listOf(match(UUID.randomUUID()),match(UUID.randomUUID())); matches.forEach { accept(ds,it) }
        val executor=java.util.concurrent.Executors.newFixedThreadPool(2)
        try { stores.indices.map { i -> executor.submit { stores[i].complete(matches[i]) } }.forEach { it.get() } }
        finally { executor.shutdownNow() }
        assertEquals(1,matches.sumOf { stores[0].claims(it.contributions.single().player).count { c -> c.kind=="LORE" } })
    }
    @Test fun `disabled policy cannot award or expose active progress`() {
        val ds=source(); val store=SqlProgressionStore(ds,{ProgressionPolicy()}); store.init(); val m=match(UUID.randomUUID()); accept(ds,m); store.complete(m)
        assertTrue(store.history().isEmpty()); assertNull(store.progress(m.contributions.single().player))
    }
    @Test fun `blank exclusive templates cannot consume lifetime ownership`() {
        val ds=source(); val cfg=policy().copy(challenges=listOf(rule().copy(loreDefinition=""))); val store=SqlProgressionStore(ds,{cfg}); store.init()
        val p=UUID.randomUUID(); val m=match(p); accept(ds,m); store.complete(m)
        assertNull(store.exclusiveOwner("blade")); assertEquals(99,store.progress(p)!!["blade"])
    }
    @Test fun `staff reconciliation requires uncertain existing claim and cannot transfer ownership`() {
        val ds=source(); val store=SqlProgressionStore(ds,::policy); store.init(); val p=UUID.randomUUID(); val m=match(p); accept(ds,m); store.complete(m)
        val money=store.claims(p).single { it.kind=="MONEY" }; val relic=store.claims(p).single { it.kind=="LORE" }
        assertFalse(store.reconcile(money.id,"staff",false,"not reserved"))
        store.transition(money.id,p,"PENDING","REVIEW")
        assertThrows(IllegalArgumentException::class.java) { store.reconcile(money.id,"staff",false,"") }
        assertTrue(store.reconcile(money.id,"staff",false,"Provider confirms unpaid")); assertFalse(store.reconcile(relic.id,"staff",false,"cannot create relic"))
        assertEquals(p,store.exclusiveOwner("blade"))
    }
}
