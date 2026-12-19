package net.badgersmc.ek.infrastructure.persistence

import java.io.File
import java.security.MessageDigest
import java.sql.Connection
import java.time.Instant
import java.util.HexFormat
import javax.sql.DataSource

/** One scheduled WinterFell adjudication. No public command, reward replay or roster reconstruction. */
internal object OpeningCredit {
    private const val DIGEST = "ef001944443fda1193c2e34e70e1db20a10418d759273d598252bd8b72efc0b1"
    private val midnight = Instant.parse("2026-12-14T05:00:00Z") // New York

    fun run(source: DataSource, file: File, now: Instant): Boolean {
        if (now < midnight || now >= midnight.plusSeconds(1800) || !file.isFile) return false
        check(file.length() in 1..512)
        val bytes = file.readBytes()
        check(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) == DIGEST)
        val ids = bytes.decodeToString().trimEnd().lines()
        return source.connection.use { c ->
            if (c.exists("SELECT 1 FROM koth_win_history WHERE event_id=?", ids.first())) return false
            val backup = file.resolveSibling("before-first-standard-20261212.sqlite")
            check(!backup.exists()) { "Previous backup exists, inspect before retrying" }
            c.prepareStatement("VACUUM INTO ?").use {
                it.setString(1, backup.absolutePath)
                it.execute()
            }
            check(backup.length() > 0)
            apply(c, ids)
        }
    }

    private fun Connection.exists(sql: String, vararg args: String): Boolean = prepareStatement(sql).use { s ->
        args.forEachIndexed { i, value -> s.setString(i + 1, value) }
        s.executeQuery().use { it.next() }
    }

    internal fun apply(c: Connection, ids: List<String>): Boolean {
        val (event, guild, name, later, other) = ids
        val previousName = ids[5]
        check(c.autoCommit)
        c.autoCommit = false
        try {
            if (c.exists("SELECT 1 FROM koth_win_history WHERE event_id=?", event)) {
                c.rollback()
                return false
            }
            check(c.exists(
                """SELECT 1 FROM koth_matches m JOIN koth_reward_audit a ON a.event_id=m.id
                   WHERE m.id=? AND m.arena='koth2' AND m.family='conquest' AND m.origin='SCHEDULED'
                   AND m.at=1797106506631 AND m.winner IS NULL AND a.arena=m.arena AND a.accepted=0
                   AND a.detail LIKE 'INSUFFICIENT_OPPOSITION;%' AND instr(a.detail,?)>0
                   AND NOT EXISTS (SELECT 1 FROM koth_win_history
                                   WHERE entity_key LIKE 'guild:%' AND won_at<=m.at)""",
                event, "TeamId(mode=GUILD, id=" + guild.removePrefix("guild:") + ")=21,"
            )) { "Opening match evidence changed" }

            fun update(sql: String, vararg args: String) = c.prepareStatement(sql).use { s ->
                args.forEachIndexed { i, value -> s.setString(i + 1, value) }
                check(s.executeUpdate() == 1) { "Unexpected First Standard ledger state" }
            }
            update("INSERT INTO koth_win_history(event_id,entity_key,arena,won_at) SELECT id,?,arena,at FROM koth_matches WHERE id=?", guild, event)
            update("""INSERT INTO koth_stats(entity_key,koth_name,wins) VALUES(?,'koth2',1)
                      ON CONFLICT(entity_key,koth_name) DO UPDATE SET wins=wins+1""", guild)
            update("""INSERT INTO koth_family_stats(entity_key,family,wins) VALUES(?,'conquest',1)
                      ON CONFLICT(entity_key,family) DO UPDATE SET wins=wins+1""", guild)
            update("""INSERT INTO koth_totals(entity_key,wins) VALUES(?,1)
                      ON CONFLICT(entity_key) DO UPDATE SET wins=wins+1""", guild)
            update("""UPDATE koth_server_firsts SET event_id=?, name_at_win=?
                      WHERE mode='GUILD' AND event_id=? AND name_at_win=?
                      AND EXISTS (SELECT 1 FROM koth_win_history h WHERE h.event_id=koth_server_firsts.event_id
                                  AND h.entity_key=? AND h.won_at=1797185706551)""",
                event, name, later, previousName, other)
            c.commit()
            return true
        } catch (failure: Throwable) {
            c.rollback()
            throw failure
        } finally {
            c.autoCommit = true
        }
    }
}
