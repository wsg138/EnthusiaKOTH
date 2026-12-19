package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.LegacyPayoutRow
import net.badgersmc.ek.application.LegacyReward
import net.badgersmc.ek.application.LegacyRewardJournal
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class SqlLegacyRewardJournal(private val ds: DataSource) : LegacyRewardJournal {
    fun init() = ds.connection.use { c -> c.createStatement().use { s ->
        s.execute("""CREATE TABLE IF NOT EXISTS koth_legacy_payouts(
            id INTEGER PRIMARY KEY, event TEXT NOT NULL, arena TEXT NOT NULL, at_ms INTEGER NOT NULL,
            slot INTEGER NOT NULL, state TEXT NOT NULL, kind TEXT NOT NULL, target TEXT NOT NULL,
            payload TEXT NOT NULL DEFAULT '', note TEXT NOT NULL DEFAULT '', UNIQUE(event,slot))""")
        s.execute("""CREATE INDEX IF NOT EXISTS koth_legacy_outstanding ON koth_legacy_payouts(id)
            WHERE state IN ('PLANNING','PENDING','REVIEW','FAILED','VERIFY_COMMAND')""")
    } }

    override fun begin(event: UUID, arena: String, candidate: String, now: Instant): Boolean = ds.connection.use { c ->
        c.prepareStatement("""INSERT INTO koth_legacy_payouts(event,arena,at_ms,slot,state,kind,target)
            VALUES(?,?,?,-1,'PLANNING','MATCH',?) ON CONFLICT(event,slot) DO NOTHING""").use { s ->
            s.setString(1,event.toString()); s.setString(2,arena); s.setLong(3,now.toEpochMilli()); s.setString(4,candidate)
            s.executeUpdate() == 1
        }
    }

    private fun transition(c: Connection, event: UUID, slot: Int, from: String, to: String): Boolean =
        c.prepareStatement("UPDATE koth_legacy_payouts SET state=? WHERE event=? AND slot=? AND state=?").use { s ->
            s.setString(1,to); s.setString(2,event.toString()); s.setInt(3,slot); s.setString(4,from); s.executeUpdate() == 1
        }
    override fun withhold(event: UUID) { ds.connection.use { transition(it,event,-1,"PLANNING","WITHHELD") } }

    override fun plan(event: UUID, operations: List<LegacyReward>): Boolean = ds.connection.use { c ->
        c.autoCommit = false
        try {
            if (!transition(c,event,-1,"PLANNING","PLANNED")) { c.rollback(); return@use false }
            c.prepareStatement("""INSERT INTO koth_legacy_payouts(event,arena,at_ms,slot,state,kind,target,payload)
                SELECT event,arena,at_ms,?,'PENDING',?,?,? FROM koth_legacy_payouts WHERE event=? AND slot=-1""").use { s ->
                operations.forEachIndexed { slot, op ->
                    s.setInt(1,slot); s.setString(2,op.kind); s.setString(3,op.target); s.setString(4,op.payload)
                    s.setString(5,event.toString()); s.addBatch()
                }
                s.executeBatch()
            }
            c.commit(); true
        } catch (e: Throwable) { runCatching { c.rollback() }; throw e }
    }
    override fun reserve(event: UUID, slot: Int): Boolean = ds.connection.use { transition(it,event,slot,"PENDING","REVIEW") }
    override fun finish(event: UUID, slot: Int, acknowledged: Boolean): Boolean = ds.connection.use { c ->
        // Bukkit's true means command dispatch was accepted, not that its downstream effect committed.
        c.prepareStatement("""UPDATE koth_legacy_payouts SET state=CASE
            WHEN ?=0 THEN 'FAILED' WHEN kind='CONSOLE' THEN 'VERIFY_COMMAND' ELSE 'ACKNOWLEDGED' END
            WHERE event=? AND slot=? AND state='REVIEW'""").use { s ->
            s.setInt(1,if (acknowledged) 1 else 0); s.setString(2,event.toString()); s.setInt(3,slot); s.executeUpdate()==1
        }
    }
    private fun ResultSet.record() = LegacyPayoutRow(getLong("id"),getString("event"),getString("arena"),getInt("slot"),
        getString("state"),getString("kind"),getString("target"),getString("payload"),getString("note"))
    override fun outstanding(after: Long): List<LegacyPayoutRow> = ds.connection.use { c ->
        c.prepareStatement("""SELECT * FROM koth_legacy_payouts WHERE id>? AND state IN ('PLANNING','PENDING','REVIEW','FAILED','VERIFY_COMMAND')
            ORDER BY id LIMIT 10""").use { s ->
            s.setLong(1,after); s.executeQuery().use { r -> buildList { while (r.next()) add(r.record()) } }
        }
    }
    override fun row(id: Long): LegacyPayoutRow? = ds.connection.use { c ->
        c.prepareStatement("SELECT * FROM koth_legacy_payouts WHERE id=?").use { s ->
            s.setLong(1,id); s.executeQuery().use { if (it.next()) it.record() else null }
        }
    }
    override fun resolve(id: Long, confirmed: Boolean, actor: String, evidence: String): Boolean {
        if (actor.isBlank() || actor.length > 128 || evidence.isBlank() || evidence.length > 512) return false
        return ds.connection.use { c ->
            c.prepareStatement("""UPDATE koth_legacy_payouts SET note=state||' -> '||?, state=?
                WHERE id=? AND state IN ('PLANNING','PENDING','REVIEW','FAILED','VERIFY_COMMAND')""").use { s ->
                s.setString(1,"${Instant.now()} $actor: $evidence"); s.setString(2,if(confirmed) "CONFIRMED" else "CLOSED")
                s.setLong(3,id); s.executeUpdate()==1
            }
        }
    }
}
