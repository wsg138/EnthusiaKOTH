package net.badgersmc.ek.infrastructure.persistence

import net.badgersmc.ek.domain.ServerFirst
import net.badgersmc.ek.domain.TeamMode
import java.io.File
import java.sql.Connection
import java.util.concurrent.ConcurrentHashMap
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class SqlStatsRepository(
    private val dataSource: DataSource,
    private val familyResolver: (String) -> String = { it },
    private val legacyStatsFile: File? = null,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    private val migrationBeforeCommit: () -> Unit = {},
) {
    private data class ArenaKey(val entityKey: String, val arena: String)
    private data class FamilyKey(val entityKey: String, val family: String)

    private data class TimedWin(val entity: String, val arena: String, val at: Instant)
    private val timedWins = ConcurrentHashMap<UUID, TimedWin>()

    private val firsts = ConcurrentHashMap<TeamMode, ServerFirst>()
    internal val blitzPioneer = BlitzPioneerLedger(dataSource)
    private val honors = KothHonorLedger(dataSource)

    internal fun advancementHonors(): KothHonors =
        honors.snapshot(serverFirst(TeamMode.GUILD), serverFirst(TeamMode.SOLO), blitzPioneer.title)

    fun serverFirst(mode: TeamMode): ServerFirst? = firsts[mode]

    internal fun sealWinterFellOpening(
        event: net.badgersmc.ek.domain.KothEvent, winner: net.badgersmc.ek.domain.TeamId, audited: Boolean,
    ) = WinterFellOpeningProof.seal(dataSource, event, winner, audited)

    internal fun winterFellOpeningProof(): Map<String, String>? = WinterFellOpeningProof.read(dataSource)

    /** Existing statistics-only callers cannot mint recognition or overwrite a first. */
    fun recordWin(eventId: UUID, entityKey: String, arenaId: String, at: Instant) {
        writeWin(eventId, entityKey, arenaId, at, null)
    }

    /** True only for the transaction creating this slot. Never announce from a lookup or during recovery. */
    internal fun recordCandidate(candidate: ServerFirst): Boolean = recordRecognition(candidate, true, emptySet())

    internal fun recordRecognition(result: ServerFirst, firstAvailable: Boolean, contributors: Set<UUID>): Boolean =
        writeWin(result.eventId, result.winner.storageKey(), result.arenaId, result.wonAt,
            result.takeIf { firstAvailable }, contributors)

    /**
     * The event ID fences the journal and all three counters in the same SQLite transaction.
     * Pre-journal wins retain their undated baseline; replaying an existing event never adds a win.
     */
    @Synchronized
    private fun writeWin(
        eventId: UUID, entityKey: String, arenaId: String, at: Instant,
        candidate: ServerFirst?, contributors: Set<UUID> = emptySet(),
    ): Boolean {
        val arena = ArenaKey(entityKey, arenaId.lowercase())
        val family = FamilyKey(entityKey, familyResolver(arenaId).lowercase())
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            try {
                val inserted = connection.prepareStatement(
                    "INSERT INTO koth_win_history(event_id, entity_key, arena, won_at) VALUES(?, ?, ?, ?) ON CONFLICT(event_id) DO NOTHING",
                ).use { statement ->
                    statement.setString(1, eventId.toString())
                    statement.setString(2, entityKey)
                    statement.setString(3, arenaId)
                    statement.setLong(4, at.toEpochMilli())
                    statement.executeUpdate() == 1
                }
                if (!inserted) {
                    connection.rollback()
                    return false
                }
                val first = candidate?.takeIf { it.winner.mode !in firsts.keys &&
                    ServerFirstLedger.claim(connection, it, migrationOutcome) }
                val arenaWins = incrementCounter(connection,
                    "INSERT INTO koth_stats(entity_key, koth_name, wins) VALUES(?, ?, ?) ON CONFLICT(entity_key, koth_name) DO UPDATE SET wins = MAX(koth_stats.wins + 1, excluded.wins) RETURNING wins",
                    listOf(entityKey, arena.arena), arenaCache[arena] ?: 0)
                val familyWins = incrementCounter(connection,
                    "INSERT INTO koth_family_stats(entity_key, family, wins) VALUES(?, ?, ?) ON CONFLICT(entity_key, family) DO UPDATE SET wins = MAX(koth_family_stats.wins + 1, excluded.wins) RETURNING wins",
                    listOf(entityKey, family.family), familyCache[family] ?: 0)
                val totalWins = incrementCounter(connection,
                    "INSERT INTO koth_totals(entity_key, wins) VALUES(?, ?) ON CONFLICT(entity_key) DO UPDATE SET wins = MAX(koth_totals.wins + 1, excluded.wins) RETURNING wins",
                    listOf(entityKey), totalCache[entityKey] ?: 0)
                if (contributors.isNotEmpty()) {
                    try {
                        honors.capture(connection, eventId, entityKey, contributors)
                    } catch (failure: Exception) {
                        // The optional display cannot veto a legitimate win or trigger a reward retry.
                        logger("KOTH personal honor evidence unavailable for $eventId; do not infer from membership", failure)
                    }
                }
                connection.commit()
                arenaCache[arena] = arenaWins
                familyCache[family] = familyWins
                totalCache[entityKey] = totalWins
                val wonAt = Instant.ofEpochMilli(at.toEpochMilli())
                timedWins[eventId] = TimedWin(entityKey, arenaId, wonAt)
                if (first != null) firsts[first.winner.mode] = first.copy(wonAt = wonAt)
                return first != null
            } catch (error: Throwable) {
                connection.rollback()
                throw error
            }
        }
    }

    // A failed legacy import may still be supplying a larger, valid in-memory baseline.
    // Grow from whichever is greater: that baseline or the most recently committed SQL value.
    private fun incrementCounter(connection: Connection, sql: String, keys: List<String>, baseline: Int): Int =
        connection.prepareStatement(sql).use { statement ->
            keys.forEachIndexed { index, key -> statement.setString(index + 1, key) }
            statement.setInt(keys.size + 1, Math.addExact(baseline, 1))
            statement.executeQuery().use { result -> check(result.next()); result.getInt(1) }
        }

    fun winsIn(window: net.badgersmc.ek.application.LeaderboardWindow): Map<String, Int> = timedWins.values
        .filter { window.contains(it.at) }.groupingBy { it.entity }.eachCount()

    private val arenaCache = ConcurrentHashMap<ArenaKey, Int>()
    private val familyCache = ConcurrentHashMap<FamilyKey, Int>()
    private val legacyFamilyBaselineCache = ConcurrentHashMap<FamilyKey, Int>()
    private val legacyArenaOffsetCache = ConcurrentHashMap<ArenaKey, Int>()
    private val totalCache = ConcurrentHashMap<String, Int>()
    private val nameCache = ConcurrentHashMap<String, String>()
    @Volatile
    var migrationOutcome: LegacyMigrationOutcome = LegacyMigrationOutcome.NotNeeded
        private set

    fun init() {
        dataSource.connection.use { connection ->
            ensureSchema(connection)
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE IF NOT EXISTS koth_win_history(event_id TEXT PRIMARY KEY, entity_key TEXT NOT NULL, arena TEXT NOT NULL, won_at INTEGER NOT NULL)")
                statement.executeQuery("SELECT event_id, entity_key, arena, won_at FROM koth_win_history").use { rows ->
                    while (rows.next()) timedWins[java.util.UUID.fromString(rows.getString(1))] = TimedWin(rows.getString(2), rows.getString(3), java.time.Instant.ofEpochMilli(rows.getLong(4)))
                }
            }
            firsts.clear()
            firsts.putAll(ServerFirstLedger.load(connection))
            runCatching { honors.init(connection) }.onFailure {
                logger("Unable to initialize KOTH advancement evidence; do not reconstruct a guild roster", it)
            }
            backfillTotals(connection)
        }
        migrationOutcome = legacyStatsFile?.let { file ->
            LegacyStatsMigrator(dataSource, logger, migrationBeforeCommit).migrate(file)
        } ?: LegacyMigrationOutcome.NotNeeded
        legacyStatsFile?.takeIf(File::isFile)?.let(::ensureLegacyPlaceholderBaselines)
        loadCaches()
        runCatching { blitzPioneer.init() }.onFailure {
            logger("Unable to load Blitz Pioneer; recognition needs reconciliation", it)
        }
        val failure = migrationOutcome as? LegacyMigrationOutcome.Failed
        if (failure != null) installFallback(failure.fallbackRecords)
    }

    fun totalWins(entityKey: String): Int = totalCache[entityKey] ?: 0

    fun familyWins(entityKey: String, family: String): Int =
        familyCache[FamilyKey(entityKey, family.lowercase())] ?: 0

    fun kothWins(entityKey: String, kothName: String): Int {
        val arenaKey = ArenaKey(entityKey, kothName.lowercase())
        val exact = arenaCache[arenaKey] ?: 0
        val familyKey = FamilyKey(entityKey, familyResolver(kothName).lowercase())
        val legacyBaseline = legacyFamilyBaselineCache[familyKey]
            ?: return if (exact > 0) exact else familyWins(entityKey, familyResolver(kothName))
        val exactAtMigration = legacyArenaOffsetCache[arenaKey] ?: 0
        return maxOf(legacyBaseline, exactAtMigration) + (exact - exactAtMigration).coerceAtLeast(0)
    }

    fun displayName(entityKey: String): String? = nameCache[entityKey]

    fun allWins(): Map<String, Int> = HashMap(totalCache)

    fun maxPages(pageSize: Int = 10): Int = (allWins().size + pageSize - 1) / pageSize

    fun shutdown() {
        // Runtime wins already committed synchronously. Do not let a stale cache snapshot overwrite
        // counters. Only a failed legacy import can leave undated names/baselines to flush.
        val failure = migrationOutcome as? LegacyMigrationOutcome.Failed ?: return
        runCatching {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    failure.fallbackRecords.forEach { record ->
                        upsertTotalMaximum(connection, record.entityKey, record.totalWins)
                        record.familyWins.forEach { (family, wins) ->
                            upsertFamilyMaximum(connection, FamilyKey(record.entityKey, family.lowercase()), wins)
                        }
                        upsertName(connection, record.entityKey, record.displayName)
                    }
                    connection.commit()
                } catch (error: Throwable) {
                    connection.rollback()
                    throw error
                }
            }
        }.onFailure { logger("Failed to persist legacy KOTH statistics fallback", it) }
    }

    private fun loadCaches() {
        arenaCache.clear()
        familyCache.clear()
        legacyFamilyBaselineCache.clear()
        legacyArenaOffsetCache.clear()
        totalCache.clear()
        nameCache.clear()
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT entity_key, koth_name, wins FROM koth_stats").use { result ->
                    while (result.next()) {
                        arenaCache[ArenaKey(result.getString(1), result.getString(2).lowercase())] = result.getInt(3)
                    }
                }
                statement.executeQuery("SELECT entity_key, family, wins FROM koth_family_stats").use { result ->
                    while (result.next()) {
                        familyCache[FamilyKey(result.getString(1), result.getString(2).lowercase())] = result.getInt(3)
                    }
                }
                statement.executeQuery("SELECT entity_key, family, wins FROM koth_legacy_family_baselines").use { result ->
                    while (result.next()) {
                        legacyFamilyBaselineCache[FamilyKey(result.getString(1), result.getString(2).lowercase())] = result.getInt(3)
                    }
                }
                statement.executeQuery("SELECT entity_key, koth_name, wins FROM koth_legacy_arena_offsets").use { result ->
                    while (result.next()) {
                        legacyArenaOffsetCache[ArenaKey(result.getString(1), result.getString(2).lowercase())] = result.getInt(3)
                    }
                }
                statement.executeQuery("SELECT entity_key, wins FROM koth_totals").use { result ->
                    while (result.next()) totalCache[result.getString(1)] = result.getInt(2)
                }
                statement.executeQuery("SELECT entity_key, display_name FROM koth_entity_names").use { result ->
                    while (result.next()) nameCache[result.getString(1)] = result.getString(2)
                }
            }
        }
    }

    private fun installFallback(records: List<LegacyStatsRecord>) {
        records.forEach { record ->
            // Merge the legacy baseline into the writable caches. New runtime wins then
            // increment on top of that baseline and the event transaction persists
            // the combined value, so a later migration cannot erase post-failure wins.
            totalCache.merge(record.entityKey, record.totalWins, ::maxOf)
            nameCache.putIfAbsent(record.entityKey, record.displayName)
            record.familyWins.forEach { (family, wins) ->
                familyCache.merge(FamilyKey(record.entityKey, family.lowercase()), wins, ::maxOf)
            }
        }
        logger("Using writable legacy statistics fallback because SQLite migration did not complete", null)
    }

    private fun ensureSchema(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                """
                CREATE TABLE IF NOT EXISTS koth_stats (
                    entity_key TEXT NOT NULL,
                    koth_name TEXT NOT NULL,
                    wins INTEGER NOT NULL,
                    PRIMARY KEY (entity_key, koth_name)
                )
                """.trimIndent(),
            )
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS koth_family_stats (entity_key TEXT NOT NULL, family TEXT NOT NULL, wins INTEGER NOT NULL, PRIMARY KEY(entity_key, family))")
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS koth_totals (entity_key TEXT PRIMARY KEY, wins INTEGER NOT NULL)")
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS koth_entity_names (entity_key TEXT PRIMARY KEY, display_name TEXT NOT NULL, updated_at INTEGER NOT NULL)")
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS koth_migrations (id TEXT PRIMARY KEY, checksum TEXT NOT NULL, completed_at INTEGER NOT NULL)")
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS koth_legacy_family_baselines (entity_key TEXT NOT NULL, family TEXT NOT NULL, wins INTEGER NOT NULL, PRIMARY KEY(entity_key, family))")
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS koth_legacy_arena_offsets (entity_key TEXT NOT NULL, koth_name TEXT NOT NULL, wins INTEGER NOT NULL, PRIMARY KEY(entity_key, koth_name))")
        }
    }

    private fun ensureLegacyPlaceholderBaselines(file: File) {
        val records = LegacyStatsMigrator(dataSource, logger).parse(file).records
        dataSource.connection.use { connection ->
            val alreadySnapshotted = connection.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM koth_legacy_family_baselines").use { result ->
                    result.next() && result.getInt(1) > 0
                }
            }
            if (alreadySnapshotted) return
            connection.autoCommit = false
            try {
                records.forEach { record ->
                    record.familyWins.forEach { (familyName, wins) ->
                        val family = familyName.lowercase()
                        connection.prepareStatement(
                            "INSERT INTO koth_legacy_family_baselines(entity_key, family, wins) VALUES(?, ?, ?) " +
                                "ON CONFLICT(entity_key, family) DO UPDATE SET wins = MAX(koth_legacy_family_baselines.wins, excluded.wins)",
                        ).use { statement ->
                            statement.setString(1, record.entityKey)
                            statement.setString(2, family)
                            statement.setInt(3, wins)
                            statement.executeUpdate()
                        }

                        connection.prepareStatement(
                            "SELECT koth_name, wins FROM koth_stats WHERE entity_key = ?",
                        ).use { statement ->
                            statement.setString(1, record.entityKey)
                            statement.executeQuery().use { result ->
                                while (result.next()) {
                                    val arena = result.getString(1)
                                    if (!familyResolver(arena).equals(family, ignoreCase = true)) continue
                                    connection.prepareStatement(
                                        "INSERT OR IGNORE INTO koth_legacy_arena_offsets(entity_key, koth_name, wins) VALUES(?, ?, ?)",
                                    ).use { insert ->
                                        insert.setString(1, record.entityKey)
                                        insert.setString(2, arena.lowercase())
                                        insert.setInt(3, result.getInt(2))
                                        insert.executeUpdate()
                                    }
                                }
                            }
                        }
                    }
                }
                connection.commit()
            } catch (error: Throwable) {
                connection.rollback()
                logger("Failed to persist legacy KOTH placeholder baselines", error)
            } finally {
                connection.autoCommit = true
            }
        }
    }

    private fun backfillTotals(connection: Connection) {
        val totals = linkedMapOf<String, Int>()
        val families = linkedMapOf<FamilyKey, Int>()
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT entity_key, koth_name, wins FROM koth_stats").use { result ->
                while (result.next()) {
                    val entityKey = result.getString(1)
                    val arena = result.getString(2)
                    val wins = result.getInt(3)
                    totals.merge(entityKey, wins, Int::plus)
                    val family = familyResolver(arena).lowercase()
                    families.merge(FamilyKey(entityKey, family), wins, Int::plus)
                }
            }
        }
        totals.forEach { (entityKey, wins) -> upsertTotalMaximum(connection, entityKey, wins) }
        families.forEach { (key, wins) -> upsertFamilyMaximum(connection, key, wins) }
    }

    private fun upsertFamilyMaximum(connection: Connection, key: FamilyKey, wins: Int) {
        connection.prepareStatement(
            "INSERT INTO koth_family_stats(entity_key, family, wins) VALUES(?, ?, ?) ON CONFLICT(entity_key, family) DO UPDATE SET wins = MAX(koth_family_stats.wins, excluded.wins)",
        ).use { statement ->
            statement.setString(1, key.entityKey)
            statement.setString(2, key.family)
            statement.setInt(3, wins)
            statement.executeUpdate()
        }
    }

    private fun upsertTotalMaximum(connection: Connection, entityKey: String, wins: Int) {
        connection.prepareStatement(
            "INSERT INTO koth_totals(entity_key, wins) VALUES(?, ?) ON CONFLICT(entity_key) DO UPDATE SET wins = MAX(koth_totals.wins, excluded.wins)",
        ).use { statement ->
            statement.setString(1, entityKey)
            statement.setInt(2, wins)
            statement.executeUpdate()
        }
    }

    private fun upsertName(connection: Connection, entityKey: String, name: String) {
        connection.prepareStatement(
            "INSERT INTO koth_entity_names(entity_key, display_name, updated_at) VALUES(?, ?, ?) ON CONFLICT(entity_key) DO NOTHING",
        ).use { statement ->
            statement.setString(1, entityKey)
            statement.setString(2, name)
            statement.setLong(3, System.currentTimeMillis())
            statement.executeUpdate()
        }
    }
}
