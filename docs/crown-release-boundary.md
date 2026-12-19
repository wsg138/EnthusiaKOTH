# Crown of Sorrow: release boundary

This release includes the recovery and final-event source for review and its isolated tests. It does **not** release the Crown. The old `sovereign_crown` identifier and existing records remain reserved. Its display name is Crown of Sorrow.

## What ships inactive

- `CrownRelease` has a source-level hold. Neither the quest nor the recovery flag, even if set in an existing configuration file, can create the module. No separate runtime override exists.
- With the module absent there is no Crown database initialization, worker, provider lookup for custody, special announcement, schedule ID hint, consent path, helmet exchange or inventory change. Ordinary matches still use the existing progression store directly.
- Normal queue processing does not issue `DISCARDED` records or wait on a Crown binding. It keeps the previous retry and schedule cursor behavior. If a machine already contains an unfinished preview discard, the normal queue will not silently replay or clear it. Reconcile that evidence separately before using a preview machine for another purpose. See [rollback notes](crown-rollback.md).
- The legacy claim hold remains independent of this module. Displaying the future quest is not a grant. No new command should be exposed to players by this release.

## Before a separate activation review

A settings change is insufficient. Keep both flags off. A future source change would need evidence covering all of these:

1. Verify the real LoreItems provider, including consent, custody, issue/equip recovery, single ownership across restart and the old helmet decision. Mock and SQLite tests alone do not establish provider compatibility.
2. Resolve and test each known binding edge: an approved result below the quest/contribution threshold; a change of holder before the next observation; a missed recovery warning; and a clock moving backward. A held or ambiguous result must not award a second Crown.
3. Verify fresh cutover and schedule identities, retry and cancellation semantics, and a drained rollback with the intended provider pairing. Never reinterpret ordinary pre-release wins as a consented final.
4. Recheck staff versus public command access and ordinary player behavior on an isolated server. Only publish a player consent route and its public whitelist entry in a separately approved release.

The [design](crown-quest-event-design.md) and historical [rollback rehearsal](crown-rollback.md) describe preview behavior, not features switched on in this build.
