package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.application.*
import net.badgersmc.ek.infrastructure.bukkit.ArenaConfigLoader
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.io.File
import java.time.Instant
import java.util.UUID

class StaffSettingsPersistenceTest {
    @TempDir lateinit var directory: File
    private fun file() = File(directory, "config.yml").apply { writeText("arenas:\n  hill:\n    family: capture\n    reward-family: shared\n    custom: untouched\n  other:\n    family: capture\n    reward-family: shared\nrewards:\n  shared:\n    guild-vault-money: 42\nnotifications:\n  capture-regions: [spawn, warzone, market]\n") }
    @Test fun `atomic Save preserves other arena shared money unknown keys and audience`() {
        val file = file(); val store = FileStaffSettingsStore(file); val snapshot = store.read()
        store.write(mapOf("arenas.hill.reward-family" to "editor_abcd", "rewards.editor_abcd.guild-vault-money" to 1.0, "arenas.hill.schedule" to listOf("18:00")), snapshot.revision)
        val yaml = YamlConfiguration.loadConfiguration(file)
        assertEquals(42.0, yaml.getDouble("rewards.shared.guild-vault-money"))
        assertEquals("shared", yaml.getString("arenas.other.reward-family")); assertEquals("untouched", yaml.getString("arenas.hill.custom"))
        assertEquals(listOf("spawn", "warzone", "market"), yaml.getStringList("notifications.capture-regions"))
        assertEquals(listOf("18:00"), ArenaConfigLoader.load(yaml).getValue("hill").schedule)
    }
    @Test fun `stale Save and failed rename preserve original bytes`() {
        val file = file(); val store = FileStaffSettingsStore(file); val snapshot = store.read()
        file.appendText("custom-root: kept\n"); val before = file.readText()
        assertThrows(IllegalStateException::class.java) { store.write(mapOf("schedule.enabled" to true), snapshot.revision) }
        assertEquals(before, file.readText())
        val bad = FileStaffSettingsStore(file) { _, _ -> throw java.io.IOException("disk") }
        assertThrows(java.io.IOException::class.java) { bad.write(mapOf("schedule.enabled" to true), bad.read().revision) }
        assertEquals(before, file.readText()); assertEquals(1, directory.listFiles()!!.size)
    }
    @Test fun `chance list roundtrips identical probabilities and decimal money`() {
        val file = file(); val store = FileStaffSettingsStore(file)
        val commands = listOf(mapOf("command" to "say a", "chance" to 25.0), mapOf("command" to "say b", "chance" to 25.0))
        store.write(mapOf("arenas.hill.chanced-rewards" to commands), store.read().revision)
        assertEquals(mapOf("say a" to 25.0, "say b" to 25.0), ArenaConfigLoader.load(YamlConfiguration.loadConfiguration(file)).getValue("hill").chancedRewards)
    }
    @Test fun `malformed YAML read never falls back to empty configuration`() {
        val file = file(); file.writeText("arenas: [invalid\n")
        assertThrows(Exception::class.java) { FileStaffSettingsStore(file).read() }
    }
    @Test fun `dated and all time counters commit together on a legacy baseline and replay exactly once`() {
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:${File(directory, "stats.db")}" }
        SqlStatsRepository(ds).apply { init(); shutdown() }
        ds.connection.use { c -> c.createStatement().use {
            it.executeUpdate("INSERT INTO koth_stats(entity_key,koth_name,wins) VALUES('guild:winner','hill',4)")
            it.executeUpdate("INSERT INTO koth_totals(entity_key,wins) VALUES('guild:winner',10)")
        } }
        val id = UUID.randomUUID()
        val at = Instant.parse("2026-10-08T12:00:00Z")
        val window = LeaderboardWindow(at, at.plusSeconds(1))
        val repo = SqlStatsRepository(ds, familyResolver = { "capture" }).apply { init() }
        assertTrue(repo.winsIn(window).isEmpty())
        repo.recordWin(id, "guild:winner", "hill", at)
        // Read a fresh repository BEFORE orderly shutdown: no later snapshot is required.
        val restarted = SqlStatsRepository(ds, familyResolver = { "capture" }).apply { init() }
        try {
            restarted.recordWin(id, "guild:winner", "hill", at)
            restarted.recordWin(id, "guild:other", "other", at.plusSeconds(1))
            assertEquals(mapOf("guild:winner" to 1), restarted.winsIn(window))
            assertEquals(11, restarted.totalWins("guild:winner"))
            assertEquals(5, restarted.familyWins("guild:winner", "capture"))
            assertEquals(5, restarted.kothWins("guild:winner", "HILL"))
            assertEquals(0, restarted.totalWins("guild:other"))
            assertTrue(restarted.winsIn(LeaderboardWindow(at.plusSeconds(1), at.plusSeconds(2))).isEmpty())
        } finally { restarted.shutdown(); repo.shutdown() }
    }

    @Test fun `aggregate failure rolls back journal counters and cache then same event can retry`() {
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:${File(directory, "rollback.db")}" }
        val repo = SqlStatsRepository(ds, familyResolver = { "capture" }).apply { init() }
        val id = UUID.randomUUID()
        val at = Instant.EPOCH
        val window = LeaderboardWindow(at, at.plusSeconds(1))
        try {
            ds.connection.use { c -> c.createStatement().use {
                it.execute("CREATE TRIGGER fail_total BEFORE INSERT ON koth_totals BEGIN SELECT RAISE(ABORT, 'fixture'); END")
            } }
            assertThrows(java.sql.SQLException::class.java) { repo.recordWin(id, "solo:test", "hill", at) }
            assertTrue(repo.winsIn(window).isEmpty())
            assertEquals(0, repo.totalWins("solo:test"))
            assertEquals(0, repo.familyWins("solo:test", "capture"))
            assertEquals(0, repo.kothWins("solo:test", "hill"))
            ds.connection.use { c -> c.createStatement().use { st ->
                for (table in listOf("koth_win_history", "koth_stats", "koth_family_stats", "koth_totals")) {
                    st.executeQuery("SELECT COUNT(*) FROM $table").use { assertTrue(it.next()); assertEquals(0, it.getInt(1), table) }
                }
                st.execute("DROP TRIGGER fail_total")
            } }
            repo.recordWin(id, "solo:test", "hill", at)
            repo.recordWin(id, "solo:test", "hill", at)
            assertEquals(mapOf("solo:test" to 1), repo.winsIn(window))
            assertEquals(1, repo.totalWins("solo:test"))
            assertEquals(1, repo.familyWins("solo:test", "capture"))
            assertEquals(1, repo.kothWins("solo:test", "hill"))
        } finally { repo.shutdown() }
    }
}
