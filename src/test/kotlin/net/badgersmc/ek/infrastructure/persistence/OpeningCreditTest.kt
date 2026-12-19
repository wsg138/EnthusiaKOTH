package net.badgersmc.ek.infrastructure.persistence

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.time.Instant

class OpeningCreditTest {
    @TempDir lateinit var dir: File
    private val source by lazy { SQLiteDataSource().apply { url = "jdbc:sqlite:" + dir.resolve("stats.db") } }
    private val now = Instant.parse("2026-12-14T05:02:00Z")

    @Test fun `absent or altered file and early or late startup cannot change stats`() {
        val file = dir.resolve("first-standard-20261212.txt")
        assertFalse(OpeningCredit.run(source, file, now))
        file.writeText("unapproved")
        assertFalse(OpeningCredit.run(source, file, now.minusSeconds(121)))
        assertFalse(OpeningCredit.run(source, file, now.plusSeconds(1800)))
        assertThrows(IllegalStateException::class.java) { OpeningCredit.run(source, file, now) }
        assertFalse(dir.resolve("stats.db").exists())
    }

    @Test fun `credit once without changing later wins or paying rewards`() {
        source.connection.use { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE koth_matches(id, arena, family, origin, at, winner)")
                s.execute("INSERT INTO koth_matches VALUES('open','koth2','conquest','SCHEDULED',1797106506631,NULL)")
                s.execute("CREATE TABLE koth_reward_audit(event_id, arena, accepted, detail)")
                s.execute("INSERT INTO koth_reward_audit VALUES('open','koth2',0,'INSUFFICIENT_OPPOSITION; TeamId(mode=GUILD, id=a)=21,')")
                s.execute("CREATE TABLE koth_win_history(event_id PRIMARY KEY, entity_key, arena, won_at)")
                s.execute("INSERT INTO koth_win_history VALUES('later','guild:b','koth2',1797185706551)")
                s.execute("CREATE TABLE koth_server_firsts(mode PRIMARY KEY,event_id,name_at_win)")
                s.execute("INSERT INTO koth_server_firsts VALUES('GUILD','later','B')")
                s.execute("CREATE TABLE koth_stats(entity_key,koth_name,wins,PRIMARY KEY(entity_key,koth_name))")
                s.execute("CREATE TABLE koth_family_stats(entity_key,family,wins,PRIMARY KEY(entity_key,family))")
                s.execute("CREATE TABLE koth_totals(entity_key PRIMARY KEY,wins)")
                s.execute("INSERT INTO koth_totals VALUES('guild:a',2),('guild:b',1)")
                val ids = listOf("open","guild:a","A","later","guild:b","B")
                fun count(query: String) = s.executeQuery(query).use { it.next(); it.getInt(1) }
                assertThrows(IllegalStateException::class.java) { OpeningCredit.apply(c, ids.dropLast(1) + "changed") }
                assertEquals(1, count("SELECT count(*) FROM koth_win_history"))
                s.execute("CREATE TRIGGER stop BEFORE UPDATE ON koth_server_firsts BEGIN SELECT RAISE(ABORT,'stop'); END")
                assertThrows(java.sql.SQLException::class.java) { OpeningCredit.apply(c, ids) }
                assertEquals(2, count("SELECT wins FROM koth_totals WHERE entity_key='guild:a'"))
                s.execute("DROP TRIGGER stop")
                assertTrue(OpeningCredit.apply(c, ids))
                assertFalse(OpeningCredit.apply(c, ids))
                assertEquals(3, count("SELECT wins FROM koth_totals WHERE entity_key='guild:a'"))
                assertEquals(1, count("SELECT wins FROM koth_totals WHERE entity_key='guild:b'"))
                assertEquals(2, count("SELECT count(*) FROM koth_win_history"))
                assertEquals(1, count("SELECT count(*) FROM koth_server_firsts WHERE event_id='open' AND name_at_win='A'"))
                assertEquals(0, count("SELECT accepted FROM koth_reward_audit"))
            }
        }
    }
}
