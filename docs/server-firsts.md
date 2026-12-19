# First Standard and First Victor

These are two public records, not player tags, a second payout, or a seasonal leaderboard reset. The first winning guild earns **First Standard**. The first winning player in solo mode earns **First Victor**. Each is pinned to its own Lifetime tab on `/koth leaderboard`. The console's lifetime view includes both; the existing notification preference controls the in-game first-win announcement. The record follows the winner's UUID and can use the at-win name if a later lookup is unavailable. Neither a rename nor a new guild with a previous name transfers a record.

## Release gate

- This change is opt-in. Set `leaderboards.server-firsts: true` under the existing `leaderboards` section in `config.yml` only after verifying the authoritative server history and **before** its first public match. A console/admin-started public event is real. Use private tests or a disposable isolated database for rehearsals. Do not use production player, award or stats files on that fixture.
- Use one authoritative, persistent stats database for the server. Keep the whole database across updates and seasons. No network-wide deduplication across independent databases is claimed.
- No new command or permission. No changes to challenges, First Ascent, Guilds XP, currency, items, claim recovery or manual start rights. These records use the final gameplay winner, independently of the challenge/progression system. A withheld or missing gameplay winner, private test or cancellation cannot earn a record.
- Never enable on an empty replacement database without first restoring/confirming history. A pre-existing positive total, family/arena baseline or historical win for a mode stops a later winner from being labelled its first. An ambiguous or failed legacy import suppresses new recognitions. No automatic backfills. If prior wins exist, stop and bring the evidence for review; never erase records or rotate database files to reopen a slot.
- `koth_server_firsts` stores at most one row per mode, with a unique event ID referencing `koth_win_history`. The history insert, new slot and all win counters share one SQLite transaction. Simultaneous finishes are ordered by the first successful database writer. The announcement fires only in the branch that created and committed the slot. A crash after commit can miss chat, but reopening the board, replay or restart cannot broadcast it again. If a write fails, hold further public events pending reconciliation of the event IDs, receipts and counters.

## Isolated acceptance

1. On fresh local data, record a private Score rehearsal and a forced stop. Both slots must stay open, with no prize. Verify an ordinary player still cannot start a match.
2. Have the operator start the public Conquest using `ekoth start koth2 guild`. Confirm a single First Standard message plus the pinned guild name on Guilds / Lifetime. Check normal winner prizes separately; this title is not evidence they were paid.
3. Repeat a guild match. Only the ordinary win and applicable normal rewards should change. Start a solo event and confirm its **First Victor** message and pin under Players / Lifetime without changing the guild slot. Check daily/weekly boards still show just period ranks.
4. Reopen the same data on the isolated server. Both records should be visible with no rebroadcast. Check the journal with the read-only query below.
5. When combining with overtime, verify a scoreless regulation followed by a valid overtime winner earns the appropriate record on an empty fixture. Verify a protected outcome lacking qualified opposition does not. No overtime code is bundled here.

```sql
SELECT f.mode, f.event_id, f.name_at_win, h.entity_key, h.arena, h.won_at
FROM koth_server_firsts f
JOIN koth_win_history h ON h.event_id = f.event_id
ORDER BY h.won_at;
```
