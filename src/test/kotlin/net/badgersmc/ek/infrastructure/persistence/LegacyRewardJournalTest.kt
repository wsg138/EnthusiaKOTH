package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.sql.SQLException
import java.time.Instant
import java.util.UUID

class LegacyRewardJournalTest {
    @TempDir lateinit var directory: File
    private val event = UUID.randomUUID()
    private fun db() = SQLiteDataSource().apply { url="jdbc:sqlite:${File(directory,"legacy.db")}" }
    private fun open() = SqlLegacyRewardJournal(db()).also { it.init() }
    private fun begin(j: LegacyRewardJournal) = j.begin(event,"hill","solo:player",Instant.EPOCH)
    private fun dispatchLegacyRewards(event: UUID, j: LegacyRewardJournal, ops: List<LegacyReward>, log: (String,Throwable?) -> Unit) {
        if (j.plan(event, ops)) dispatchPlannedLegacyRewards(event,j,ops,log)
    }

    @Test fun `lost provider acknowledgement survives restart without replay and other slots finish`() {
        val j = open()
        assertTrue(begin(j))
        var calls = 0
        val ops = listOf(
            LegacyReward("VAULT","player","20") { calls++; throw IllegalStateException("applied before disconnect") },
            LegacyReward("GUILD_BANK","guild","10") { calls++; false },
            LegacyReward("CONSOLE","player","give player diamond") { calls++; true },
        )
        dispatchLegacyRewards(event,j,ops) { _,_ -> }
        val after = open()
        assertEquals(listOf("REVIEW","FAILED","VERIFY_COMMAND"), after.outstanding(0).map { it.state })
        val first = after.outstanding(0).first()
        assertEquals("VERIFY_COMMAND",after.row(first.id+2)!!.state)
        assertFalse(begin(after))
        dispatchLegacyRewards(event,after,ops) { _,_ -> }
        assertEquals(3,calls)
        assertTrue(after.resolve(first.id,true,"Operator","external receipt ref 123"))
        assertFalse(after.resolve(first.id,false,"Other","second attempt"))
        val receipt=after.row(first.id)!!
        assertEquals("CONFIRMED",receipt.state)
        assertTrue(receipt.note.contains("REVIEW ->"))
        assertTrue(receipt.note.contains("Operator"))
        assertTrue(receipt.note.contains("external receipt ref 123"))
        assertEquals(3,calls)
    }

    @Test fun `command accepted without proof remains open until staff verify, typed responses stay distinct`() {
        val j=open(); assertTrue(begin(j))
        var dispatches=0
        val ops=listOf(
            LegacyReward("GUILD_BANK","guild","10") { true },
            LegacyReward("CONSOLE","player","give player diamond") { dispatches++; true },
            LegacyReward("VAULT","player","20") { true },
        )
        dispatchLegacyRewards(event,j,ops) { _,_ -> }
        val after=open()
        val pending=after.outstanding(0).single()
        assertEquals("VERIFY_COMMAND",pending.state)
        assertEquals("ACKNOWLEDGED",after.row(pending.id-1)!!.state)
        assertEquals("ACKNOWLEDGED",after.row(pending.id+1)!!.state)
        assertTrue(after.resolve(pending.id,true,"Operator","target plugin receipt 77"))
        assertTrue(after.outstanding(0).isEmpty())
        dispatchLegacyRewards(event,after,ops) { _,_ -> }
        assertEquals(1,dispatches)
    }

    @Test fun `ack write failure leaves uncertain dispatch and unattempted work distinguishable`() {
        val j = open(); assertTrue(begin(j))
        var calls=0
        val broken = object : LegacyRewardJournal by j {
            override fun finish(event: UUID, slot: Int, acknowledged: Boolean): Boolean = throw SQLException("disk full")
        }
        val ops=List(2) { LegacyReward("CONSOLE","player","give player diamond") { calls++; true } }
        assertThrows(SQLException::class.java) { dispatchLegacyRewards(event,broken,ops) { _,_ -> } }
        assertEquals(1,calls)
        val reopened=open()
        assertEquals(listOf("REVIEW","PENDING"),reopened.outstanding(0).map { it.state })
        dispatchLegacyRewards(event,reopened,ops) { _,_ -> }
        assertEquals(1,calls)
        assertFalse(reopened.resolve(reopened.outstanding(0).last().id,false,"Operator"," "))
    }

    @Test fun `partial plan rolls back atomically without touching any provider`() {
        val j=open(); assertTrue(begin(j))
        db().connection.use { c -> c.createStatement().use { it.execute("""CREATE TRIGGER abort_plan BEFORE INSERT ON koth_legacy_payouts
            WHEN NEW.slot = 1 BEGIN SELECT RAISE(ABORT,'unavailable'); END""") } }
        var calls=0
        val ops=List(2) { LegacyReward("CONSOLE","player","say test") { calls++; true } }
        assertThrows(SQLException::class.java) { dispatchLegacyRewards(event,j,ops) { _,_ -> } }
        assertEquals(0,calls)
        val after=open()
        val header=after.outstanding(0).single()
        assertEquals("PLANNING",header.state); assertEquals("MATCH",header.kind)
        assertFalse(begin(after))
        assertTrue(after.resolve(header.id,false,"Operator","verified no reward due"))
        assertTrue(after.outstanding(0).isEmpty())
    }

    @Test fun `duplicate slots and empty or withheld match cannot be reactivated`() {
        val j=open(); assertTrue(begin(j))
        val other=open(); assertFalse(begin(other))
        assertTrue(j.plan(event,emptyList()))
        assertFalse(other.plan(event,listOf(LegacyReward("VAULT","player","1"){error("replay")})))
        assertTrue(j.outstanding(0).isEmpty())
        val withheld=UUID.randomUUID()
        assertTrue(j.begin(withheld,"hill","guild:winner",Instant.EPOCH))
        j.withhold(withheld)
        assertFalse(j.plan(withheld,emptyList()))
        assertTrue(j.outstanding(0).isEmpty())
    }

    @Test fun `oldest unresolved is not hidden by recent history and all pages are reachable`() {
        val j=open(); assertTrue(begin(j))
        val ops=List(27) { LegacyReward("GUILD_BANK","guild",it.toString()) { true } }
        assertTrue(j.plan(event,ops))
        for (slot in 2..10) {
            assertTrue(j.reserve(event,slot)); assertFalse(open().reserve(event,slot))
            assertTrue(j.finish(event,slot,true))
        }
        val first=j.outstanding(0); val next=j.outstanding(first.last().id)
        assertEquals(10,first.size)
        assertEquals((listOf(0,1)+(11..26)),(first+next).map { it.slot })
        assertTrue(j.outstanding(next.last().id).isEmpty())
    }
}
