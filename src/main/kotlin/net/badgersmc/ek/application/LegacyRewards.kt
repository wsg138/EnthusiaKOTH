package net.badgersmc.ek.application

import java.time.Instant
import java.util.UUID

/** Payload is frozen locally for staff verification; it is never executed from the database. */
data class LegacyReward(val kind: String, val target: String, val payload: String, val dispatch: () -> Boolean)
data class LegacyPayoutRow(val id: Long, val event: String, val arena: String, val slot: Int, val state: String,
    val kind: String, val target: String, val payload: String, val note: String)

interface LegacyRewardJournal {
    /** Unique match fence, persisted before protection can consume the match. */
    fun begin(event: UUID, arena: String, candidate: String, now: Instant): Boolean
    fun withhold(event: UUID)
    /** Atomically freezes the chosen chances, expanded recipients and order. */
    fun plan(event: UUID, operations: List<LegacyReward>): Boolean
    fun reserve(event: UUID, slot: Int): Boolean
    fun finish(event: UUID, slot: Int, acknowledged: Boolean): Boolean
    fun outstanding(after: Long): List<LegacyPayoutRow>
    fun row(id: Long): LegacyPayoutRow?
    /** Bookkeeping only. There is deliberately no dispatch, reset-to-pending, or retry operation. */
    fun resolve(id: Long, confirmed: Boolean, actor: String, evidence: String): Boolean
}

internal fun dispatchPlannedLegacyRewards(event: UUID, journal: LegacyRewardJournal, operations: List<LegacyReward>,
    log: (String, Throwable?) -> Unit) {
    operations.forEachIndexed { slot, operation ->
        // Commit BEFORE crossing an external boundary. A crash/exception leaves REVIEW, never PENDING.
        if (!journal.reserve(event, slot)) return@forEachIndexed
        val acknowledged = try { operation.dispatch() } catch (e: Exception) {
            log("KOTH legacy payout $event/$slot uncertain; check /ekoth payouts", e)
            return@forEachIndexed
        } catch (e: LinkageError) {
            log("KOTH legacy payout $event/$slot provider linkage failed; check /ekoth payouts", e)
            return@forEachIndexed
        }
        // A storage exception here stops dispatch: this operation stays REVIEW, remaining ones PENDING.
        check(journal.finish(event, slot, acknowledged)) { "Lost KOTH payout reservation $event/$slot; review mandatory" }
        if (!acknowledged) log("KOTH legacy payout $event/$slot returned false; verify before manual settlement", null)
    }
}
