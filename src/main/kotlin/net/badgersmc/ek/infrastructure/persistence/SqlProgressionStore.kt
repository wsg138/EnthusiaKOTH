package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.api.KothProgressionV1
import net.badgersmc.ek.application.*
import java.sql.Connection
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import javax.sql.DataSource

/** Own database only. Acceptance is checked against the protected outcome ledger. */
class SqlProgressionStore(private val source: DataSource, private val policy: () -> ProgressionPolicy) :
    MatchProgressionSink, KothProgressionV1 {
    // Match the reserved prefix and kind/suffix, including historical noncanonical owner components.
    // substr is literal; LIKE would treat the underscore in the challenge ID as a wildcard.
    private val notDeferredCrownClaim = """NOT (substr(id,1,?)=? AND
        ((kind='TAG' AND substr(id,-4)=':tag') OR (kind='LORE' AND substr(id,-6)=':relic')))"""
    private fun java.sql.PreparedStatement.bindDeferredCrownPrefix(start:Int) {
        val prefix=LegacyCrownClaimPolicy.CLAIM_PREFIX
        setInt(start,prefix.length)
        setString(start+1,prefix)
    }
    private data class Cached(val policy:ProgressionPolicy,val revision:Long,val value:Map<String,Int>)
    private val revision=java.util.concurrent.atomic.AtomicLong()
    private val cosmetics = KothCosmeticReceipts(source)
    internal fun hasCosmeticHistory() = cosmetics.hasHistory(revision.get())
    internal fun cosmeticReceipts(player: UUID) = cosmetics.read(player, revision.get())
    private val progressCache=object:LinkedHashMap<UUID,Cached>(512,0.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<UUID,Cached>?) = size>512
    }
    fun init() = source.connection.use { c -> c.createStatement().use { s ->
        s.execute("CREATE TABLE IF NOT EXISTS koth_matches(id TEXT PRIMARY KEY,arena TEXT,family TEXT,origin TEXT,at INTEGER,winner TEXT,detail TEXT)")
        s.execute("CREATE TABLE IF NOT EXISTS koth_match_players(event TEXT,player TEXT,guild TEXT,seconds INTEGER,eligible INTEGER,PRIMARY KEY(event,player))")
        s.execute("CREATE INDEX IF NOT EXISTS koth_match_player ON koth_match_players(player)")
        s.execute("CREATE TABLE IF NOT EXISTS koth_match_sides(event TEXT,side TEXT,PRIMARY KEY(event,side))")
        s.execute("CREATE TABLE IF NOT EXISTS koth_challenge_awards(player TEXT,challenge TEXT,at INTEGER,event TEXT,PRIMARY KEY(player,challenge))")
        s.execute("CREATE TABLE IF NOT EXISTS koth_exclusive_owners(reward TEXT PRIMARY KEY,player TEXT NOT NULL,event TEXT NOT NULL,at INTEGER NOT NULL)")
        s.execute("CREATE TABLE IF NOT EXISTS koth_claims(id TEXT PRIMARY KEY,player TEXT,kind TEXT,value TEXT,amount INTEGER,status TEXT,detail TEXT)")
        s.execute("CREATE INDEX IF NOT EXISTS koth_claim_player ON koth_claims(player,status)")
        s.execute("CREATE TABLE IF NOT EXISTS koth_package_options(claim TEXT,package TEXT,cents INTEGER,definition TEXT,units INTEGER,PRIMARY KEY(claim,package))")
        s.execute("CREATE TABLE IF NOT EXISTS koth_guild_changes(id INTEGER PRIMARY KEY AUTOINCREMENT,at INTEGER,player TEXT,guild TEXT,kind TEXT)")
        s.execute("CREATE INDEX IF NOT EXISTS koth_guild_change_player ON koth_guild_changes(player,at)")
        s.execute("CREATE TABLE IF NOT EXISTS koth_claim_reviews(id INTEGER PRIMARY KEY AUTOINCREMENT,claim TEXT,actor TEXT,at INTEGER,action TEXT,reason TEXT)")
    }; SqlMatchIntegrity.init(c) }

    internal var onGuildVictory: ((UUID,String,Boolean,Set<UUID>)->Unit)? = null

    override fun complete(match: VerifiedMatch) = complete(match, policy())

    override fun complete(match: VerifiedMatch, frozenPolicy: ProgressionPolicy) {
        require(match.contributions.size <= 2048 && match.opponents.size <= 2048)
        val cfg = frozenPolicy.also { it.validate() }
        if (!cfg.enabled) return
        var victory:UUID?=null
        var announce=false
        var champions=emptySet<UUID>()
        transaction { c ->
            // Verify acceptance in the authoritative ledger, never trust a Bukkit event.
            val accepted = c.prepareStatement("SELECT accepted FROM koth_reward_audit WHERE event_id=? AND arena=?").use { s ->
                s.setString(1, match.eventId.toString()); s.setString(2, match.arena)
                s.executeQuery().use { it.next() && it.getInt(1) == 1 }
            }
            val independent = !cfg.cosmeticTrack || (match.opponents.isNotEmpty() && match.opponents.all { side ->
                side.split(',').all { it.isNotBlank() && it != match.winner && it !in match.winnerSide }
            })
            val valid = independent && (!cfg.integrity.requireContest || cfg.integrity.contested(match.evidence)) && accepted && match.winner != null && match.source in setOf("SCHEDULED", "PLAYER_COMMAND", "GUI", "FLARE") &&
                !match.relationChanged && match.oppositionSeconds >= cfg.minimumOppositionSeconds
            val note = if (valid) "VERIFIED; ${match.detail}" else "NO_CHALLENGE_CREDIT; ${match.detail}"
            val recipients = match.contributions.filter { it.eligible && it.seconds >= cfg.minimumScoringSeconds &&
                (!cfg.cosmeticTrack || it.guild == match.winner) &&
                (cfg.minimumRosterAgeSeconds == 0L || rosterAge(c, it.player, match.at)?.let { age -> age >= cfg.minimumRosterAgeSeconds } == true)
            }.distinctBy { it.player }
            val frozen = match.copy(detail=match.detail.take(16000),contributions=match.contributions.distinctBy { it.player }.map { entry -> entry.copy(eligible=valid && recipients.any { it.player==entry.player }) })
            val flags = SqlMatchIntegrity.flags(c,frozen,cfg)
            val held = valid && cfg.integrity.holdSuspicious && flags.isNotEmpty()
            val eligibleIds = recipients.map { it.player }.toSet()
            val inserted = c.prepareStatement("INSERT OR IGNORE INTO koth_matches VALUES(?,?,?,?,?,?,?)").use { s ->
                s.setString(1, match.eventId.toString()); s.setString(2, match.arena); s.setString(3, match.family)
                s.setString(4, match.source); s.setLong(5, match.at.toEpochMilli()); s.setString(6, match.winner)
                s.setString(7, note.take(16000)); s.executeUpdate() == 1
            }
            if (!inserted) return@transaction
            c.prepareStatement("INSERT INTO koth_match_players VALUES(?,?,?,?,?)").use { s ->
                match.contributions.distinctBy { it.player }.forEach { p ->
                    s.setString(1, match.eventId.toString()); s.setString(2, p.player.toString()); s.setString(3, p.guild)
                    s.setLong(4, p.seconds); s.setInt(5, if (valid && !held && p.player in eligibleIds) 1 else 0)
                    s.addBatch()
                }; s.executeBatch()
            }
            c.prepareStatement("INSERT INTO koth_match_sides VALUES(?,?)").use { s ->
                match.opponents.forEach { s.setString(1, match.eventId.toString()); s.setString(2, it); s.addBatch() }; s.executeBatch()
            }
            if (!valid) {
                SqlMatchIntegrity.record(c,frozen,cfg,"REJECTED",flags)
                return@transaction
            }
            SqlMatchIntegrity.record(c,frozen,cfg,if(held) "HELD" else "APPROVED",flags)
            if(held) return@transaction
            award(c,frozen,cfg,recipients)
            if(SummitRewards.active(cfg) && match.winner?.startsWith("guild:")==true && recipients.isNotEmpty()) {
                announce=recipients.any { owns(c,it.player,"united") }
                champions=recipients.map { it.player }.filter { owns(c,it,"dynasty") }.toSet()
                victory=runCatching { UUID.fromString(match.winner.substringAfter(':')) }.getOrNull()
            }
        }
        revision.incrementAndGet()
        if (announce || champions.isNotEmpty()) victory?.let {
            runCatching { onGuildVictory?.invoke(it,match.arena,announce,champions) }
        }
    }

    private fun owns(c:Connection, player:UUID, id:String):Boolean =
        c.prepareStatement("SELECT 1 FROM koth_claims WHERE id=? AND player=? AND kind='KOTH_TAG' AND value=? AND status='GRANTED'").use {
            it.setString(1,"challenge:$id:$player:tag")
            it.setString(2,player.toString())
            it.setString(3,"koth_$id")
            it.executeQuery().use { result -> result.next() }
        }

    fun hasVanguard(player:UUID) = SummitRewards.active(policy()) && source.connection.use { owns(it,player,"vanguard") }

    private fun award(c:Connection,match:VerifiedMatch,cfg:ProgressionPolicy,recipients:List<MatchContribution>) {
            val split=SummitRewards.active(cfg)
            val guild=match.winner?.startsWith("guild:")==true
            if (split && recipients.isNotEmpty()) {
                require(guild || match.winner?.startsWith("solo:")==true)
                val recipient=recipients.random().player
                claim(c,"event:${match.eventId}:roll",recipient,SummitRewards.KIND,
                    SummitRewards.roll(kotlin.random.Random.nextInt(100)),1)
            }
            val (cents,units) = SqlMatchIntegrity.allocate(c,match,cfg,recipients)
            cents.forEach { (player, amount) ->
                if (cfg.packages.isEmpty()) {
                    if (amount > 0) claim(c, "event:${match.eventId}:$player:money", player, "MONEY", "", amount)
                } else if (amount > 0 || (units[player] ?: 0) > 0) {
                    val id = "event:${match.eventId}:$player:choice"
                    claim(c, id, player, "CHOICE", "", 0)
                    c.prepareStatement("INSERT INTO koth_package_options VALUES(?,?,?,?,?)").use { s ->
                        cfg.packages.forEach { p ->
                            s.setString(1,id); s.setString(2,p.id); s.setLong(3,amount)
                            s.setString(4,p.loreDefinition); s.setLong(5,units[player] ?: 0); s.addBatch()
                        }; s.executeBatch()
                    }
                }
            }
            recipients.sortedWith(compareByDescending<MatchContribution> { it.seconds }.thenBy { it.player.toString() }).forEach { p ->
                val totals = totals(c,p.player,if(split) guild else null)
                cfg.releaseChallenges.filter { (!split || (it.id in SummitRewards.guildIds)==guild) && totals.progress(it) == 100 && (!it.exclusive || it.loreDefinition.isNotBlank()) }.forEach { rule ->
                    val earned = c.prepareStatement("INSERT OR IGNORE INTO koth_challenge_awards VALUES(?,?,?,?)").use { s ->
                        s.setString(1,p.player.toString()); s.setString(2,rule.id); s.setLong(3,match.at.toEpochMilli())
                        s.setString(4,match.eventId.toString()); s.executeUpdate() == 1
                    }
                    if (earned) {
                        if (split) claim(c,"challenge:${rule.id}:${p.player}:items",p.player,SummitRewards.KIND,rule.id,1)
                        val owns = !rule.exclusive || c.prepareStatement("INSERT OR IGNORE INTO koth_exclusive_owners VALUES(?,?,?,?)").use { s ->
                            s.setString(1,rule.id); s.setString(2,p.player.toString()); s.setString(3,match.eventId.toString())
                            s.setLong(4,match.at.toEpochMilli()); s.executeUpdate() == 1
                        }
                        // A title is earned individually; the physical relic has one lifetime owner.
                        if (rule.tag.isNotBlank()) claim(c,"challenge:${rule.id}:${p.player}:tag",p.player,
                            if (cfg.cosmeticTrack) CosmeticTrack.CLAIM_KIND else "TAG",rule.tag,1)
                        if (owns && rule.loreDefinition.isNotBlank()) claim(c,"challenge:${rule.id}:${p.player}:relic",p.player,"LORE",rule.loreDefinition,1)
                    }
                }
            }
            if (cfg.guildXpCommand.isNotBlank() && match.winner!!.startsWith("guild:")) {
                claim(c,"event:${match.eventId}:guild-xp",UUID.fromString(match.winner.substringAfter(':')),
                    "GUILD_XP",cfg.guildXpCommand.replace("{GUILD_UUID}",match.winner.substringAfter(':')),1)
            }
    }

    private fun claim(c: Connection,id:String,player:UUID,kind:String,value:String,amount:Long) {
        c.prepareStatement("INSERT OR IGNORE INTO koth_claims VALUES(?,?,?,?,?,'PENDING','')").use { s ->
            s.setString(1,id); s.setString(2,player.toString()); s.setString(3,kind); s.setString(4,value); s.setLong(5,amount); s.executeUpdate()
        }
    }

    /** Frozen package options; caller cannot supply prices, definitions or recipients. */
    fun choose(id:String,player:UUID,packageId:String):Boolean = transaction { c ->
        val open = c.prepareStatement("SELECT 1 FROM koth_claims WHERE id=? AND player=? AND kind='CHOICE' AND status='PENDING'").use { s ->
            s.setString(1,id); s.setString(2,player.toString()); s.executeQuery().use { it.next() }
        }
        if (!open) return@transaction false
        c.prepareStatement("SELECT cents,definition,units FROM koth_package_options WHERE claim=? AND package=?").use { s ->
            s.setString(1,id); s.setString(2,packageId)
            s.executeQuery().use { r ->
                if (!r.next()) return@transaction false
                if (r.getLong(1)>0) claim(c,"$id:money",player,"MONEY","",r.getLong(1))
                repeat(r.getInt(3)) { index -> claim(c,"$id:item:$index",player,"LORE",r.getString(2),1) }
            }
        }
        c.prepareStatement("UPDATE koth_claims SET status='CHOSEN',value=? WHERE id=?").use { s ->
            s.setString(1,packageId); s.setString(2,id); s.executeUpdate()
        }; true
    }

    fun options(id:String,player:UUID):List<String> = source.connection.use { c ->
        c.prepareStatement("SELECT o.package FROM koth_package_options o JOIN koth_claims p ON p.id=o.claim WHERE o.claim=? AND p.player=? ORDER BY o.package").use { s ->
            s.setString(1,id); s.setString(2,player.toString()); s.executeQuery().use { r -> buildList { while(r.next()) add(r.getString(1)) } }
        }
    }

    fun claims(player:UUID):List<ProgressionClaim> = readClaims(player, includeDeferred = true)
    /** The player-facing limit must not count the deferred historical Crown claims. */
    fun playerClaims(player:UUID):List<ProgressionClaim> = readClaims(player, includeDeferred = false)
    private fun readClaims(player:UUID,includeDeferred:Boolean):List<ProgressionClaim> = source.connection.use { c ->
        val order=if(includeDeferred) "rowid DESC" else "(status='PENDING') DESC,rowid DESC"
        val visibility=if(includeDeferred) "" else " AND $notDeferredCrownClaim"
        c.prepareStatement("SELECT * FROM koth_claims WHERE player=?$visibility ORDER BY $order LIMIT 200").use { s ->
            s.setString(1,player.toString())
            if(!includeDeferred) s.bindDeferredCrownPrefix(2)
            s.executeQuery().use { r -> buildList { while(r.next()) add(ProgressionClaim(r.getString("id"),player,r.getString("kind"),r.getString("value"),r.getLong("amount"),r.getString("status"),r.getString("detail"))) } }
        }
    }
    fun transition(id:String,player:UUID,from:String,to:String,detail:String=""):Boolean = source.connection.use { c ->
        c.prepareStatement("UPDATE koth_claims SET status=?,detail=? WHERE id=? AND player=? AND status=?").use { s ->
            s.setString(1,to); s.setString(2,detail.take(1000)); s.setString(3,id); s.setString(4,player.toString()); s.setString(5,from); s.executeUpdate()==1
        }
    }.also { changed -> if (changed && id.startsWith("challenge:")) cosmetics.invalidate(player) }
    fun recoverIdempotentClaims() = source.connection.use { c ->
        c.prepareStatement("UPDATE koth_claims SET status='PENDING',detail='Retry using original operation id' WHERE status='SENDING' AND kind IN ('LORE','TAG','${CosmeticTrack.CLAIM_KIND}') AND $notDeferredCrownClaim").use {
            it.bindDeferredCrownPrefix(1)
            it.executeUpdate()
        }
    }
    fun pendingGuildClaims(): List<ProgressionClaim> = source.connection.use { c -> c.createStatement().use { s ->
        s.executeQuery("SELECT * FROM koth_claims WHERE kind='GUILD_XP' AND status='PENDING' LIMIT 20").use { r -> buildList {
            while(r.next()) add(ProgressionClaim(r.getString("id"),UUID.fromString(r.getString("player")),r.getString("kind"),r.getString("value"),1,r.getString("status"),r.getString("detail")))
        } }
    } }
    fun reviewClaimIds(): List<String> = source.connection.use { c -> c.createStatement().use { s ->
        s.executeQuery("SELECT id FROM koth_claims WHERE status='REVIEW' LIMIT 100").use { r -> buildList { while(r.next()) add(r.getString(1)) } }
    } }
    fun reviewClaims(): List<String> = source.connection.use { c -> c.createStatement().use { s ->
        s.executeQuery("SELECT id,player,kind,detail FROM koth_claims WHERE status='REVIEW' LIMIT 100").use { r -> buildList {
            while(r.next()) add("${r.getString(1)} owner=${r.getString(2)} ${r.getString(3)}: ${r.getString(4)}")
        } }
    } }
    /** Staff must reconcile the external provider first; no creation or ownership transfer. */
    fun reconcile(id:String,actor:String,paid:Boolean,reason:String):Boolean = transaction { c ->
        require(reason.isNotBlank())
        val changed=c.prepareStatement("UPDATE koth_claims SET status=?,detail=? WHERE id=? AND status='REVIEW' AND kind IN ('MONEY','GUILD_XP','VANILLA')").use { s ->
            s.setString(1,if(paid) "RECONCILED" else "PENDING"); s.setString(2,reason.take(1000)); s.setString(3,id); s.executeUpdate()==1
        }
        if(changed) c.prepareStatement("INSERT INTO koth_claim_reviews(claim,actor,at,action,reason) VALUES(?,?,?,?,?)").use { s ->
            s.setString(1,id); s.setString(2,actor); s.setLong(3,Instant.now().toEpochMilli()); s.setString(4,if(paid) "CONFIRMED_PAID" else "CONFIRMED_UNPAID_RETRY"); s.setString(5,reason.take(1000)); s.executeUpdate()
        }
        changed
    }
    fun exclusiveOwner(id:String):UUID? = source.connection.use { c -> c.prepareStatement("SELECT player FROM koth_exclusive_owners WHERE reward=?").use { s ->
        s.setString(1,id); s.executeQuery().use { if(it.next()) UUID.fromString(it.getString(1)) else null }
    } }
    fun history(limit:Int=28):List<MatchReport> = source.connection.use { c -> c.prepareStatement("SELECT * FROM koth_matches ORDER BY at DESC,id LIMIT ?").use { s ->
        s.setInt(1,limit.coerceIn(1,100)); s.executeQuery().use { r -> buildList { while(r.next()) add(MatchReport(r.getString("id"),r.getString("arena"),Instant.ofEpochMilli(r.getLong("at")),r.getString("winner"),r.getString("detail"))) } }
    } }
    fun report(id:String):List<String> = source.connection.use { c ->
        buildList {
            c.prepareStatement("SELECT status,flags,snapshot,identity FROM koth_match_decisions WHERE event=?").use { s -> s.setString(1,id); s.executeQuery().use { r ->
                if(r.next()) {
                    val (match,policy)=MatchSnapshotCodec.decode(r.getString(3))
                    add("Decision=${r.getString(1)}; flags=${r.getString(2)}; arenaIdentity=${r.getString(4)}; frozenArenaIdentity=${match.arenaIdentity}")
                    add("Evidence=${match.evidence}; frozen policy=$policy; winner side=${match.winnerSide}")
                }
            } }
            c.prepareStatement("SELECT actor,decision,reason FROM koth_match_reviews WHERE event=? ORDER BY at LIMIT 100").use { s -> s.setString(1,id); s.executeQuery().use { r ->
                while(r.next()) add("Staff review: ${r.getString(1)} ${r.getString(2)} ${r.getString(3)}")
            } }
            c.prepareStatement("SELECT player,guild,seconds,eligible FROM koth_match_players WHERE event=? ORDER BY seconds DESC LIMIT 100").use { s ->
                s.setString(1,id); s.executeQuery().use { while(it.next()) add("${it.getString(1)} ${it.getString(2)} ${it.getLong(3)}s eligible=${it.getInt(4)==1}") }
            }
            c.prepareStatement("SELECT id,kind,status,detail FROM koth_claims WHERE id LIKE ? LIMIT 100").use { s ->
                s.setString(1,"event:$id:%"); s.executeQuery().use { while(it.next()) add("${it.getString(1)} ${it.getString(2)} ${it.getString(3)} ${it.getString(4)}") }
            }
            // Flags are evidence prompts, not an accusation or automatic punishment.
            c.prepareStatement("SELECT COUNT(DISTINCT b.event) FROM koth_match_sides a JOIN koth_match_sides b ON a.side=b.side WHERE a.event=? AND b.event<>a.event").use { s ->
                s.setString(1,id); s.executeQuery().use { if(it.next() && it.getInt(1)>=3) add("FLAG: repeated opponent group; inspect activity and winner alternation") }
            }
            c.prepareStatement("SELECT detail FROM koth_matches WHERE id=?").use { s -> s.setString(1,id); s.executeQuery().use { r ->
                if(r.next() && ("allianceChanged=true" in r.getString(1) || "invalidPlayers=[]" !in r.getString(1))) add("FLAG: inspect relation or roster instability; no automatic punishment")
            } }
            c.prepareStatement("SELECT COUNT(*) FROM koth_match_players WHERE event=? AND eligible=1").use { s -> s.setString(1,id); s.executeQuery().use { r ->
                if(r.next() && r.getInt(1)<=1) add("FLAG: zero or single eligible recipient; compare match activity")
            } }
        }
    }
    fun arenaIdentity(alias:String,geometry:String):String = transaction { c -> SqlMatchIntegrity.arena(c,alias,geometry) }.also { revision.incrementAndGet() }

    fun decisions():List<MatchDecision> = source.connection.use { c -> c.createStatement().use { s ->
        s.executeQuery("SELECT event,status,flags FROM koth_match_decisions WHERE status='HELD' ORDER BY rowid LIMIT 100").use { r -> buildList {
            while(r.next()) add(MatchDecision(r.getString(1),r.getString(2),r.getString(3).split(',').filter(String::isNotBlank),"Awaiting staff review"))
        } }
    } }

    /** Permission belongs to the command adapter. Neither caller-supplied policy nor player can award. */
    fun reviewMatch(id:String,actor:String,approve:Boolean,reason:String):Boolean {
        require(actor.isNotBlank() && reason.isNotBlank())
        val changed=transaction { c ->
            val snapshot=c.prepareStatement("SELECT snapshot FROM koth_match_decisions WHERE event=? AND status='HELD'").use { s ->
                s.setString(1,id); s.executeQuery().use { if(it.next()) it.getString(1) else null }
            } ?: return@transaction false
            val (match,cfg)=MatchSnapshotCodec.decode(snapshot)
            check(match.eventId.toString()==id)
            val status=if(approve) "APPROVED" else "REJECTED"
            c.prepareStatement("UPDATE koth_match_decisions SET status=? WHERE event=? AND status='HELD'").use { s ->
                s.setString(1,status); s.setString(2,id); check(s.executeUpdate()==1)
            }
            if(approve) {
                match.contributions.filter { it.eligible }.forEach { p -> c.prepareStatement("UPDATE koth_match_players SET eligible=1 WHERE event=? AND player=?").use { s ->
                    s.setString(1,id); s.setString(2,p.player.toString()); s.executeUpdate()
                } }
                award(c,match,cfg,match.contributions.filter { it.eligible }.distinctBy { it.player })
            }
            c.prepareStatement("INSERT INTO koth_match_reviews VALUES(?,?,?,?,?)").use { s ->
                s.setString(1,id); s.setString(2,actor); s.setLong(3,Instant.now().toEpochMilli()); s.setString(4,status); s.setString(5,reason.take(1000)); s.executeUpdate()
            }
            true
        }
        if(changed) revision.incrementAndGet()
        return changed
    }

    fun results(player:UUID,limit:Int=20):List<PlayerMatchResult> = source.connection.use { c ->
        c.prepareStatement("SELECT m.id,m.arena,m.at,p.seconds,p.eligible,COALESCE(d.status,'LEGACY'),d.snapshot FROM koth_matches m JOIN koth_match_players p ON p.event=m.id LEFT JOIN koth_match_decisions d ON d.event=m.id WHERE p.player=? ORDER BY m.at DESC,m.id LIMIT ?").use { s ->
            s.setString(1,player.toString()); s.setInt(2,limit.coerceIn(1,100)); s.executeQuery().use { r -> buildList {
                while(r.next()) {
                    val status=r.getString(6)
                    val cfg=r.getString(7)?.let { MatchSnapshotCodec.decode(it).second }
                    val explanation=when {
                        status=="HELD" -> "Rewards and challenge credit await staff review."
                        status=="REJECTED" -> "Match was not accepted for rewards or challenge credit."
                        r.getInt(5)==0 -> "Your contribution or eligibility did not meet the frozen requirements."
                        else -> "Verified contribution recorded; view claims for reward status."
                    } + (cfg?.let { " Required: ${it.contributionPercent}% winning scoring share, ${it.minimumScoringSeconds}s scoring; ${it.minimumOppositionSeconds}s opposition. Daily event limits may reduce rewards." } ?: "")
                    add(PlayerMatchResult(r.getString(1),r.getString(2),Instant.ofEpochMilli(r.getLong(3)),r.getLong(4),r.getInt(5)==1,status,explanation))
                }
            } }
        }
    }

    fun change(player:UUID?,guild:UUID,kind:String,at:Instant=Instant.now()) = source.connection.use { c -> c.prepareStatement("INSERT INTO koth_guild_changes(at,player,guild,kind) VALUES(?,?,?,?)").use { s ->
        s.setLong(1,at.toEpochMilli()); s.setString(2,player?.toString()); s.setString(3,guild.toString()); s.setString(4,kind); s.executeUpdate()
    } }
    fun rosterAge(player:UUID,now:Instant):Long? = source.connection.use { rosterAge(it,player,now) }
    private fun rosterAge(c:Connection,player:UUID,now:Instant):Long? = c.prepareStatement("SELECT MAX(at) FROM koth_guild_changes WHERE player=?").use { s ->
        s.setString(1,player.toString()); s.executeQuery().use { r -> if(r.next()) r.getLong(1).takeUnless { r.wasNull() }?.let { (now.toEpochMilli()-it)/1000 } else null }
    }
    @Synchronized override fun progress(player:UUID):Map<String,Int>? = runCatching {
        val cfg=policy()
        if(!cfg.enabled) return null
        val currentRevision=revision.get()
        progressCache[player]?.takeIf { it.policy==cfg && it.revision==currentRevision }?.let { return it.value.toMap() }
        source.connection.use { c ->
            val split=SummitRewards.active(cfg)
            val solo=totals(c,player,if(split) false else null)
            val guild=if(split) totals(c,player,true) else solo
            cfg.releaseChallenges.associate { rule ->
                val totals=if(rule.id in SummitRewards.guildIds) guild else solo
                val earned=c.prepareStatement("SELECT 1 FROM koth_challenge_awards WHERE player=? AND challenge=?").use { s ->
                    s.setString(1,player.toString()); s.setString(2,rule.id); s.executeQuery().use { it.next() }
                }
                rule.id to if(earned) 100 else minOf(99,totals.progress(rule))
            }.also { progressCache[player]=Cached(cfg,currentRevision,it) }.toMap()
        }
    }.getOrNull()
    private fun totals(c:Connection,player:UUID,guild:Boolean?):ChallengeTotals {
        val mode=when(guild) {
            true -> " AND m.winner LIKE 'guild:%'"
            false -> " AND m.winner LIKE 'solo:%'"
            null -> ""
        }
        var wins=0; var seconds=0L
        val days=mutableSetOf<String>(); val arenas=mutableSetOf<String>(); val groups=mutableListOf<MutableSet<String>>()
        c.prepareStatement("SELECT m.id,m.at,COALESCE(a.identity,d.identity,m.arena),p.seconds FROM koth_matches m JOIN koth_match_players p ON p.event=m.id LEFT JOIN koth_match_decisions d ON d.event=m.id LEFT JOIN koth_arena_aliases a ON a.alias=m.arena WHERE p.player=? AND p.eligible=1$mode ORDER BY m.at LIMIT 10000").use { s ->
            s.setString(1,player.toString()); s.executeQuery().use { r -> while(r.next()) {
                wins++; seconds+=r.getLong(4); days.add(Instant.ofEpochMilli(r.getLong(2)).atZone(ZoneOffset.UTC).toLocalDate().toString()); arenas.add(r.getString(3))
                c.prepareStatement("SELECT side FROM koth_match_sides WHERE event=?").use { q -> q.setString(1,r.getString(1)); q.executeQuery().use { sides -> while(sides.next()) {
                    val next=sides.getString(1).split(',').toMutableSet()
                    val overlaps=groups.filter { group -> group.any { it in next } }
                    overlaps.forEach { next.addAll(it) }; groups.removeAll(overlaps.toSet()); groups.add(next)
                } } }
            } }
        }
        return ChallengeTotals(wins,groups.size,arenas.size,days.size,seconds)
    }
    @Synchronized private fun <T> transaction(action:(Connection)->T):T = source.connection.use { c ->
        c.autoCommit=false
        try {
            // Acquire SQLite writer lock before any eligibility/ownership read.
            c.createStatement().use { it.executeUpdate("UPDATE koth_claims SET status=status WHERE id='__lock__'") }
            val value=action(c); c.commit(); value
        } catch(error:Throwable) { runCatching { c.rollback() }; throw error }
    }
}
